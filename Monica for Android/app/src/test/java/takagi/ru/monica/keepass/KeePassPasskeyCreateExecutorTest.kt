package takagi.ru.monica.keepass

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.repository.KeePassCompatibilityBridge
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class KeePassPasskeyCreateExecutorTest {

    private fun createBridge(
        handler: suspend (PasskeyCreateAndBindRequest) -> KdbxWriteCommit<Unit>
    ): KeePassCompatibilityBridge {
        return object : KeePassCompatibilityBridge(null) {
            override suspend fun createAndBindPasskeyInSameDatabase(
                request: PasskeyCreateAndBindRequest
            ): KdbxWriteCommit<Unit> = handler(request)
        }
    }

    private fun samplePasskey(databaseId: Long? = 1L): PasskeyEntry {
        return PasskeyEntry(
            credentialId = "cred-123",
            rpId = "example.com",
            rpName = "Example",
            userId = "user-id",
            userName = "alice",
            userDisplayName = "Alice",
            publicKeyAlgorithm = PasskeyEntry.ALGORITHM_ES256,
            publicKey = "pub-key",
            privateKeyAlias = "priv-alias",
            keepassDatabaseId = databaseId,
            passkeyMode = PasskeyEntry.MODE_KEEPASS_COMPAT
        )
    }

    private fun sampleRequest(
        passkey: PasskeyEntry = samplePasskey(),
        passwordRecordId: Long = 42L,
        expectedPasswordUuid: String = "11111111-2222-3333-4444-555555555555"
    ): PasskeyCreateAndBindRequest {
        return PasskeyCreateAndBindRequest(
            actionId = "action-test-1",
            passkey = passkey,
            passwordRecordId = passwordRecordId,
            expectedPasswordUuid = expectedPasswordUuid
        )
    }

    @Test
    fun createAndBindInSameDatabase_successReady() = runBlocking {
        var insertedPasskey: PasskeyEntry? = null
        var rollbackCalled = false
        val rev = KeePassSourceRevision("sha-rev-1", 1024L)

        val fakeBridge = createBridge {
            KdbxWriteCommit(
                transactionId = "tx-1",
                outcome = KdbxWriteOutcome.Committed(
                    revision = rev,
                    projectionPending = false
                ),
                expectedBaseRevision = rev,
                finalMutationResult = Unit
            )
        }

        val executor = KeePassPasskeyCreateExecutor(fakeBridge)
        val request = sampleRequest()

        val outcome = executor.createAndBindInSameDatabase(
            request = request,
            insertPasskey = { insertedPasskey = it },
            rollbackPasskey = { rollbackCalled = true }
        )

        assertTrue(outcome is PasskeyCreationOutcome.Ready)
        val ready = outcome as PasskeyCreationOutcome.Ready
        assertEquals("tx-1", ready.transactionId)
        assertEquals(rev, ready.revision)
        assertFalse(rollbackCalled)
        assertNotNull(insertedPasskey)
        assertEquals(request.passwordRecordId, insertedPasskey?.boundPasswordId)
    }

    @Test
    fun createAndBindInSameDatabase_projectionPending_returnsCommittedNeedsRecovery_noRollback() = runBlocking {
        var rollbackCalled = false
        var insertCalled = false
        val rev = KeePassSourceRevision("sha-rev-1", 1024L)

        val fakeBridge = createBridge {
            KdbxWriteCommit(
                transactionId = "tx-recovery-1",
                outcome = KdbxWriteOutcome.Committed(
                    revision = rev,
                    projectionPending = true
                ),
                expectedBaseRevision = rev,
                finalMutationResult = Unit
            )
        }

        val executor = KeePassPasskeyCreateExecutor(fakeBridge)
        val request = sampleRequest()

        val outcome = executor.createAndBindInSameDatabase(
            request = request,
            insertPasskey = { insertCalled = true },
            rollbackPasskey = { rollbackCalled = true }
        )

        assertTrue(outcome is PasskeyCreationOutcome.CommittedNeedsRecovery)
        val recovery = outcome as PasskeyCreationOutcome.CommittedNeedsRecovery
        assertEquals("tx-recovery-1", recovery.transactionId)
        assertFalse("Must not rollback when candidate is durable", rollbackCalled)
        assertFalse(insertCalled)
    }

    @Test
    fun createAndBindInSameDatabase_failedWithKdbxDurable_returnsCommittedNeedsRecovery_noRollback() = runBlocking {
        var rollbackCalled = false
        val rev = KeePassSourceRevision("sha-rev-1", 1024L)

        val fakeBridge = createBridge {
            KdbxWriteCommit(
                transactionId = "tx-recovery-2",
                outcome = KdbxWriteOutcome.DurableNeedsRecovery(
                    stage = KdbxWriteStage.ROOM_CALLBACK,
                    revision = rev,
                    cause = IOException("Post commit error")
                ),
                expectedBaseRevision = rev,
                finalMutationResult = null
            )
        }

        val executor = KeePassPasskeyCreateExecutor(fakeBridge)
        val request = sampleRequest()

        val outcome = executor.createAndBindInSameDatabase(
            request = request,
            insertPasskey = {},
            rollbackPasskey = { rollbackCalled = true }
        )

        assertTrue(outcome is PasskeyCreationOutcome.CommittedNeedsRecovery)
        val recovery = outcome as PasskeyCreationOutcome.CommittedNeedsRecovery
        assertEquals("tx-recovery-2", recovery.transactionId)
        assertFalse("Must never delete or rollback durable passkey", rollbackCalled)
    }

    @Test
    fun createAndBindInSameDatabase_failedBeforeCommit_rollsBackAndReturnsNotCommitted() = runBlocking {
        var rollbackCalledWith: String? = null
        val rev = KeePassSourceRevision("sha-rev-1", 1024L)
        val ioException = IOException("Disk error during candidate write")

        val fakeBridge = createBridge {
            KdbxWriteCommit(
                transactionId = "tx-fail",
                outcome = KdbxWriteOutcome.NotCommitted(
                    stage = KdbxWriteStage.ENCODE,
                    cause = ioException
                ),
                expectedBaseRevision = rev,
                finalMutationResult = null
            )
        }

        val executor = KeePassPasskeyCreateExecutor(fakeBridge)
        val request = sampleRequest()

        val outcome = executor.createAndBindInSameDatabase(
            request = request,
            insertPasskey = {},
            rollbackPasskey = { rollbackCalledWith = it }
        )

        assertTrue(outcome is PasskeyCreationOutcome.NotCommitted)
        val notCommitted = outcome as PasskeyCreationOutcome.NotCommitted
        assertEquals(ioException, notCommitted.cause)
        assertEquals(request.passkey.credentialId, rollbackCalledWith)
    }

    @Test
    fun createAndBindInSameDatabase_conflict_rollsBackAndReturnsNotCommitted() = runBlocking {
        var rollbackCalled = false
        val expectedRev = KeePassSourceRevision("rev-1", 100L)
        val actualRev = KeePassSourceRevision("rev-2", 200L)

        val fakeBridge = createBridge {
            KdbxWriteCommit(
                transactionId = "tx-conflict",
                outcome = KdbxWriteOutcome.Conflict(
                    expected = expectedRev,
                    actual = actualRev
                ),
                expectedBaseRevision = expectedRev,
                finalMutationResult = null
            )
        }

        val executor = KeePassPasskeyCreateExecutor(fakeBridge)
        val request = sampleRequest()

        val outcome = executor.createAndBindInSameDatabase(
            request = request,
            insertPasskey = {},
            rollbackPasskey = { rollbackCalled = true }
        )

        assertTrue(outcome is PasskeyCreationOutcome.NotCommitted)
        assertTrue(rollbackCalled)
    }

    @Test
    fun createAndBindInSameDatabase_missingBridge_rejectedWithRollback() = runBlocking {
        var rollbackCalled = false
        val executor = KeePassPasskeyCreateExecutor(bridge = null)
        val request = sampleRequest()

        val outcome = executor.createAndBindInSameDatabase(
            request = request,
            insertPasskey = {},
            rollbackPasskey = { rollbackCalled = true }
        )

        assertTrue(outcome is PasskeyCreationOutcome.NotCommitted)
        assertTrue(rollbackCalled)
    }
}
