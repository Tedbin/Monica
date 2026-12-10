package takagi.ru.monica.keepass

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.passkey.ActiveVaultPasskeyDraft

/**
 * Drives [VaultContentWrite] through a fake session and a fake commit port, so
 * lease acquisition, outcome mapping and read reconciliation are verified
 * without Room, KDBX or the global runtime.
 */
class VaultContentWriteSeamTest {

    @Test
    fun `home create acquires a lease and reports one committed outcome`() = runBlocking {
        val lease = testLease()
        val port = FakeWritePort(savedCreated())
        val session = GrantedVaultSession(lease)
        var reconciled = false

        val outcome = service(session, port, onCommitted = { reconciled = true })
            .create(VaultWriteIntent.Create.Entry(draft()))

        assertEquals(
            VaultWriteOutcome.Committed(
                change = VaultWriteChange.CREATED,
                kind = ActiveVaultWritableKind.PASSWORD,
                contentId = ActiveVaultContentId(databaseId = 1L, nativeUuid = "uuid-1"),
                sourceRevision = "rev-2",
            ),
            outcome,
        )
        assertSame(lease, port.lastLease)
        assertEquals(1, port.createCalls)
        assertTrue(reconciled)
    }

    @Test
    fun `rejected write keeps the failure vocabulary and reconciles the read surface`() = runBlocking {
        val port = FakeWritePort(
            VaultWriteOutcome.Rejected(
                failure = ActiveVaultWriteIdentityFailure.VerificationFailed,
                retryable = false,
            )
        )
        var reconciled = false

        val outcome = service(
            GrantedVaultSession(testLease()),
            port,
            onRejected = { reconciled = true },
        ).update(VaultWriteIntent.Update.Entry(uiKey = "kdx:pw:1", draft = draft()))

        assertTrue(outcome is VaultWriteOutcome.Rejected)
        assertEquals(
            ActiveVaultWriteIdentityFailure.VerificationFailed,
            (outcome as VaultWriteOutcome.Rejected).failure,
        )
        assertTrue(reconciled)
    }

    @Test
    fun `scoped access reuses the caller lease instead of requesting a home lease`() = runBlocking {
        val lease = testLease()
        val port = FakeWritePort(
            VaultWriteOutcome.Committed(
                change = VaultWriteChange.DELETED,
                kind = ActiveVaultWritableKind.PASSWORD,
                contentId = null,
                sourceRevision = "rev-2",
            )
        )

        val outcome = service(ScopedOnlyVaultSession(lease), port).delete(
            VaultWriteIntent.Delete.Entry(
                uiKey = "kdx:pw:1",
                kind = ActiveVaultWritableKind.PASSWORD,
                access = VaultWriteAccess.Scoped(lease),
            )
        )

        assertEquals(VaultWriteChange.DELETED, (outcome as VaultWriteOutcome.Committed).change)
        assertSame(lease, port.lastLease)
        assertEquals(1, port.deleteCalls)
    }

    @Test
    fun `locked session rejects before the port is touched`() = runBlocking {
        val port = FakeWritePort(savedCreated())

        val outcome = service(LockedVaultSession, port)
            .create(VaultWriteIntent.Create.Entry(draft()))

        assertEquals(
            ActiveVaultWriteIdentityFailure.Locked,
            (outcome as VaultWriteOutcome.Rejected).failure,
        )
        assertEquals(0, port.createCalls)
    }

    @Test
    fun `missing write port denies the write`() = runBlocking {
        val outcome = service(GrantedVaultSession(testLease()), port = null)
            .create(VaultWriteIntent.Create.Entry(draft()))

        assertEquals(
            ActiveVaultWriteIdentityFailure.Denied,
            (outcome as VaultWriteOutcome.Rejected).failure,
        )
    }

