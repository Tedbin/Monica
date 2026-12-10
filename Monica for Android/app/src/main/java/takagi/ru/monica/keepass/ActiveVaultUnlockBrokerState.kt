package takagi.ru.monica.keepass

import java.security.SecureRandom

internal data class ActiveVaultBrokerCaller(
    val uid: Int,
    val pid: Int,
    val processName: String,
)

internal data class ActiveVaultUnlockRequest(
    val requestId: String,
    val caller: ActiveVaultBrokerCaller,
    val databaseId: Long,
    val databaseName: String,
    val requestedAtMillis: Long,
    val expiresAtMillis: Long,
)

/**
 * Pending unlock requests owned by the main process.
 *
 * The state is deliberately Android-free so the one-request-per-caller,
 * timeout and replay rules can be tested on the JVM. Callback binders and
 * Activity launch side effects live in the platform adapter.
 */
internal class ActiveVaultUnlockBrokerState(
    private val clock: () -> Long = System::currentTimeMillis,
    private val idGenerator: () -> String = { secureRequestId() },
    private val requestTtlMillis: Long = DEFAULT_TTL_MILLIS,
    private val maxPending: Int = DEFAULT_MAX_PENDING,
) {
    sealed interface BeginResult {
        data class Accepted(val request: ActiveVaultUnlockRequest) : BeginResult
        data class Rejected(val failure: ActiveVaultFailure) : BeginResult
    }

    private val pending = LinkedHashMap<String, ActiveVaultUnlockRequest>()
    private val usedRequestIds = LinkedHashSet<String>()

    fun begin(
        caller: ActiveVaultBrokerCaller,
        databaseId: Long,
        databaseName: String,
        atMillis: Long = clock(),
    ): BeginResult = synchronized(this) {
        if (caller.uid <= 0 || caller.pid <= 0 || caller.processName.isBlank() ||
            databaseId <= 0L || databaseName.isBlank()
        ) {
            return@synchronized BeginResult.Rejected(ActiveVaultFailure.InvalidRequest)
        }
        pruneExpiredLocked(atMillis)
        if (pending.values.any {
                it.caller.uid == caller.uid && it.caller.pid == caller.pid
            }
        ) {
            return@synchronized BeginResult.Rejected(ActiveVaultFailure.TooManyRequests)
        }
        if (pending.size >= maxPending) {
            return@synchronized BeginResult.Rejected(ActiveVaultFailure.TooManyRequests)
        }

        val requestId = generateUniqueIdLocked()
            ?: return@synchronized BeginResult.Rejected(ActiveVaultFailure.InvalidRequest)
        val request = ActiveVaultUnlockRequest(
            requestId = requestId,
            caller = caller,
            databaseId = databaseId,
            databaseName = databaseName,
            requestedAtMillis = atMillis,
            expiresAtMillis = atMillis + requestTtlMillis.coerceIn(1L, MAX_TTL_MILLIS),
        )
        pending[requestId] = request
        BeginResult.Accepted(request)
    }

    /** Non-destructive lookup used by the unlock Activity while it renders. */
    fun peek(requestId: String, atMillis: Long = clock()): ActiveVaultUnlockRequest? =
        synchronized(this) {
            val request = pending[requestId] ?: return@synchronized null
            if (atMillis >= request.expiresAtMillis) {
                pending.remove(requestId)
                usedRequestIds += requestId
                return@synchronized null
            }
            request
        }

    /**
     * Removes the request and permanently burns its id. A second completion
     * attempt, or a replay after process restart, returns null.
     */
    fun take(requestId: String, atMillis: Long = clock()): ActiveVaultUnlockRequest? =
        synchronized(this) {
            val request = pending.remove(requestId) ?: return@synchronized null
            usedRequestIds += requestId
            trimUsedLocked()
            if (atMillis >= request.expiresAtMillis) null else request
        }

    fun cancelByCaller(uid: Int, pid: Int): ActiveVaultUnlockRequest? = synchronized(this) {
        val request = pending.values.firstOrNull {
            it.caller.uid == uid && it.caller.pid == pid
        } ?: return@synchronized null
        pending.remove(request.requestId)
        usedRequestIds += request.requestId
        trimUsedLocked()
        request
    }

    fun pruneExpired(atMillis: Long = clock()): List<ActiveVaultUnlockRequest> =
        synchronized(this) {
            val expired = ArrayList<ActiveVaultUnlockRequest>()
            val iterator = pending.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (atMillis >= entry.value.expiresAtMillis) {
                    iterator.remove()
                    usedRequestIds += entry.key
                    expired += entry.value
                }
            }
            trimUsedLocked()
            expired
        }

    fun pendingCount(): Int = synchronized(this) { pending.size }

    fun reset() = synchronized(this) {
        pending.clear()
        usedRequestIds.clear()
    }

    private fun pruneExpiredLocked(atMillis: Long) {
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (atMillis >= entry.value.expiresAtMillis) {
                iterator.remove()
                usedRequestIds += entry.key
            }
        }
        trimUsedLocked()
    }

    private fun generateUniqueIdLocked(): String? {
        repeat(ID_ATTEMPTS) {
            val candidate = idGenerator()
            if (candidate.isNotBlank() &&
                candidate !in pending &&
                candidate !in usedRequestIds
            ) {
                return candidate
            }
        }
        return null
    }

    private fun trimUsedLocked() {
        while (usedRequestIds.size > MAX_USED_IDS) {
            val eldest = usedRequestIds.firstOrNull() ?: break
            usedRequestIds.remove(eldest)
        }
    }

    private companion object {
        const val DEFAULT_TTL_MILLIS = 60_000L
        const val MAX_TTL_MILLIS = 5 * 60_000L
        const val DEFAULT_MAX_PENDING = 8
        const val MAX_USED_IDS = 512
        const val ID_ATTEMPTS = 4
        val secureRandom = SecureRandom()

        fun secureRequestId(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            return bytes.joinToString(separator = "") { byte ->
                "%02x".format(byte.toInt() and 0xff)
            }
        }
    }
}
