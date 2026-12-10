package takagi.ru.monica.keepass

/**
 * Process-name predicates shared by the runtime owner guard and the IPC caller
 * check. They intentionally contain no Android types so they can be tested on
 * the JVM with the exact strings Android reports.
 */
internal object ActiveVaultProcessIdentity {
    fun isMainProcess(processName: String?, packageName: String): Boolean =
        processName != null && processName == packageName

    fun isImeProcess(processName: String?, packageName: String): Boolean =
        processName != null && processName == "$packageName:ime"
}