    @Test
    fun `attachment create routes to the attachment port and completes its lease`() = runBlocking {
        val lease = testLease()
        val session = GrantedVaultSession(lease)
        val attachmentPort = FakeAttachmentPort(
            VaultWriteOutcome.Committed(
                change = VaultWriteChange.CREATED,
                kind = null,
                contentId = null,
                sourceRevision = "rev-2",
                attachment = ActiveVaultAttachmentMetadata(
                    attachmentId = "v1:hash:file.txt",
                    fileName = "file.txt",
                    mimeType = "text/plain",
                    sizeBytes = 3,
                    protected = true,
                ),
            )
        )

        val outcome = service(session, attachmentPort = attachmentPort).create(
            VaultWriteIntent.Create.Attachment(
                entryUuid = "uuid-1",
                fileName = "file.txt",
                bytes = byteArrayOf(1, 2, 3),
            )
        )

        assertEquals(
            "file.txt",
            (outcome as VaultWriteOutcome.Committed).attachment?.fileName,
        )
        assertEquals(1, attachmentPort.uploadCalls)
        assertEquals(listOf(lease), session.completed)
    }

    @Test
    fun `passkey create routes to the passkey port`() = runBlocking {
        val passkeyPort = FakePasskeyPort(savedCreated())

        val outcome = service(
            GrantedVaultSession(testLease()),
            passkeyPort = passkeyPort,
        ).create(
            VaultWriteIntent.Create.Passkey(
                ActiveVaultPasskeyDraft(
                    credentialId = "credential-1",
                    rpId = "example.invalid",
                    rpName = "Example",
                    userId = "user-1",
                    userName = "user@example.invalid",
                    userDisplayName = "User",
                    publicKeyAlgorithm = -7,
                    publicKey = "public-key",
                    privateKeyPkcs8Base64 = "private-key",
                )
            )
        )

        assertEquals(
            VaultWriteChange.CREATED,
            (outcome as VaultWriteOutcome.Committed).change,
        )
        assertEquals(1, passkeyPort.createCalls)
    }

    private fun service(
        session: VaultSession,
        port: VaultEntryWritePort? = null,
        attachmentPort: VaultAttachmentWritePort? = null,
        passkeyPort: VaultPasskeyWritePort? = null,
        onCommitted: () -> Unit = {},
        onRejected: () -> Unit = {},
    ): VaultContentWrite = VaultContentWriteService(
        vault = session,
        entryPort = { port },
        attachmentPort = { attachmentPort },
        passkeyPort = { passkeyPort },
        steamPort = { null },
        onCommittedWrite = onCommitted,
        onRejectedWrite = onRejected,
    )

    private fun draft(): ActiveVaultPasswordDraft =
        ActiveVaultPasswordDraft(title = "seam entry")

    private fun savedCreated(): VaultWriteOutcome =
        VaultWriteOutcome.Committed(
            change = VaultWriteChange.CREATED,
            kind = ActiveVaultWritableKind.PASSWORD,
            contentId = ActiveVaultContentId(databaseId = 1L, nativeUuid = "uuid-1"),
            sourceRevision = "rev-2",
        )

    private fun testLease(): ActiveVaultLease = ActiveVaultLease(
        leaseId = "lease-1",
        kind = ActiveVaultLeaseKind.MAIN,
        requestId = "request-1",
        sessionId = "session-1",
        databaseId = 1L,
        sourceId = "source-1",
        sourceRevision = "rev-1",
        purpose = ActiveVaultPurpose.HOME,
        caller = ActiveVaultCaller("seam-test", "seam-test"),
        lockGeneration = 1L,
        expiresAtMillis = Long.MAX_VALUE,
    )

