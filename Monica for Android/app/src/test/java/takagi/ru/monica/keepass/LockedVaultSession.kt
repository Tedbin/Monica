package takagi.ru.monica.keepass

/**
 * Locked [VaultSession] fake for seam tests. It never touches Android, Room,
 * KDBX or [ActiveVaultRuntime], so any module that still reads the global
 * runtime instead of its injected session fails the test it is driving.
 */
internal object LockedVaultSession : VaultSession {
    override val isVaultOwnerProcess: Boolean = true
    override val lifecycleReady: Boolean = true

    override fun hasActiveSession(): Boolean = false
    override fun currentSessionSnapshot(): ActiveVaultSession? = null
    override fun activeSessionReadOnly(): Boolean = false
    override fun activeSessionDatabaseId(): Long? = null
    override fun registeredDatabase(databaseId: Long): ActiveVaultRegisteredDatabase? = null

    override fun open(request: ActiveVaultOpenRequest): ActiveVaultOpenResult =
        error("not used by the seam test")

    override fun openRegisteredDatabase(
        databaseId: Long,
        credential: ActiveVaultCredential,
    ): ActiveVaultOpenResult = ActiveVaultOpenResult.Failed(ActiveVaultFailure.Locked)

    override fun verifyRegisteredCredential(
        databaseId: Long,
        credential: ActiveVaultCredential,
    ): ActiveVaultVerificationResult = error("not used by the seam test")

    override fun requestHomeLease(ttlMillis: Long): ActiveVaultLeaseResult =
        ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)

    override fun requestAttachmentLease(
        requestId: String,
        ttlMillis: Long,
    ): ActiveVaultLeaseResult = ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)

    override fun requestBackupExportLease(ttlMillis: Long): ActiveVaultLeaseResult =
        ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)

    override fun requestScopedLease(
        requestId: String,
        purpose: ActiveVaultPurpose,
        caller: ActiveVaultCaller,
        ttlMillis: Long,
        panel: ActiveVaultPanel?,
    ): ActiveVaultLeaseResult = ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)

    override fun newRequestId(): String = "seam-test-request"

    override fun leaseStatus(lease: ActiveVaultLease): ActiveVaultReadResult<Long> =
        ActiveVaultReadResult.Failure(ActiveVaultFailure.Locked)

    override fun completeLease(lease: ActiveVaultLease): ActiveVaultRequestEndResult =
        ActiveVaultRequestEndResult.Failed(ActiveVaultFailure.Locked)

    override fun cancelLease(lease: ActiveVaultLease): ActiveVaultRequestEndResult =
        ActiveVaultRequestEndResult.Failed(ActiveVaultFailure.Locked)

    override fun lock() = Unit

    override fun rebaseAfterCommittedWrite(
        lease: ActiveVaultLease,
        committedRevision: String,
        entries: List<ActiveVaultEntry>,
    ): ActiveVaultWriteIdentityFailure? = error("not used by the seam test")

    override fun rebaseAfterCommittedAttachmentWrite(
        lease: ActiveVaultLease,
        snapshot: ActiveVaultAttachmentSnapshot,
    ): ActiveVaultAttachmentWriteFailure? = error("not used by the seam test")

    override fun contentReader(): ActiveVaultContentReader? = null
    override fun attachmentReader(): ActiveVaultAttachmentReader? = null
    override fun kdbxAccess(): ActiveVaultKdbxAccess? = null
}
