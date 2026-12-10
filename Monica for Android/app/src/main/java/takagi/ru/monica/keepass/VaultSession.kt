package takagi.ru.monica.keepass

/**
 * Lifecycle of the single active vault session.
 *
 * Callers that only inspect or open a session depend on this narrow contract;
 * leases, content readers and the write hand-off are separate capabilities so a
 * test fake does not have to implement methods the caller never uses.
 */
internal interface VaultSessionCore {
    val isVaultOwnerProcess: Boolean
    val lifecycleReady: Boolean

    fun hasActiveSession(): Boolean
    fun currentSessionSnapshot(): ActiveVaultSession?
    fun activeSessionReadOnly(): Boolean
    fun activeSessionDatabaseId(): Long?
    fun registeredDatabase(databaseId: Long): ActiveVaultRegisteredDatabase?

    fun open(request: ActiveVaultOpenRequest): ActiveVaultOpenResult
    fun openRegisteredDatabase(
        databaseId: Long,
        credential: ActiveVaultCredential,
    ): ActiveVaultOpenResult
    fun verifyRegisteredCredential(
        databaseId: Long,
        credential: ActiveVaultCredential,
    ): ActiveVaultVerificationResult

    fun lock()
}

/** A session that can mint and retire the leases guarded by the authority. */
internal interface VaultLeaseAccess : VaultSessionCore {
    fun requestHomeLease(ttlMillis: Long = 10 * 60 * 1000L): ActiveVaultLeaseResult
    fun requestAttachmentLease(
        requestId: String,
        ttlMillis: Long = 5 * 60 * 1000L,
    ): ActiveVaultLeaseResult
    fun requestBackupExportLease(ttlMillis: Long = 10 * 60 * 1000L): ActiveVaultLeaseResult
    fun requestScopedLease(
        requestId: String,
        purpose: ActiveVaultPurpose,
        caller: ActiveVaultCaller,
        ttlMillis: Long = 60_000L,
        panel: ActiveVaultPanel? = null,
    ): ActiveVaultLeaseResult

    fun newRequestId(): String
    fun leaseStatus(lease: ActiveVaultLease): ActiveVaultReadResult<Long>
    fun completeLease(lease: ActiveVaultLease): ActiveVaultRequestEndResult
    fun cancelLease(lease: ActiveVaultLease): ActiveVaultRequestEndResult
}

/**
 * Components that decode or replace the active KDBX.
 *
 * Content readers and the KDBX hand-off are composition accessors; they carry
 * no credential material and the returned components still revalidate every
 * lease against the authority.
 */
internal interface VaultKdbxAccess : VaultSessionCore {
    fun contentReader(): ActiveVaultContentReader?
    fun attachmentReader(): ActiveVaultAttachmentReader?
    fun kdbxAccess(): ActiveVaultKdbxAccess?
}

/** A session that can both mint leases and hand out KDBX components. */
internal interface VaultContentAccess : VaultLeaseAccess, VaultKdbxAccess

/**
 * The complete main-process contract.
 *
 * Callers learn one lifecycle: open with the complete KDBX composite
 * credential, act only under a lease, and rebase or lock through this seam.
 * Content reads and business writes live behind their own modules; this
 * interface carries no content verbs, no credential material and no IPC
 * transport.
 */
internal interface VaultSession : VaultContentAccess {
    fun rebaseAfterCommittedWrite(
        lease: ActiveVaultLease,
        committedRevision: String,
        entries: List<ActiveVaultEntry>,
    ): ActiveVaultWriteIdentityFailure?

    fun rebaseAfterCommittedAttachmentWrite(
        lease: ActiveVaultLease,
        snapshot: ActiveVaultAttachmentSnapshot,
    ): ActiveVaultAttachmentWriteFailure?
}
