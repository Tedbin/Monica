package takagi.ru.monica.keepass

/**
 * Caller gate shared by the unlock broker and the reader service.
 *
 * Only the real `:ime` helper process of this app may talk to either service.
 * The Binder kernel supplies UID and PID; the process name is resolved by the
 * service and checked here. No caller-supplied identity is ever trusted.
 */
internal object ActiveVaultIpcCallerPolicy {
    fun isAccepted(
        callerUid: Int,
        ownerUid: Int,
        callerPid: Int,
        ownerPid: Int,
        callerProcessName: String?,
        packageName: String,
    ): Boolean =
        callerUid == ownerUid &&
            callerPid > 0 &&
            callerPid != ownerPid &&
            ActiveVaultProcessIdentity.isImeProcess(callerProcessName, packageName)
}
