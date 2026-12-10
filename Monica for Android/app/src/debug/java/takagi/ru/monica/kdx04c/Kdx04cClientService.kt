package takagi.ru.monica.kdx04c

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.util.Collections
import takagi.ru.monica.keepass.ActiveVaultIpcProtocol
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReaderService
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.ActiveVaultUnlockBrokerService
import takagi.ru.monica.keepass.IActiveVaultReader
import takagi.ru.monica.keepass.IActiveVaultUnlockBroker
import takagi.ru.monica.keepass.IActiveVaultUnlockCallback

/**
 * Debug-only KDX-04-C acceptance client.
 *
 * It runs in `:ime` and is the only process allowed to bind the production
 * [ActiveVaultReaderService]. It mints nothing: request leases are granted only
 * after the main process issues a one-time grant for this exact UID/PID.
 */
class Kdx04cClientService : Service() {
    private val worker = HandlerThread("kdx04c-client").apply { start() }
    private val workerHandler = Handler(worker.looper)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val deathToken = Binder()
    private val leaseIds = Collections.synchronizedSet(LinkedHashSet<String>())

    @Volatile
    private var reader: IActiveVaultReader? = null

    @Volatile
    private var connected = false

    @Volatile
    private var connectionError: String? = null

    @Volatile
    private var readerConnectionLive = false

    @Volatile
    private var readerLossRecorded = false

    @Volatile
    private var broker: IActiveVaultUnlockBroker? = null

    @Volatile
    private var brokerConnected = false

    @Volatile
    private var brokerError: String? = null

    private var brokerBinding = false

    private val callbackResults = Collections.synchronizedList(mutableListOf<Bundle>())
    private val callbackElapsed = Collections.synchronizedList(mutableListOf<Long>())

    private val unlockCallback = object : IActiveVaultUnlockCallback.Stub() {
        override fun onResult(result: Bundle?) {
            callbackResults.add(Bundle(result ?: Bundle()))
            callbackElapsed.add(android.os.SystemClock.elapsedRealtime())
        }
    }

    private val brokerConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            broker = service?.let { IActiveVaultUnlockBroker.Stub.asInterface(it) }
            brokerConnected = broker != null
            brokerError = if (broker == null) "nullBroker" else null
            Log.d(TAG, "unlock broker connected=$brokerConnected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            broker = null
            brokerConnected = false
            Log.d(TAG, "unlock broker disconnected")
        }

        override fun onBindingDied(name: ComponentName?) {
            broker = null
            brokerConnected = false
            brokerError = "bindingDied"
        }

        override fun onNullBinding(name: ComponentName?) {
            broker = null
            brokerConnected = false
            brokerError = "nullBinding"
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            reader = IActiveVaultReader.Stub.asInterface(service)
            connected = reader != null
            connectionError = null
            readerConnectionLive = true
            val reconnected = e5OnReaderReconnected()
            Log.d(TAG, "reader connected reconnected=$reconnected")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            readerConnectionLive = false
            recordReaderLoss("serviceDisconnected", reader)
            reader = null
            connected = false
        }

        override fun onBindingDied(name: ComponentName?) {
            readerConnectionLive = false
            recordReaderLoss("bindingDied", reader)
            reader = null
            connected = false
            connectionError = "bindingDied"
        }

