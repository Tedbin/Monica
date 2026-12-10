package takagi.ru.monica.ui.lock

/**
 * One-shot budget for automatic biometric prompts inside a single vault lock
 * session. A new lock resets the gate; transient platform cancellations may
 * re-arm it once, while user cancellations and real errors stay consumed.
 */
internal class VaultAutoPromptGate(
    private val maxAttempts: Int = 2,
) {
    private var epoch = 0L
    private var consumedKey: String? = null
    private var attempts = 0

    fun reset() {
        epoch += 1
        consumedKey = null
        attempts = 0
    }

    fun currentEpoch(): Long = epoch

    fun shouldPrompt(databaseId: Long?): Boolean {
        if (databaseId == null) return false
        if (attempts >= maxAttempts) return false
        return consumedKey != key(databaseId)
    }

    fun markPrompted(databaseId: Long, auto: Boolean) {
        if (auto) attempts += 1
        consumedKey = key(databaseId)
    }

    fun allowTransientRetry(databaseId: Long, auto: Boolean) {
        if (!auto || attempts >= maxAttempts) return
        if (consumedKey == key(databaseId)) consumedKey = null
    }

    private fun key(databaseId: Long): String = "${databaseId}_$epoch"
}
