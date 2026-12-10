package takagi.ru.monica.keepass

import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Main-process adapter that owns pending unlock requests and their callbacks.
 *
 * Only the non-exported [ActiveVaultUnlockBrokerService] registers callers and
 * only [ActiveVaultUnlockActivity] completes a request after user presence.
 * Neither the IME nor the Activity can supply a UID, PID or grant handle from
 * outside: the caller identity comes from Binder and the grant is minted here.
 */
internal object ActiveVaultUnlockBroker {
    private const val TAG = "ActiveVaultUnlockBroker"
    private const val REQUEST_TTL_MILLIS = 60_000L
    private const val POST_GRANT_HOLD_MILLIS = REQUEST_TTL_MILLIS + 5_000L
    private const val GRANT_TTL_MILLIS = 60_000L

    private class Registration(
        val request: ActiveVaultUnlockRequest,
        val callback: IActiveVaultUnlockCallback,
        val binder: IBinder,
        val death: IBinder.DeathRecipient,
        var grantDelivered: Boolean = false,
    )

    private val state = ActiveVaultUnlockBrokerState()
    private val registrations = LinkedHashMap<String, Registration>()
    private val leaseWaiters = LinkedHashMap<String, MutableList<() -> Unit>>()
    private val callerLeaseWaiter = LinkedHashMap<Pair<Int, Int>, String>()
    private val handler = Handler(Looper.getMainLooper())
    private val resetFlag = AtomicBoolean(false)

