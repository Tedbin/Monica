package takagi.ru.monica.keepass

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The production bridges must cross the [VaultSession] seam, so a locked fake
 * that never touches Android, Room or KDBX is enough to drive their rejection
 * paths.
 */
class VaultSessionSeamTest {

    private fun lockedRead(): ActiveVaultHomeReadCoordinator = ActiveVaultHomeReadCoordinator(
        hasLiveSession = LockedVaultSession::hasActiveSession,
        requestLease = { LockedVaultSession.requestHomeLease() },
        createReader = { LockedVaultSession.contentReader() },
        openRegisteredDatabase = { databaseId, credential ->
            LockedVaultSession.openRegisteredDatabase(databaseId, credential)
        },
    )

    @Test
    fun `locked session rejects an attachment lease through the seam`() {
        val result = ActiveVaultAttachmentBridge.requestLease(vault = LockedVaultSession)

        assertEquals(
            ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked),
            result,
        )
    }

    @Test
    fun `locked session rejects a password delete through the seam`() = runBlocking {
        val result = VaultContentWriteService(LockedVaultSession)
            .delete(VaultWriteIntent.Delete.Entry(uiKey = "seam-test"))

        assertTrue(result is VaultWriteOutcome.Rejected)
        assertEquals(
            ActiveVaultWriteIdentityFailure.Locked,
            (result as VaultWriteOutcome.Rejected).failure,
        )
    }

    @Test
    fun `locked session serves no content through the read module`() {
        val read = lockedRead()

        assertTrue(read.passwordRows() is ActiveVaultReadResult.Failure)
        assertTrue(read.allRows() is ActiveVaultReadResult.Failure)
        assertTrue(read.otpCode("missing") is ActiveVaultOtpCode.Unavailable)
    }

    @Test
    fun `locked session rejects opening content for home`() {
        val read = lockedRead()

        val result = read.openForHome(1L, ActiveVaultCredential.Password("seam"))

        assertEquals(ActiveVaultOpenResult.Failed(ActiveVaultFailure.Locked), result)
    }
}