        override fun onNullBinding(name: ComponentName?) {
            reader = null
            connected = false
            connectionError = "nullBinding"
        }
    }

    private val messenger = Messenger(object : Handler(worker.looper) {
        override fun handleMessage(msg: Message) {
            val replyTo = msg.replyTo
            val response = runCatching { dispatch(msg) }.getOrElse { error ->
                Log.w(TAG, "command ${msg.what} failed", error)
                Bundle().apply {
                    putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_INTERNAL)
                    putString(KEY_CLIENT_ERROR, error.javaClass.simpleName)
                }
            }
            if (replyTo != null) {
                runCatching {
                    replyTo.send(Message.obtain(null, msg.what).apply { data = response })
                }
            }
            if (msg.what == CMD_DIE) {
                mainHandler.postDelayed({ Process.killProcess(Process.myPid()) }, DIE_DELAY_MILLIS)
            }
        }
    })

    override fun onCreate() {
        super.onCreate()
        val intent = Intent(this, ActiveVaultReaderService::class.java)
        val bound = runCatching {
            bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrElse { error ->
            connectionError = error.javaClass.simpleName
            false
        }
        if (!bound) {
            connectionError = connectionError ?: "bindRejected"
        }
        brokerBinding = runCatching {
            bindService(
                Intent(this, ActiveVaultUnlockBrokerService::class.java),
                brokerConnection,
                Context.BIND_AUTO_CREATE,
            )
        }.getOrDefault(false)
        if (!brokerBinding) {
            brokerError = brokerError ?: "bindRejected"
        }
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        cancelTrackedLeases()
        runCatching { unbindService(connection) }
        if (brokerBinding) {
            runCatching { unbindService(brokerConnection) }
            brokerBinding = false
        }
        reader = null
        connected = false
        broker = null
        brokerConnected = false
        worker.quitSafely()
        super.onDestroy()
    }

    private fun dispatch(msg: Message): Bundle = when (msg.what) {
        CMD_STATUS -> status()
        CMD_REQUEST_LEASE -> requestLease(msg.data)
        CMD_LIST -> forwardLease(msg.data) { current, request -> current.list(request) }
        CMD_SEARCH -> forwardLease(msg.data) { current, request -> current.search(request) }
        CMD_DETAIL -> forwardLease(msg.data) { current, request -> current.detail(request) }
        CMD_COMPLETE -> endLease(msg.data, complete = true)
        CMD_CANCEL -> endLease(msg.data, complete = false)
        CMD_BROKER_REQUEST -> brokerRequest(msg.data)
        CMD_BROKER_CALLBACK -> brokerCallback()
        CMD_BROKER_CANCEL -> brokerCancel()
        CMD_BROKER_RESET -> brokerReset()
        CMD_BROKER_UNBIND -> brokerUnbind()
        CMD_E5_RESET -> e5Reset()
        CMD_E5_STATUS -> e5Status()
        CMD_DIE -> Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_OK)
        }
        else -> Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
        }
    }

    private fun status(): Bundle {
        val current = reader
        return Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_OK)
            putInt(KEY_CLIENT_PID, Process.myPid())
            putInt(KEY_CLIENT_UID, Process.myUid())
            putString(KEY_CLIENT_PROCESS_NAME, currentProcessName())
            putBoolean(KEY_CLIENT_RUNTIME_OWNER, ActiveVaultRuntime.isVaultOwnerProcess)
            putBoolean(KEY_CLIENT_RUNTIME_INITIALIZED, ActiveVaultRuntime.isInitialized)
            putBoolean(KEY_CLIENT_CONNECTED, connected && current != null)
            putInt(KEY_CLIENT_VERSION, ActiveVaultIpcProtocol.INTERFACE_VERSION)
            connectionError?.let { putString(KEY_CLIENT_ERROR, it) }
            putBoolean(KEY_CLIENT_BROKER_CONNECTED, brokerConnected && broker != null)
            brokerError?.let { putString(KEY_CLIENT_BROKER_ERROR, it) }
            putInt(KEY_E5_READER_DISCONNECTS, e5ReaderDisconnects)
            putInt(KEY_E5_READER_RECONNECTS, e5ReaderReconnects)
            putLong(KEY_E5_LAST_DISCONNECT_ELAPSED, e5LastDisconnectElapsed)
            putBoolean(KEY_E5_LEASE_ACTIVE_AT_DISCONNECT, e5LeaseActiveAtDisconnect)
            putBoolean(KEY_E5_POST_DEATH_READ_FAILED_CLOSED, e5PostDeathReadFailedClosed)
            e5LastReaderError?.let { putString(KEY_E5_LAST_READER_ERROR, it) }
            putInt(KEY_E5_TRACKED_LEASES, synchronized(leaseIds) { leaseIds.size })
        }
    }

    private fun brokerRequest(args: Bundle?): Bundle {
        val api = broker ?: return brokerUnavailable()
        val request = Bundle().apply {
            args?.let { putAll(it) }
            // The client only supplies the protocol version; identity and the
            // request id are always derived by the broker.
            putInt(KEY_CLIENT_VERSION, ActiveVaultIpcProtocol.INTERFACE_VERSION)
        }
        val reply = runCatching { api.requestUnlock(request, unlockCallback) }.getOrElse { error ->
            brokerError = error.javaClass.simpleName
            return brokerUnavailable()
        }
        return copyBrokerReply(reply)
    }

    private fun brokerCallback(): Bundle {
        val results = synchronized(callbackResults) { callbackResults.toList() }
        val elapsed = synchronized(callbackElapsed) { callbackElapsed.toList() }
        return Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_OK)
            putInt(KEY_CALLBACK_COUNT, results.size)
            val last = results.lastOrNull() ?: return@apply
            putStringArrayList(KEY_CALLBACK_KEYS, ArrayList(last.keySet()))
            putInt(KEY_CALLBACK_CODE, last.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1))
            last.getString(ActiveVaultIpcProtocol.KEY_FAILURE)?.let {
                putString(KEY_CALLBACK_FAILURE, it)
            }
            last.getString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE)?.let {
                putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, it)
            }
            if (last.containsKey(ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS)) {
                putLong(
                    ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS,
                    last.getLong(ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS),
                )
            }
            putLong(KEY_CALLBACK_ELAPSED_MS, elapsed.lastOrNull() ?: 0L)
        }
    }

    private fun brokerCancel(): Bundle {
        val api = broker ?: return brokerUnavailable()
        runCatching { api.cancel(Bundle()) }.onFailure { error ->
            brokerError = error.javaClass.simpleName
            return brokerUnavailable()
        }
        return Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_OK)
        }
    }

    private fun brokerReset(): Bundle {
        callbackResults.clear()
        callbackElapsed.clear()
        return Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_OK)
        }
    }

    private fun brokerUnbind(): Bundle {
        if (brokerBinding) {
            brokerBinding = false
            runCatching { unbindService(brokerConnection) }
            broker = null
            brokerConnected = false
        }
        return Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_OK)
        }
    }

    private fun copyBrokerReply(reply: Bundle): Bundle = Bundle().apply {
        putInt(
            ActiveVaultIpcProtocol.KEY_CODE,
            reply.getInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_INTERNAL),
        )
        reply.getString(ActiveVaultIpcProtocol.KEY_FAILURE)?.let {
            putString(ActiveVaultIpcProtocol.KEY_FAILURE, it)
        }
        reply.getString(ActiveVaultIpcProtocol.KEY_REQUEST_ID)?.let {
            putString(ActiveVaultIpcProtocol.KEY_REQUEST_ID, it)
        }
        if (reply.containsKey(ActiveVaultIpcProtocol.KEY_DATABASE_ID)) {
            putLong(
                ActiveVaultIpcProtocol.KEY_DATABASE_ID,
                reply.getLong(ActiveVaultIpcProtocol.KEY_DATABASE_ID),
            )
        }
        reply.getString(ActiveVaultIpcProtocol.KEY_DATABASE_NAME)?.let {
            putString(ActiveVaultIpcProtocol.KEY_DATABASE_NAME, it)
        }
    }

    private fun brokerUnavailable(): Bundle = Bundle().apply {
        putInt(
            ActiveVaultIpcProtocol.KEY_CODE,
            ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE,
        )
        brokerError?.let { putString(KEY_CLIENT_BROKER_ERROR, it) }
    }

    private fun requestLease(args: Bundle?): Bundle {
        val current = reader ?: return unavailable()
        val grantHandle = args?.getString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE)
        val purpose = args?.getString(ActiveVaultIpcProtocol.KEY_PURPOSE)
        if (grantHandle.isNullOrBlank() || purpose.isNullOrBlank()) {
            return Bundle().apply {
                putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }
        }
        val request = Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CLIENT_VERSION, ActiveVaultIpcProtocol.INTERFACE_VERSION)
            putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, grantHandle)
            putString(ActiveVaultIpcProtocol.KEY_PURPOSE, purpose)
            // IME leases are panel-scoped; this debug client only exercises PASSWORDS.
            if (purpose == ActiveVaultPurpose.IME.name) {
                putString(ActiveVaultIpcProtocol.KEY_PANEL, ActiveVaultPanel.PASSWORDS.name)
            }
        }
        val reply = current.requestLease(request, deathToken)
        val leaseId = reply.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID)
        if (reply.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1) == ActiveVaultIpcProtocol.CODE_OK &&
            leaseId != null
        ) {
            leaseIds.add(leaseId)
        }
        return copyReply(reply)
    }

    private fun endLease(args: Bundle?, complete: Boolean): Bundle {
        val current = reader ?: return unavailable()
        val request = leaseRequest(args) ?: return invalidRequest()
        val reply = if (complete) current.complete(request) else current.cancel(request)
        val leaseId = args?.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID)
        if (leaseId != null) leaseIds.remove(leaseId)
        return copyReply(reply)
    }

    private fun forwardLease(
        args: Bundle?,
        call: (IActiveVaultReader, Bundle) -> Bundle,
    ): Bundle {
        val current = reader ?: return unavailable()
        val request = leaseRequest(args) ?: return invalidRequest()
        return copyReply(call(current, request))
    }

    private fun cancelTrackedLeases() {
        val current = reader ?: return
        val pending = synchronized(leaseIds) { leaseIds.toList() }
        pending.forEach { leaseId ->
            runCatching {
                current.cancel(Bundle().apply {
                    putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, leaseId)
                })
            }
        }
        leaseIds.clear()
    }

    private fun leaseRequest(args: Bundle?): Bundle? {
        val leaseId = args?.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID)
        if (leaseId.isNullOrBlank()) return null
        return Bundle().apply {
            putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, leaseId)
            args.getString(ActiveVaultIpcProtocol.KEY_QUERY)?.let {
                putString(ActiveVaultIpcProtocol.KEY_QUERY, it)
            }
            args.getString(ActiveVaultIpcProtocol.KEY_ENTRY_UUID)?.let {
                putString(ActiveVaultIpcProtocol.KEY_ENTRY_UUID, it)
            }
        }
    }

    private fun copyReply(reply: Bundle): Bundle =
        Bundle().apply {
            putInt(
                ActiveVaultIpcProtocol.KEY_CODE,
                reply.getInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_INTERNAL),
            )
            reply.getString(ActiveVaultIpcProtocol.KEY_FAILURE)?.let {
                putString(ActiveVaultIpcProtocol.KEY_FAILURE, it)
            }
            reply.getString(ActiveVaultIpcProtocol.KEY_REQUEST_ID)?.let {
                putString(ActiveVaultIpcProtocol.KEY_REQUEST_ID, it)
            }
            reply.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID)?.let {
                putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, it)
            }
            if (reply.containsKey(ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS)) {
                putLong(
                    ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS,
                    reply.getLong(ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS),
                )
            }
            @Suppress("DEPRECATION")
            reply.getParcelableArrayList<Bundle>(ActiveVaultIpcProtocol.KEY_ENTRIES)?.let {
                putParcelableArrayList(ActiveVaultIpcProtocol.KEY_ENTRIES, it)
            }
            @Suppress("DEPRECATION")
            reply.getBundle(ActiveVaultIpcProtocol.KEY_ENTRY)?.let {
                putBundle(ActiveVaultIpcProtocol.KEY_ENTRY, it)
            }
        }

    private fun unavailable(): Bundle = Bundle().apply {
        putInt(
            ActiveVaultIpcProtocol.KEY_CODE,
            ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE,
        )
        connectionError?.let { putString(KEY_CLIENT_ERROR, it) }
    }

    private fun invalidRequest(): Bundle = Bundle().apply {
        putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
    }

    private fun e5Reset(): Bundle {
        synchronized(E5_LOCK) {
            e5ReaderDisconnects = 0
            e5ReaderReconnects = 0
            e5LastDisconnectElapsed = 0L
            e5LeaseActiveAtDisconnect = false
            e5PostDeathReadFailedClosed = false
            e5LastReaderError = null
        }
        synchronized(leaseIds) { leaseIds.clear() }
        readerLossRecorded = false
        return ok()
    }

    private fun e5Status(): Bundle = Bundle().apply {
        putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_OK)
        putInt(KEY_CLIENT_PID, Process.myPid())
        putInt(KEY_E5_READER_DISCONNECTS, e5ReaderDisconnects)
        putInt(KEY_E5_READER_RECONNECTS, e5ReaderReconnects)
        putLong(KEY_E5_LAST_DISCONNECT_ELAPSED, e5LastDisconnectElapsed)
        putBoolean(KEY_E5_LEASE_ACTIVE_AT_DISCONNECT, e5LeaseActiveAtDisconnect)
        putBoolean(KEY_E5_POST_DEATH_READ_FAILED_CLOSED, e5PostDeathReadFailedClosed)
        e5LastReaderError?.let { putString(KEY_E5_LAST_READER_ERROR, it) }
        putInt(KEY_E5_TRACKED_LEASES, synchronized(leaseIds) { leaseIds.size })
    }

    private fun e5OnReaderReconnected(): Boolean {
        readerLossRecorded = false
        return synchronized(E5_LOCK) {
            if (e5ReaderDisconnects > 0) {
                e5ReaderReconnects += 1
                true
            } else {
                false
            }
        }
    }

    private fun recordReaderLoss(reason: String, api: IActiveVaultReader?) {
        if (readerLossRecorded) return
        readerLossRecorded = true
        val elapsed = SystemClock.elapsedRealtime()
        val leaseId = synchronized(leaseIds) { leaseIds.firstOrNull() }
        val tracked = synchronized(leaseIds) { leaseIds.size }
        var failedClosed = false
        if (api != null && leaseId != null) {
            failedClosed = try {
                val reply = api.list(Bundle().apply {
                    putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, leaseId)
                })
                reply.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1) !=
                    ActiveVaultIpcProtocol.CODE_OK
            } catch (_: Exception) {
                true
            }
        }
        synchronized(E5_LOCK) {
            e5ReaderDisconnects += 1
            e5LastDisconnectElapsed = elapsed
            e5LeaseActiveAtDisconnect = tracked > 0
            e5PostDeathReadFailedClosed = failedClosed
            e5LastReaderError = reason
        }
        Log.d(
            TAG,
            "reader lost reason=$reason tracked=$tracked failedClosed=$failedClosed",
        )
    }

    private fun ok(): Bundle = Bundle().apply {
        putInt(ActiveVaultIpcProtocol.KEY_CODE, ActiveVaultIpcProtocol.CODE_OK)
    }

    private fun currentProcessName(): String? =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            runCatching {
                String(File("/proc/self/cmdline").readBytes(), Charsets.UTF_8)
                    .substringBefore('\u0000')
            }.getOrNull()
        }

    companion object {
        const val CMD_STATUS = 1
        const val CMD_REQUEST_LEASE = 2
        const val CMD_LIST = 3
        const val CMD_SEARCH = 4
        const val CMD_DETAIL = 5
        const val CMD_COMPLETE = 6
        const val CMD_CANCEL = 7
        const val CMD_DIE = 8
        const val CMD_BROKER_REQUEST = 21
        const val CMD_BROKER_CALLBACK = 22
        const val CMD_BROKER_CANCEL = 23
        const val CMD_BROKER_RESET = 24
        const val CMD_BROKER_UNBIND = 25
        const val CMD_E5_RESET = 26
        const val CMD_E5_STATUS = 27

        const val KEY_CALLBACK_COUNT = "callbackCount"
        const val KEY_CALLBACK_KEYS = "callbackKeys"
        const val KEY_CALLBACK_CODE = "callbackCode"
        const val KEY_CALLBACK_FAILURE = "callbackFailure"
        const val KEY_CALLBACK_ELAPSED_MS = "callbackElapsedMs"
        const val KEY_CLIENT_BROKER_CONNECTED = "clientBrokerConnected"
        const val KEY_CLIENT_BROKER_ERROR = "clientBrokerError"

        const val KEY_CLIENT_PID = "clientPid"
        const val KEY_CLIENT_UID = "clientUid"
        const val KEY_CLIENT_PROCESS_NAME = "clientProcessName"
        const val KEY_CLIENT_RUNTIME_OWNER = "clientRuntimeOwner"
        const val KEY_CLIENT_RUNTIME_INITIALIZED = "clientRuntimeInitialized"
        const val KEY_CLIENT_CONNECTED = "clientConnected"
        const val KEY_CLIENT_VERSION = "clientVersion"
        const val KEY_CLIENT_ERROR = "clientError"

        const val KEY_E5_READER_DISCONNECTS = "e5ReaderDisconnects"
        const val KEY_E5_READER_RECONNECTS = "e5ReaderReconnects"
        const val KEY_E5_LAST_DISCONNECT_ELAPSED = "e5LastDisconnectElapsed"
        const val KEY_E5_LEASE_ACTIVE_AT_DISCONNECT = "e5LeaseActiveAtDisconnect"
        const val KEY_E5_POST_DEATH_READ_FAILED_CLOSED = "e5PostDeathReadFailedClosed"
        const val KEY_E5_LAST_READER_ERROR = "e5LastReaderError"
        const val KEY_E5_TRACKED_LEASES = "e5TrackedLeases"

        // Process-wide evidence survives service re-creation inside :ime.
        private val E5_LOCK = Any()

        @Volatile
        private var e5ReaderDisconnects: Int = 0

        @Volatile
        private var e5ReaderReconnects: Int = 0

        @Volatile
        private var e5LastDisconnectElapsed: Long = 0L

        @Volatile
        private var e5LeaseActiveAtDisconnect: Boolean = false

        @Volatile
        private var e5PostDeathReadFailedClosed: Boolean = false

        @Volatile
        private var e5LastReaderError: String? = null

        private const val TAG = "Kdx04cClient"
        private const val DIE_DELAY_MILLIS = 200L
    }
}
