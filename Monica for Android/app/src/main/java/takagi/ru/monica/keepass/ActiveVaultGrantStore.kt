package takagi.ru.monica.keepass

import java.security.SecureRandom

/**
 * One-time user-presence capability issued in the vault owner process.
 *
 * A grant is bound to the exact caller UID, PID and purpose, expires after a
 * short window and is consumed even when the subsequent lease request fails.
 * It is never persisted and never issued over IPC: the future user-presence UI
 * runs in the owner process and calls [issue] directly.
 */
internal class ActiveVaultGrantStore(
    private val clock: () -> Long,
    private val idGenerator: () -> String = { secureRandomId() },
    private val maxGrants: Int = DEFAULT_MAX_GRANTS,
) {
    private data class Grant(
        val uid: Int,
        val pid: Int,
        val purpose: ActiveVaultPurpose,
        val expiresAtMillis: Long,
    )

    private val grants = LinkedHashMap<String, Grant>()

    fun issue(
        uid: Int,
        pid: Int,
        purpose: ActiveVaultPurpose,
        ttlMillis: Long = DEFAULT_TTL_MILLIS,
    ): String? {
        if (pid <= 0 || purpose == ActiveVaultPurpose.HOME) return null
        val ttl = ttlMillis.coerceIn(1L, MAX_TTL_MILLIS)
        synchronized(this) {
            pruneLocked()
            while (grants.size >= maxGrants) {
                val eldest = grants.keys.firstOrNull() ?: break
                grants.remove(eldest)
            }
            val handle = idGenerator()
            if (handle.isBlank()) return null
            grants[handle] = Grant(
                uid = uid,
                pid = pid,
                purpose = purpose,
                expiresAtMillis = clock() + ttl,
            )
            return handle
        }
    }

    fun consume(
        handle: String,
        uid: Int,
        pid: Int,
        purpose: ActiveVaultPurpose,
    ): Boolean = synchronized(this) {
        pruneLocked()
        val grant = grants[handle] ?: return@synchronized false
        if (grant.uid != uid || grant.pid != pid || grant.purpose != purpose) {
            return@synchronized false
        }
        grants.remove(handle)
        clock() < grant.expiresAtMillis
    }

    fun revokeFor(uid: Int, pid: Int) {
        synchronized(this) {
            grants.entries.removeAll { (_, grant) ->
                grant.uid == uid && grant.pid == pid
            }
        }
    }

    fun clear() {
        synchronized(this) {
            grants.clear()
        }
    }

    fun size(): Int = synchronized(this) { grants.size }

    private fun pruneLocked() {
        val now = clock()
        val iterator = grants.entries.iterator()
        while (iterator.hasNext()) {
            if (now >= iterator.next().value.expiresAtMillis) {
                iterator.remove()
            }
        }
    }

    private companion object {
        const val DEFAULT_MAX_GRANTS = 32
        const val DEFAULT_TTL_MILLIS = 60_000L
        const val MAX_TTL_MILLIS = 5 * 60_000L

        private val secureRandom = SecureRandom()

        fun secureRandomId(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            return bytes.joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
        }
    }
}
