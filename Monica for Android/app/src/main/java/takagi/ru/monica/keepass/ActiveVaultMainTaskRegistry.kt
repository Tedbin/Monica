package takagi.ru.monica.keepass

/**
 * Identity of one MainActivity instance that most recently became visible.
 *
 * Tokens are compared by reference, so a delayed `onDestroy` belonging to a
 * superseded task cannot match the registration of a newer instance.
 */
internal class ActiveVaultMainTaskToken internal constructor(val sequence: Long)

/**
 * Tracks which MainActivity instance is the current authority for main-task
 * removal. Activity recreation, task-id reuse and side-by-side tasks therefore
 * cannot make a stale destroy revoke the live vault session.
 */
internal class ActiveVaultMainTaskRegistry {
    private var nextSequence: Long = 0L
    private var current: ActiveVaultMainTaskToken? = null

    @Synchronized
    fun register(): ActiveVaultMainTaskToken {
        if (nextSequence == Long.MAX_VALUE) {
            // Reference equality is the authority check, so wrapping the counter
            // would not make two live tokens equal; restart it anyway.
            nextSequence = 0L
        }
        val token = ActiveVaultMainTaskToken(++nextSequence)
        current = token
        return token
    }

    /** Consumes [token] only when it is still the latest registration. */
    @Synchronized
    fun consumeIfCurrent(token: ActiveVaultMainTaskToken?): Boolean {
        if (token == null || current !== token) return false
        current = null
        return true
    }

    @Synchronized
    fun clear() {
        current = null
    }
}