    fun request(
        callback: IActiveVaultUnlockCallback,
        caller: ActiveVaultBrokerCaller,
        databaseId: Long,
    ): Bundle {
        if (!ActiveVaultRuntime.isVaultOwnerProcess || !ActiveVaultRuntime.lifecycleReady) {
            return reply(ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
        }
        val database = ActiveVaultRuntime.registeredDatabase(databaseId)
            ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
        val result = state.begin(
            caller = caller,
            databaseId = database.id,
            databaseName = database.name,
        )
        val request = when (result) {
            is ActiveVaultUnlockBrokerState.BeginResult.Rejected ->
                return reply(ActiveVaultIpcProtocol.codeFor(result.failure), result.failure)
            is ActiveVaultUnlockBrokerState.BeginResult.Accepted -> result.request
        }
        val binder = callback.asBinder()
        val death = IBinder.DeathRecipient {
            onCallerDied(request.requestId)
        }
        val linked = runCatching { binder.linkToDeath(death, 0) }.isSuccess
        if (!linked) {
            state.take(request.requestId)
            return reply(ActiveVaultIpcProtocol.CODE_CALLER_REJECTED)
        }
        synchronized(this) {
            registrations[request.requestId] = Registration(
                request = request,
                callback = callback,
                binder = binder,
                death = death,
            )
        }
        scheduleExpiry(request.requestId)
        Log.d(
            TAG,
            "request accepted uid=${caller.uid} pid=${caller.pid} database=${database.id}",
        )
        return reply(ActiveVaultIpcProtocol.CODE_OK).apply {
            putString(ActiveVaultIpcProtocol.KEY_REQUEST_ID, request.requestId)
            putLong(ActiveVaultIpcProtocol.KEY_DATABASE_ID, request.databaseId)
            putString(ActiveVaultIpcProtocol.KEY_DATABASE_NAME, request.databaseName)
        }
    }

    fun cancel(caller: ActiveVaultBrokerCaller): Bundle {
        val request = state.cancelByCaller(caller.uid, caller.pid)
            ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
        val registration = removeRegistration(request.requestId)
        if (registration != null && !registration.grantDelivered) {
            deliver(
                registration,
                ActiveVaultIpcProtocol.CODE_UNLOCK_CANCELLED,
                ActiveVaultFailure.UnlockCancelled,
            )
        }
        if (registration?.grantDelivered == true) {
            ActiveVaultRuntime.revokeGrantsFor(caller.uid, caller.pid)
        }
        releaseLeaseWaiters(request.requestId, caller)
        return reply(ActiveVaultIpcProtocol.CODE_OK)
    }

    /** Lookup for the unlock Activity; does not consume the request. */
    fun peek(requestId: String): ActiveVaultUnlockRequest? {
        val request = state.peek(requestId)
        if (request == null) {
            val registration = registrationFor(requestId)
            if (registration != null && !registration.grantDelivered) {
                removeRegistration(requestId)
                deliver(
                    registration,
                    ActiveVaultIpcProtocol.CODE_UNLOCK_TIMEOUT,
                    ActiveVaultFailure.UnlockTimeout,
                )
            }
        }
        return request
    }

    /**
     * Completes the user-presence step. The grant is delivered only through the
     * one-way callback registered by the broker, never as an Activity result.
     */
    fun completeGranted(requestId: String): Boolean {
        val request = state.take(requestId) ?: return false
        val registration = registrationFor(requestId)
        if (registration == null) return false
        val grant = ActiveVaultRuntime.issueGrant(
            callerPid = request.caller.pid,
            purpose = ActiveVaultPurpose.IME,
            ttlMillis = GRANT_TTL_MILLIS,
        )
        if (grant == null) {
            removeRegistration(requestId)
            deliver(
                registration,
                ActiveVaultIpcProtocol.CODE_LOCKED,
                ActiveVaultFailure.Locked,
            )
            return false
        }
        registration.grantDelivered = true
        val delivered = deliver(
            registration,
            ActiveVaultIpcProtocol.CODE_OK,
            grantHandle = grant,
        )
        if (!delivered) {
            removeRegistration(requestId)
            ActiveVaultRuntime.revokeGrantsFor(request.caller.uid, request.caller.pid)
            return false
        }
        synchronized(this) {
            callerLeaseWaiter[request.caller.uid to request.caller.pid] = requestId
        }
        schedulePostGrantCleanup(requestId, request.caller)
        return true
    }

    fun completeDenied(requestId: String, failure: ActiveVaultFailure): Boolean {
        state.take(requestId)
        val registration = registrationFor(requestId) ?: return false
        if (registration.grantDelivered) return false
        removeRegistration(requestId)
        deliver(registration, ActiveVaultIpcProtocol.codeFor(failure), failure)
        return true
    }

    /** Called by the reader service after a lease was minted from this grant. */
    fun onLeaseGranted(uid: Int, pid: Int) {
        val requestId = synchronized(this) {
            callerLeaseWaiter.remove(uid to pid)
        } ?: return
        val waiters = synchronized(this) {
            leaseWaiters.remove(requestId).orEmpty()
        }
        removeRegistration(requestId)
        waiters.forEach { waiter ->
            runCatching { waiter() }
        }
    }

    /** The Activity keeps itself alive until the IME has actually obtained a lease. */
    fun awaitLease(requestId: String, onLease: () -> Unit) {
        val registered = synchronized(this) {
            if (registrations[requestId] == null) {
                false
            } else {
                leaseWaiters.getOrPut(requestId) { mutableListOf() } += onLease
                true
            }
        }
        if (!registered) onLease()
    }

    private fun releaseLeaseWaiters(
        requestId: String,
        caller: ActiveVaultBrokerCaller,
    ) {
        val waiters = synchronized(this) {
            callerLeaseWaiter.remove(caller.uid to caller.pid)
            leaseWaiters.remove(requestId).orEmpty()
        }
        waiters.forEach { waiter ->
            runCatching { waiter() }
        }
    }

    fun cancelAll() {
        val pending = state.pruneExpired(atMillis = Long.MAX_VALUE)
        val ids = synchronized(this) { registrations.keys.toList() }
        ids.forEach { requestId ->
            val request = state.take(requestId)
            val registration = removeRegistration(requestId)
            if (registration != null && !registration.grantDelivered) {
                deliver(
                    registration,
                    ActiveVaultIpcProtocol.CODE_UNLOCK_CANCELLED,
                    ActiveVaultFailure.UnlockCancelled,
                )
            }
            if (request != null) {
                ActiveVaultRuntime.revokeGrantsFor(request.caller.uid, request.caller.pid)
            }
        }
        synchronized(this) {
            pending.forEach { request ->
                ActiveVaultRuntime.revokeGrantsFor(request.caller.uid, request.caller.pid)
            }
            registrations.clear()
            leaseWaiters.clear()
            callerLeaseWaiter.clear()
        }
        state.reset()
    }

    fun resetForTesting() {
        resetFlag.set(true)
        cancelAll()
        resetFlag.set(false)
    }

    private fun scheduleExpiry(requestId: String) {
        handler.postDelayed({
            if (resetFlag.get()) return@postDelayed
            val expired = state.pruneExpired().any { it.requestId == requestId }
            if (expired) {
                val registration = removeRegistration(requestId)
                if (registration != null && !registration.grantDelivered) {
                    deliver(
                        registration,
                        ActiveVaultIpcProtocol.CODE_UNLOCK_TIMEOUT,
                        ActiveVaultFailure.UnlockTimeout,
                    )
                }
            }
        }, REQUEST_TTL_MILLIS + 250L)
    }

    private fun schedulePostGrantCleanup(
        requestId: String,
        caller: ActiveVaultBrokerCaller,
    ) {
        handler.postDelayed({
            val registration = removeRegistration(requestId)
            if (registration != null) {
                ActiveVaultRuntime.revokeGrantsFor(caller.uid, caller.pid)
            }
            synchronized(this) {
                leaseWaiters.remove(requestId)?.forEach { waiter ->
                    runCatching { waiter() }
                }
                callerLeaseWaiter.remove(caller.uid to caller.pid)
            }
        }, POST_GRANT_HOLD_MILLIS)
    }

    private fun onCallerDied(requestId: String) {
        val request = state.take(requestId)
        if (request != null) {
            ActiveVaultRuntime.revokeGrantsFor(request.caller.uid, request.caller.pid)
        }
        synchronized(this) {
            leaseWaiters.remove(requestId)?.forEach { waiter ->
                runCatching { waiter() }
            }
            request?.let { callerLeaseWaiter.remove(it.caller.uid to it.caller.pid) }
        }
        removeRegistration(requestId, unlinkDeath = false)
        Log.d(TAG, "caller died; pending request closed")
    }

    private fun registrationFor(requestId: String): Registration? =
        synchronized(this) { registrations[requestId] }

    private fun removeRegistration(
        requestId: String,
        unlinkDeath: Boolean = true,
    ): Registration? {
        val registration = synchronized(this) { registrations.remove(requestId) }
            ?: return null
        if (unlinkDeath) {
            runCatching { registration.binder.unlinkToDeath(registration.death, 0) }
        }
        return registration
    }

    private fun deliver(
        registration: Registration,
        code: Int,
        failure: ActiveVaultFailure? = null,
        grantHandle: String? = null,
    ): Boolean {
        val result = reply(code, failure).apply {
            if (grantHandle != null) {
                putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, grantHandle)
                putLong(ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS, GRANT_TTL_MILLIS)
            }
        }
        return runCatching {
            registration.callback.onResult(result)
            true
        }.getOrElse { error ->
            if (error is RemoteException || error is RuntimeException) {
                Log.d(TAG, "callback delivery failed: ${error.javaClass.simpleName}")
            }
            false
        }
    }

    private fun reply(code: Int, failure: ActiveVaultFailure? = null): Bundle =
        Bundle().apply {
            putInt(ActiveVaultIpcProtocol.KEY_CODE, code)
            if (failure != null) {
                putString(ActiveVaultIpcProtocol.KEY_FAILURE, failure.name)
            }
        }
}
