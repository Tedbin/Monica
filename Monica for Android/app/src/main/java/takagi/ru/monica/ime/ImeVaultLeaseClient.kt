package takagi.ru.monica.ime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import takagi.ru.monica.data.ImeCustomFieldRow
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultIpcProtocol
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultPanelEntry
import takagi.ru.monica.keepass.ActiveVaultPanelFieldValue
import takagi.ru.monica.keepass.ActiveVaultPanelOtp
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReaderService
import takagi.ru.monica.keepass.ActiveVaultUnlockBrokerService
import takagi.ru.monica.keepass.IActiveVaultReader
import takagi.ru.monica.keepass.IActiveVaultUnlockBroker
import takagi.ru.monica.keepass.IActiveVaultUnlockCallback

/**
 * `:ime`-side client for the main-process unlock broker and reader lease.
 *
 * It never opens a vault, never treats a legacy session as authorization and
 * keeps secrets out of its metadata snapshot. Binder traffic runs off the main
 * thread; connection and listener callbacks are delivered on main. A lost
 * connection, expiry or terminal read failure clears the snapshot and asks the
 * IME to return to its "unlock required" panel without any Room fallback.
 */
internal class ImeVaultLeaseClient(
    context: Context,
    private val listener: Listener,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    interface Listener {
        fun onUnlocked(snapshot: ImeVaultLeaseSnapshot)
        fun onFailed(code: Int)
        fun onLeaseLost()
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val state = ImeVaultLeaseState(clock)

    private var broker: IActiveVaultUnlockBroker? = null
    private var reader: IActiveVaultReader? = null
    private var brokerConnection: ServiceConnection? = null
    private var readerConnection: ServiceConnection? = null

    private var databaseId = -1L
    private var databaseName = ""
    private var panel: ActiveVaultPanel = ActiveVaultPanel.PASSWORDS
    private var requestGeneration = 0L
    private var requestPending = false
    private var leaseLostNotified = false
    private var grantHandle: String? = null
    private var leaseId: String? = null
    private var pendingCallback: IActiveVaultUnlockCallback? = null
    private var requestTimeoutJob: Job? = null
    private var leaseExpiryJob: Job? = null

    /**
     * Connections are created per request so an asynchronous end call for an
     * old lease can never unbind the connection of a newer request.
     */
    private fun createBrokerConnection(generation: Long): ServiceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val api = service?.let { IActiveVaultUnlockBroker.Stub.asInterface(it) }
                if (api == null) {
                    fail(generation, ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
                    return
                }
                if (!isCurrentRequest(generation)) {
                    unbindQuietly(this)
                    return
                }
                broker = api
                scope.launch { sendRequest(generation, api) }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (!isCurrentRequest(generation)) return
                broker = null
                if (state.hasActiveLease()) loseLease()
                else fail(generation, ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
            }

            override fun onBindingDied(name: ComponentName?) {
                if (!isCurrentRequest(generation)) return
                broker = null
                if (state.hasActiveLease()) loseLease()
                else fail(generation, ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
            }

            override fun onNullBinding(name: ComponentName?) {
                fail(generation, ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
            }
        }

    private fun createReaderConnection(generation: Long): ServiceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val api = service?.let { IActiveVaultReader.Stub.asInterface(it) }
                if (api == null) {
                    fail(generation, ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
                    return
                }
                if (!isCurrentRequest(generation)) {
                    unbindQuietly(this)
                    return
                }
                reader = api
                scope.launch { redeemGrant(generation, api) }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (!isCurrentRequest(generation)) return
                reader = null
                loseLease()
            }

            override fun onBindingDied(name: ComponentName?) {
                if (!isCurrentRequest(generation)) return
                reader = null
                loseLease()
            }

            override fun onNullBinding(name: ComponentName?) {
                fail(generation, ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
            }
        }

    /** Starts one user-presence request for one panel; call on the main thread. */
    fun requestUnlock(
        databaseId: Long,
        databaseName: String,
        panel: ActiveVaultPanel,
    ) {
        endAndRelease(complete = false)
        leaseLostNotified = false
        val generation = state.beginRequest()
        this.databaseId = databaseId
        this.databaseName = databaseName
        this.panel = panel
        requestGeneration = generation
        if (databaseId <= 0L) {
            fail(generation, ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            return
        }
        requestPending = true
        val connection = createBrokerConnection(generation)
        brokerConnection = connection
        val bound = runCatching {
            appContext.bindService(
                Intent(appContext, ActiveVaultUnlockBrokerService::class.java),
                connection,
                Context.BIND_AUTO_CREATE,
            )
        }.getOrDefault(false)
        if (!bound) {
            brokerConnection = null
            fail(generation, ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
            return
        }
    }

    /** Ends the active request as cancelled; never notifies the listener. */
    fun release() {
        endAndRelease(complete = false)
    }

    /** Ends the active request as completed; never notifies the listener. */
    fun complete() {
        endAndRelease(complete = true)
    }

    fun hasActiveLease(): Boolean = state.hasActiveLease()

    /**
     * True when a published lease reached its local deadline without an
     * explicit end. The listener is notified so the IME drops metadata instead
     * of leaving a stale panel visible after the TTL.
     */
    fun expireIfNeeded(): Boolean {
        if (leaseId == null || state.snapshot() != null) return false
        loseLease()
        return true
    }

    fun currentSnapshot(): ImeVaultLeaseSnapshot? = state.snapshot()

    fun currentPanel(): ActiveVaultPanel? = state.snapshot()?.panel

    fun isCurrentEntry(entryUuid: String): Boolean =
        state.snapshot()?.entries?.any { it.uuid == entryUuid } == true

    fun isCurrentPanelEntry(panelId: String): Boolean =
        state.snapshot()?.panelEntries?.any { it.panelId == panelId } == true

    /** Explicit user fill only: fetches the selected entry outside the cached list. */
    suspend fun detail(entryUuid: String): ActiveVaultEntry? {
        if (entryUuid.isBlank()) return null
        val snapshot = state.snapshot() ?: return null
        val api = reader ?: return null
        val reply = try {
            withContext(Dispatchers.IO) {
                api.detail(Bundle().apply {
                    putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, snapshot.leaseId)
                    putString(ActiveVaultIpcProtocol.KEY_ENTRY_UUID, entryUuid)
                })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleReaderFailure(error)
            return null
        }
        val code = reply.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1)
        if (code != ActiveVaultIpcProtocol.CODE_OK) {
            if (isTerminal(code)) withContext(Dispatchers.Main.immediate) { loseLease() }
            return null
        }
        val entry = reply.getBundle(ActiveVaultIpcProtocol.KEY_ENTRY)
            ?: return null
        return parseEntry(entry, snapshot.databaseId, includeSecrets = true)
    }

    suspend fun customFieldRows(entryUuid: String): List<ImeCustomFieldRow> =
        detail(entryUuid)?.customFields.orEmpty().entries.map { (key, _) ->
            ImeCustomFieldRow(
                id = imeLeaseCustomFieldId(key),
                label = key,
                isProtected = false,
            )
        }

    suspend fun customFieldValue(entryUuid: String, fieldId: Long): String? =
        detail(entryUuid)?.customFields.orEmpty().entries
            .firstOrNull { imeLeaseCustomFieldId(it.key) == fieldId }
            ?.value

    /** Explicit user fill only: one current OTP code generated in the main process. */
    suspend fun fetchOtp(panelId: String): ActiveVaultPanelOtp? {
        if (panelId.isBlank()) return null
        val snapshot = state.snapshot() ?: return null
        if (snapshot.panel != ActiveVaultPanel.AUTHENTICATORS) return null
        val api = reader ?: return null
        val reply = try {
            withContext(Dispatchers.IO) {
                api.panelOtpCode(Bundle().apply {
                    putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, snapshot.leaseId)
                    putString(ActiveVaultIpcProtocol.KEY_PANEL, snapshot.panel.name)
                    putString(ActiveVaultIpcProtocol.KEY_PANEL_ID, panelId)
                })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleReaderFailure(error)
            return null
        }
        val code = reply.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1)
        if (code != ActiveVaultIpcProtocol.CODE_OK) {
            if (isTerminal(code)) withContext(Dispatchers.Main.immediate) { loseLease() }
            return null
        }
        return ActiveVaultPanelOtp(
            code = reply.getString(ActiveVaultIpcProtocol.KEY_OTP_CODE).orEmpty(),
            remainingSeconds = reply.getInt(ActiveVaultIpcProtocol.KEY_REMAINING_SECONDS, 0),
            periodSeconds = reply.getInt(ActiveVaultIpcProtocol.KEY_PERIOD_SECONDS, 0),
        ).takeIf { it.code.isNotBlank() }
    }

    /** Explicit user fill only: wallet values for the selected labels. */
    suspend fun fetchFields(
        panelId: String,
        labels: List<String>,
    ): List<ActiveVaultPanelFieldValue>? {
        if (panelId.isBlank()) return null
        val snapshot = state.snapshot() ?: return null
        if (snapshot.panel != ActiveVaultPanel.DOCUMENTS) return null
        val api = reader ?: return null
        val reply = try {
            withContext(Dispatchers.IO) {
                api.panelFillFields(Bundle().apply {
                    putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, snapshot.leaseId)
                    putString(ActiveVaultIpcProtocol.KEY_PANEL, snapshot.panel.name)
                    putString(ActiveVaultIpcProtocol.KEY_PANEL_ID, panelId)
                    putStringArrayList(
                        ActiveVaultIpcProtocol.KEY_FIELD_LABELS,
                        ArrayList(labels),
                    )
                })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleReaderFailure(error)
            return null
        }
        val code = reply.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1)
        if (code != ActiveVaultIpcProtocol.CODE_OK) {
            if (isTerminal(code)) withContext(Dispatchers.Main.immediate) { loseLease() }
            return null
        }
        @Suppress("DEPRECATION")
        val encoded = reply.getParcelableArrayList<Bundle>(ActiveVaultIpcProtocol.KEY_FIELDS)
            ?: return emptyList()
        return encoded.mapNotNull { field ->
            val label = field.getString(ActiveVaultIpcProtocol.KEY_FIELD_LABEL)
            val value = field.getString(ActiveVaultIpcProtocol.KEY_FIELD_VALUE)
            if (label.isNullOrBlank() || value.isNullOrEmpty()) {
                null
            } else {
                ActiveVaultPanelFieldValue(label, value)
            }
        }
    }

    /** Lightweight liveness probe used to notice a lock while the IME is idle. */
    suspend fun remainingLeaseMillis(): Long? {
        val snapshot = state.snapshot() ?: return null
        val api = reader ?: return null
        val reply = try {
            withContext(Dispatchers.IO) {
                api.leaseStatus(Bundle().apply {
                    putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, snapshot.leaseId)
                })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            handleReaderFailure(error)
            return null
        }
        val code = reply.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1)
        if (code != ActiveVaultIpcProtocol.CODE_OK) {
            if (isTerminal(code)) withContext(Dispatchers.Main.immediate) { loseLease() }
            return null
        }
        return reply.getLong(ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS, 0L)
    }

    private suspend fun sendRequest(
        generation: Long,
        api: IActiveVaultUnlockBroker,
    ) {
        if (!isCurrentRequest(generation)) return
        val callback = object : IActiveVaultUnlockCallback.Stub() {
            override fun onResult(result: Bundle?) {
                val code = result?.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1) ?: -1
                val grant = result?.getString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE)
                scope.launch { handleUnlockResult(generation, code, grant) }
            }
        }
        pendingCallback = callback
        val request = Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CLIENT_VERSION, ActiveVaultIpcProtocol.INTERFACE_VERSION)
            putString(ActiveVaultIpcProtocol.KEY_PURPOSE, ActiveVaultPurpose.IME.name)
            putLong(ActiveVaultIpcProtocol.KEY_DATABASE_ID, databaseId)
        }
        val reply = withContext(Dispatchers.IO) {
            runCatching { api.requestUnlock(request, callback) }.getOrNull()
        }
        if (!isCurrentRequest(generation)) return
        val code = reply?.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1)
            ?: ActiveVaultIpcProtocol.CODE_INTERNAL
        if (code != ActiveVaultIpcProtocol.CODE_OK) {
            fail(generation, code)
            return
        }
        val acceptedRequestId = reply?.getString(ActiveVaultIpcProtocol.KEY_REQUEST_ID)
        if (acceptedRequestId.isNullOrBlank()) {
            fail(generation, ActiveVaultIpcProtocol.CODE_INTERNAL)
            return
        }
        startRequestTimeout(generation)
    }

    private fun handleUnlockResult(generation: Long, code: Int, grant: String?) {
        if (!isCurrentRequest(generation)) return
        if (code != ActiveVaultIpcProtocol.CODE_OK) {
            fail(generation, code)
            return
        }
        if (grant.isNullOrBlank()) {
            fail(generation, ActiveVaultIpcProtocol.CODE_INTERNAL)
            return
        }
        grantHandle = grant
        bindReader(generation)
    }

    private fun bindReader(generation: Long) {
        if (!isCurrentRequest(generation)) return
        if (readerConnection != null) return
        val connection = createReaderConnection(generation)
        readerConnection = connection
        val bound = runCatching {
            appContext.bindService(
                Intent(appContext, ActiveVaultReaderService::class.java),
                connection,
                Context.BIND_AUTO_CREATE,
            )
        }.getOrDefault(false)
        if (!bound) {
            readerConnection = null
            fail(generation, ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
            return
        }
    }

    private suspend fun redeemGrant(
        generation: Long,
        api: IActiveVaultReader,
    ) {
        if (!isCurrentRequest(generation)) return
        val handle = grantHandle ?: run {
            fail(generation, ActiveVaultIpcProtocol.CODE_GRANT_INVALID)
            return
        }
        grantHandle = null
        val deathToken = Binder()
        val requestedPanel = panel
        val reply = withContext(Dispatchers.IO) {
            runCatching {
                api.requestLease(
                    Bundle().apply {
                        putInt(
                            ActiveVaultIpcProtocol.KEY_CLIENT_VERSION,
                            ActiveVaultIpcProtocol.INTERFACE_VERSION,
                        )
                        putString(ActiveVaultIpcProtocol.KEY_PURPOSE, ActiveVaultPurpose.IME.name)
                        putString(ActiveVaultIpcProtocol.KEY_PANEL, requestedPanel.name)
                        putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, handle)
                    },
                    deathToken,
                )
            }.getOrNull()
        }
        if (!isCurrentRequest(generation)) {
            cancelLeaseQuietly(api, reply)
            return
        }
        val code = reply?.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1)
            ?: ActiveVaultIpcProtocol.CODE_INTERNAL
        if (code != ActiveVaultIpcProtocol.CODE_OK) {
            fail(generation, code)
            return
        }
        val acquiredLeaseId = reply?.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID)
        if (acquiredLeaseId.isNullOrBlank()) {
            fail(generation, ActiveVaultIpcProtocol.CODE_INTERNAL)
            return
        }
        leaseId = acquiredLeaseId
        val expiresInMillis = reply?.getLong(
            ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS,
            0L,
        )?.coerceAtLeast(0L) ?: 0L
        if (expiresInMillis <= 0L) {
            cancelLeaseQuietly(api, reply)
            fail(generation, ActiveVaultIpcProtocol.CODE_EXPIRED)
            return
        }
        val listReply = withContext(Dispatchers.IO) {
            runCatching {
                if (requestedPanel == ActiveVaultPanel.PASSWORDS) {
                    api.list(Bundle().apply {
                        putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, acquiredLeaseId)
                    })
                } else {
                    api.listPanel(Bundle().apply {
                        putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, acquiredLeaseId)
                        putString(ActiveVaultIpcProtocol.KEY_PANEL, requestedPanel.name)
                        putString(ActiveVaultIpcProtocol.KEY_QUERY, "")
                    })
                }
            }.getOrNull()
        }
        if (!isCurrentRequest(generation)) {
            cancelLeaseQuietly(api, reply)
            return
        }
        val listCode = listReply?.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1)
            ?: ActiveVaultIpcProtocol.CODE_INTERNAL
        val entries = if (listCode == ActiveVaultIpcProtocol.CODE_OK &&
            requestedPanel == ActiveVaultPanel.PASSWORDS
        ) {
            parseList(listReply, databaseId)
        } else {
            null
        }
        val panelEntries = if (listCode == ActiveVaultIpcProtocol.CODE_OK &&
            requestedPanel != ActiveVaultPanel.PASSWORDS
        ) {
            parsePanelList(listReply)
        } else {
            null
        }
        if (listCode != ActiveVaultIpcProtocol.CODE_OK ||
            (requestedPanel == ActiveVaultPanel.PASSWORDS && entries == null) ||
            (requestedPanel != ActiveVaultPanel.PASSWORDS && panelEntries == null)
        ) {
            cancelLeaseQuietly(api, reply)
            fail(
                generation,
                listCode.takeIf { it != ActiveVaultIpcProtocol.CODE_OK }
                    ?: ActiveVaultIpcProtocol.CODE_INTERNAL,
            )
            return
        }
        val published = state.publish(
            generationAtStart = generation,
            databaseId = databaseId,
            databaseName = databaseName,
            leaseId = acquiredLeaseId,
            panel = requestedPanel,
            expiresAtMillis = clock() + expiresInMillis,
            entries = entries.orEmpty(),
            panelEntries = panelEntries.orEmpty(),
        )
        val snapshot = if (published) state.snapshot() else null
        if (snapshot == null) {
            cancelLeaseQuietly(api, reply)
            loseLease()
            return
        }
        requestPending = false
        requestTimeoutJob?.cancel()
        requestTimeoutJob = null
        // The reader has already minted the lease and told the broker, so the
        // unlock Activity no longer depends on this binding.
        unbindBroker()
        applyLeaseTimeout(generation, expiresInMillis)
        listener.onUnlocked(snapshot)
    }

    private fun applyLeaseTimeout(generation: Long, expiresInMillis: Long) {
        leaseExpiryJob?.cancel()
        leaseExpiryJob = scope.launch {
            delay(expiresInMillis)
            if (generation != state.currentGeneration()) return@launch
            if (state.snapshot() != null) {
                // Wall-clock jitter moved the deadline; wait out the remainder.
                val remaining = (state.snapshot()?.expiresAtMillis ?: 0L) - clock()
                if (remaining > 0L) {
                    delay(remaining)
                }
                if (generation != state.currentGeneration()) return@launch
            }
            loseLease()
        }
    }

    private fun startRequestTimeout(generation: Long) {
        requestTimeoutJob?.cancel()
        requestTimeoutJob = scope.launch {
            delay(REQUEST_TIMEOUT_MILLIS)
            if (!isCurrentRequest(generation)) return@launch
            val api = broker
            if (api != null) {
                withContext(Dispatchers.IO) {
                    runCatching { api.cancel(Bundle()) }
                }
            }
            fail(generation, ActiveVaultIpcProtocol.CODE_UNLOCK_TIMEOUT)
        }
    }

    private fun fail(generation: Long, code: Int) {
        if (!isCurrentRequest(generation)) return
        requestPending = false
        endAndRelease(complete = false)
        listener.onFailed(code)
    }

    private fun loseLease() {
        if (leaseLostNotified) return
        val hadAuthorization = requestPending || state.currentGeneration() > 0L
        leaseLostNotified = true
        requestPending = false
        endAndRelease(complete = false)
        if (hadAuthorization) listener.onLeaseLost()
    }

    private fun isCurrentRequest(generation: Long): Boolean =
        generation > 0L && generation == requestGeneration &&
            generation == state.currentGeneration()

    /**
     * Clears local authorization first, then tells the reader why the request
     * ended. The binding stays alive until that reply so `onUnbind` cannot
     * cancel the lease before the explicit outcome is recorded.
     */
    private fun endAndRelease(complete: Boolean) {
        val api = reader
        val endedLeaseId = leaseId
        val endedBroker = brokerConnection
        val endedReader = readerConnection
        requestPending = false
        requestTimeoutJob?.cancel()
        requestTimeoutJob = null
        leaseExpiryJob?.cancel()
        leaseExpiryJob = null
        pendingCallback = null
        grantHandle = null
        leaseId = null
        broker = null
        reader = null
        brokerConnection = null
        readerConnection = null
        state.clear()
        if (api == null || endedLeaseId == null) {
            unbindQuietly(endedBroker)
            unbindQuietly(endedReader)
            return
        }
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val request = Bundle().apply {
                        putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, endedLeaseId)
                    }
                    if (complete) api.complete(request) else api.cancel(request)
                }
            }
            unbindQuietly(endedBroker)
            unbindQuietly(endedReader)
        }
    }

    private fun cancelLeaseQuietly(api: IActiveVaultReader, reply: Bundle?) {
        val id = reply?.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID) ?: leaseId ?: return
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    api.cancel(Bundle().apply {
                        putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, id)
                    })
                }
            }
        }
    }

    private fun unbindBroker() {
        val connection = brokerConnection ?: return
        brokerConnection = null
        broker = null
        unbindQuietly(connection)
    }

    private fun unbindQuietly(connection: ServiceConnection?) {
        if (connection == null) return
        runCatching { appContext.unbindService(connection) }
    }

    private fun parseList(
        bundle: Bundle?,
        databaseId: Long,
    ): List<ActiveVaultEntry>? {
        if (bundle == null) return null
        @Suppress("DEPRECATION")
        val encoded = bundle.getParcelableArrayList<Bundle>(ActiveVaultIpcProtocol.KEY_ENTRIES)
            ?: return emptyList()
        return encoded.map { entry ->
            parseEntry(entry, databaseId, includeSecrets = false) ?: return null
        }
    }

    private fun parsePanelList(bundle: Bundle?): List<ActiveVaultPanelEntry>? {
        if (bundle == null) return null
        @Suppress("DEPRECATION")
        val encoded = bundle.getParcelableArrayList<Bundle>(
            ActiveVaultIpcProtocol.KEY_PANEL_ENTRIES
        ) ?: return emptyList()
        return encoded.map { entry ->
            val panelId = entry.getString(ActiveVaultIpcProtocol.KEY_PANEL_ID)
            if (panelId.isNullOrBlank()) return null
            ActiveVaultPanelEntry(
                panelId = panelId,
                title = entry.getString(ActiveVaultIpcProtocol.KEY_TITLE).orEmpty(),
                subtitle = entry.getString(ActiveVaultIpcProtocol.KEY_SUBTITLE).orEmpty(),
                typeLabel = entry.getString(ActiveVaultIpcProtocol.KEY_TYPE_LABEL).orEmpty(),
                isFavorite = entry.getBoolean(ActiveVaultIpcProtocol.KEY_FAVORITE, false),
                groupPath = entry.getString(ActiveVaultIpcProtocol.KEY_GROUP_PATH).orEmpty(),
                fieldLabels = entry.getStringArrayList(
                    ActiveVaultIpcProtocol.KEY_FIELD_LABELS
                ).orEmpty(),
                otpAvailable = entry.getBoolean(
                    ActiveVaultIpcProtocol.KEY_OTP_AVAILABLE,
                    false,
                ),
                otpPeriodSeconds = entry.getInt(
                    ActiveVaultIpcProtocol.KEY_OTP_PERIOD_SECONDS,
                    0,
                ),
            )
        }
    }

    private fun parseEntry(
        bundle: Bundle,
        databaseId: Long,
        includeSecrets: Boolean,
    ): ActiveVaultEntry? {
        val uuid = bundle.getString(ActiveVaultIpcProtocol.KEY_UUID) ?: return null
        val customKeys = bundle.getStringArrayList(ActiveVaultIpcProtocol.KEY_CUSTOM_KEYS)
            .orEmpty()
        val customValues = bundle.getStringArrayList(ActiveVaultIpcProtocol.KEY_CUSTOM_VALUES)
            .orEmpty()
        val customFields = if (includeSecrets && customKeys.size == customValues.size) {
            customKeys.indices.associate { index -> customKeys[index] to customValues[index] }
        } else {
            emptyMap()
        }
        return ActiveVaultEntry(
            databaseId = databaseId,
            uuid = uuid,
            title = bundle.getString(ActiveVaultIpcProtocol.KEY_TITLE).orEmpty(),
            userName = bundle.getString(ActiveVaultIpcProtocol.KEY_USER_NAME).orEmpty(),
            password = if (includeSecrets) {
                bundle.getString(ActiveVaultIpcProtocol.KEY_PASSWORD).orEmpty()
            } else {
                ""
            },
            url = bundle.getString(ActiveVaultIpcProtocol.KEY_URL).orEmpty(),
            notes = if (includeSecrets) {
                bundle.getString(ActiveVaultIpcProtocol.KEY_NOTES).orEmpty()
            } else {
                ""
            },
            customFields = customFields,
            groupPath = bundle.getString(ActiveVaultIpcProtocol.KEY_GROUP_PATH).orEmpty(),
        )
    }

    private fun isTerminal(code: Int): Boolean = code in TERMINAL_CODES

    /**
     * A dead or disconnected reader is a terminal lease failure even when the
     * framework has not delivered its connection callback yet. Keeping the
     * cached metadata until the TTL would leave the IME authorized after the
     * main process died.
     */
    private suspend fun handleReaderFailure(error: Throwable) {
        if (!isLeaseTransportFailure(error)) return
        withContext(Dispatchers.Main.immediate) { loseLease() }
    }

    private companion object {
        // The broker expires a request after 60s; allow the Activity to report first.
        private const val REQUEST_TIMEOUT_MILLIS = 65_000L
        private val TERMINAL_CODES = setOf(
            ActiveVaultIpcProtocol.CODE_LOCKED,
            ActiveVaultIpcProtocol.CODE_EXPIRED,
            ActiveVaultIpcProtocol.CODE_REQUEST_COMPLETED,
            ActiveVaultIpcProtocol.CODE_REQUEST_CANCELLED,
            ActiveVaultIpcProtocol.CODE_UNKNOWN_LEASE,
            ActiveVaultIpcProtocol.CODE_SOURCE_CHANGED,
            ActiveVaultIpcProtocol.CODE_CALLER_REJECTED,
            ActiveVaultIpcProtocol.CODE_GRANT_INVALID,
        )
    }
}

internal fun isLeaseTransportFailure(error: Throwable): Boolean =
    error is RemoteException || error is SecurityException

internal fun imeLeaseEntryId(entryUuid: String): Long = fnv1a64("entry:$entryUuid")

internal fun imeLeaseCustomFieldId(label: String): Long = fnv1a64("field:$label")

private fun fnv1a64(value: String): Long {
    var hash = -0x340d631b7bdddcdbL
    for (char in value) {
        hash = hash xor char.code.toLong()
        hash *= 0x100000001b3L
    }
    return hash
}