    private class GrantedVaultSession(
        private val lease: ActiveVaultLease,
    ) : VaultSession by LockedVaultSession {
        val completed = mutableListOf<ActiveVaultLease>()
        val cancelled = mutableListOf<ActiveVaultLease>()

        override fun hasActiveSession(): Boolean = true

        override fun requestHomeLease(ttlMillis: Long): ActiveVaultLeaseResult =
            ActiveVaultLeaseResult.Granted(lease)

        override fun completeLease(lease: ActiveVaultLease): ActiveVaultRequestEndResult {
            completed += lease
            return ActiveVaultRequestEndResult.Ended
        }

        override fun cancelLease(lease: ActiveVaultLease): ActiveVaultRequestEndResult {
            cancelled += lease
            return ActiveVaultRequestEndResult.Ended
        }

        override fun rebaseAfterCommittedWrite(
            lease: ActiveVaultLease,
            committedRevision: String,
            entries: List<ActiveVaultEntry>,
        ): ActiveVaultWriteIdentityFailure? = null

        override fun rebaseAfterCommittedAttachmentWrite(
            lease: ActiveVaultLease,
            snapshot: ActiveVaultAttachmentSnapshot,
        ): ActiveVaultAttachmentWriteFailure? = null
    }

    private class ScopedOnlyVaultSession(
        private val lease: ActiveVaultLease,
    ) : VaultSession by LockedVaultSession {
        override fun hasActiveSession(): Boolean = true

        override fun requestHomeLease(ttlMillis: Long): ActiveVaultLeaseResult =
            error("scoped writes must not request a home lease")

        override fun rebaseAfterCommittedWrite(
            lease: ActiveVaultLease,
            committedRevision: String,
            entries: List<ActiveVaultEntry>,
        ): ActiveVaultWriteIdentityFailure? = null
    }

    private class FakeWritePort(
        var result: VaultWriteOutcome,
    ) : VaultEntryWritePort {
        var createCalls = 0
        var updateCalls = 0
        var deleteCalls = 0
        var lastLease: ActiveVaultLease? = null

        override suspend fun create(
            lease: ActiveVaultLease,
            draft: ActiveVaultPasswordDraft,
            onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
        ): VaultWriteOutcome {
            createCalls += 1
            lastLease = lease
            record(result, onCommitted)
            return result
        }

        override suspend fun update(
            lease: ActiveVaultLease,
            uiKey: String,
            draft: ActiveVaultPasswordDraft,
            onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
        ): VaultWriteOutcome {
            updateCalls += 1
            lastLease = lease
            record(result, onCommitted)
            return result
        }

        override suspend fun delete(
            lease: ActiveVaultLease,
            uiKey: String,
            onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
            kind: ActiveVaultWritableKind,
        ): VaultWriteOutcome {
            deleteCalls += 1
            lastLease = lease
            record(result, onCommitted)
            return result
        }

        private suspend fun record(
            result: VaultWriteOutcome,
            onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
        ) {
            if (result is VaultWriteOutcome.Committed) {
                onCommitted(result.sourceRevision, emptyList())
            }
        }
    }

    private class FakeAttachmentPort(
        var result: VaultWriteOutcome,
    ) : VaultAttachmentWritePort {
        var uploadCalls = 0

        override suspend fun upload(
            lease: ActiveVaultLease,
            entryUuid: String,
            fileName: String,
            bytes: ByteArray,
            memoryProtection: Boolean,
            onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
        ): VaultWriteOutcome {
            uploadCalls += 1
            return result
        }

        override suspend fun replace(
            lease: ActiveVaultLease,
            entryUuid: String,
            attachmentId: String,
            fileName: String,
            bytes: ByteArray,
            memoryProtection: Boolean,
            onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
        ): VaultWriteOutcome = result

        override suspend fun delete(
            lease: ActiveVaultLease,
            entryUuid: String,
            attachmentId: String,
            onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
        ): VaultWriteOutcome = result
    }

    private class FakePasskeyPort(
        var result: VaultWriteOutcome,
    ) : VaultPasskeyWritePort {
        var createCalls = 0

        override suspend fun create(
            lease: ActiveVaultLease,
            draft: ActiveVaultPasskeyDraft,
            onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
        ): VaultWriteOutcome {
            createCalls += 1
            return result
        }
    }
}
