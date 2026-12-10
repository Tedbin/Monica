package takagi.ru.monica.keepass

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import takagi.ru.monica.data.KeePassDatabaseSourceType
import takagi.ru.monica.data.KeePassOpenMode
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.PasswordDatabase

@RunWith(RobolectricTestRunner::class)
class KeePassWriteRecoveryTest {
    private lateinit var database: PasswordDatabase
    private lateinit var repository: KeePassWriteRecoveryRepository

    @Before
    fun setUp() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        database = Room.inMemoryDatabaseBuilder(application, PasswordDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        database.localKeePassDatabaseDao().insertDatabase(
            LocalKeePassDatabase(
                id = DATABASE_ID,
                name = "Recovery test",
                filePath = "working.kdbx",
                sourceType = KeePassDatabaseSourceType.REMOTE_WEBDAV,
                sourceId = 42L,
                openMode = KeePassOpenMode.WORKING_COPY,
                workingCopyPath = "working.kdbx",
            ),
        )
        repository = KeePassWriteRecoveryRepository(database)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun revisionRecoveryDistinguishesBaseCandidateAndUnknown() {
        assertEquals(
            KeePassWriteRecoveryDecision.ABORT_BASE,
            KeePassWriteRecoveryDecision.decide(BASE, BASE, CANDIDATE),
        )
        assertEquals(
            KeePassWriteRecoveryDecision.REPLAY_CANDIDATE,
            KeePassWriteRecoveryDecision.decide(CANDIDATE, BASE, CANDIDATE),
        )
        assertEquals(
            KeePassWriteRecoveryDecision.CONFLICT_UNKNOWN,
            KeePassWriteRecoveryDecision.decide(UNKNOWN, BASE, CANDIDATE),
        )
    }

    @Test
    fun intentBeforeReplacementIsCanceledWhenBaseRevisionStillWins() = runBlocking {
        repository.beginIntent(
            transactionId = "tx-base",
            databaseId = DATABASE_ID,
            baseRevision = BASE,
            candidateRevision = CANDIDATE,
            projectionKind = KeePassWriteProjectionKind.ENTRY_COUNT,
            remotePayload = payload("change-base"),
        )

        repository.markAborted("tx-base")

        val intent = requireNotNull(repository.getIntent("tx-base"))
        val outbox = requireNotNull(repository.getOutboxByTransaction("tx-base"))
        assertEquals(KeePassWriteCommitState.ABORTED.name, intent.commitState)
        assertEquals(KeePassProjectionState.ABORTED.name, intent.projectionState)
        assertEquals(KeePassRemoteOutboxState.CANCELLED.name, intent.remoteState)
        assertEquals(KeePassRemoteOutboxState.CANCELLED.name, outbox.state)
        assertEquals(0, database.keepassPendingChangeDao().getUnfinishedChangesByDatabase(DATABASE_ID).size)
    }

    @Test
    fun candidateRecoveryFinalizesOutboxAndProjectionIdempotentlyAfterProcessDeath() = runBlocking {
        repository.beginIntent(
            transactionId = "tx-candidate",
            databaseId = DATABASE_ID,
            baseRevision = BASE,
            candidateRevision = CANDIDATE,
            projectionKind = KeePassWriteProjectionKind.ENTRY_COUNT,
            remotePayload = payload("change-candidate"),
        )

        // Simulate a new process recovering after KDBX replacement but before Room finalization.
        repository = KeePassWriteRecoveryRepository(database)
        val waitingIntent = requireNotNull(repository.getIntent("tx-candidate"))
        val waitingOutbox = requireNotNull(repository.getOutboxByTransaction("tx-candidate"))
        assertEquals(KeePassWriteCommitState.INTENT.name, waitingIntent.commitState)
        assertEquals(KeePassProjectionState.PENDING.name, waitingIntent.projectionState)
        assertEquals(KeePassRemoteOutboxState.WAITING_COMMIT.name, waitingIntent.remoteState)
        assertEquals(KeePassRemoteOutboxState.WAITING_COMMIT.name, waitingOutbox.state)
        assertEquals(0, database.keepassPendingChangeDao().getUnfinishedChangesByDatabase(DATABASE_ID).size)

        repository.markCandidateDurable("tx-candidate")
        val durablePending = requireNotNull(repository.getIntent("tx-candidate"))
        val pendingOutbox = requireNotNull(repository.getOutboxByTransaction("tx-candidate"))
        assertEquals(KeePassWriteCommitState.DURABLE.name, durablePending.commitState)
        assertEquals(KeePassProjectionState.PENDING.name, durablePending.projectionState)
        assertEquals(KeePassRemoteOutboxState.PENDING.name, durablePending.remoteState)
        assertEquals(KeePassRemoteOutboxState.PENDING.name, pendingOutbox.state)
        assertEquals(1, database.keepassPendingChangeDao().getUnfinishedChangesByDatabase(DATABASE_ID).size)

        repository.markCandidateDurable("tx-candidate")
        repository.markProjectionApplied("tx-candidate")
        repository.markProjectionApplied("tx-candidate")

        val intent = requireNotNull(repository.getIntent("tx-candidate"))
        val outbox = requireNotNull(repository.getOutboxByTransaction("tx-candidate"))
        assertEquals(KeePassWriteCommitState.DURABLE.name, intent.commitState)
        assertEquals(KeePassProjectionState.APPLIED.name, intent.projectionState)
        assertEquals(KeePassRemoteOutboxState.PENDING.name, intent.remoteState)
        assertEquals(KeePassRemoteOutboxState.PENDING.name, outbox.state)
        assertEquals(1, database.keepassPendingChangeDao().getUnfinishedChangesByDatabase(DATABASE_ID).size)
    }

    @Test
    fun unknownRevisionBlocksProjectionAndRemoteReplay() = runBlocking {
        repository.beginIntent(
            transactionId = "tx-unknown",
            databaseId = DATABASE_ID,
            baseRevision = BASE,
            candidateRevision = CANDIDATE,
            projectionKind = KeePassWriteProjectionKind.DATABASE_METADATA,
            remotePayload = payload("change-unknown"),
        )

        repository.markConflict("tx-unknown", UNKNOWN)

        val intent = requireNotNull(repository.getIntent("tx-unknown"))
        val outbox = requireNotNull(repository.getOutboxByTransaction("tx-unknown"))
        assertEquals(KeePassWriteCommitState.CONFLICT.name, intent.commitState)
        assertEquals(KeePassProjectionState.CONFLICT.name, intent.projectionState)
        assertEquals(KeePassRemoteOutboxState.CONFLICT.name, intent.remoteState)
        assertEquals(KeePassRemoteOutboxState.CONFLICT.name, outbox.state)
        assertEquals(0, database.keepassPendingChangeDao().getUnfinishedChangesByDatabase(DATABASE_ID).size)
    }

    @Test
    fun outboxRetryConflictCompletionAndDuplicateSuppressionAreDurable() = runBlocking {
        repository.beginIntent(
            transactionId = "tx-outbox",
            databaseId = DATABASE_ID,
            baseRevision = BASE,
            candidateRevision = CANDIDATE,
            projectionKind = KeePassWriteProjectionKind.NONE,
            remotePayload = payload("change-outbox"),
        )
        repository.beginIntent(
            transactionId = "tx-outbox",
            databaseId = DATABASE_ID,
            baseRevision = BASE,
            candidateRevision = CANDIDATE,
            projectionKind = KeePassWriteProjectionKind.NONE,
            remotePayload = payload("change-outbox"),
        )
        repository.markCandidateDurable("tx-outbox")
        val initial = requireNotNull(repository.getOutboxByTransaction("tx-outbox"))
        repository.markOutboxInProgress(initial)
        repository.markOutboxRetry(initial, IllegalStateException("offline"), retryDelayMillis = 0L)
        val retry = requireNotNull(repository.getOutboxByTransaction("tx-outbox"))
        assertEquals(KeePassRemoteOutboxState.RETRY.name, retry.state)
        assertEquals(1, retry.attemptCount)

        repository.markOutboxConflict(retry, KeePassSourceChangedException("remote conflict"))
        val conflict = requireNotNull(repository.getOutboxByTransaction("tx-outbox"))
        assertEquals(KeePassRemoteOutboxState.CONFLICT.name, conflict.state)

        repository.markOutboxCompleted(conflict)
        val completed = requireNotNull(repository.getOutboxByTransaction("tx-outbox"))
        assertEquals(KeePassRemoteOutboxState.COMPLETED.name, completed.state)
        assertNotNull(completed.completedAt)
        assertEquals(1, database.keepassPendingChangeDao().getUnfinishedChangesByDatabase(DATABASE_ID).size)
    }

    @Test
    fun newerDurableRevisionSupersedesOlderQueuedUpload() = runBlocking {
        repository.beginIntent(
            transactionId = "tx-old",
            databaseId = DATABASE_ID,
            baseRevision = BASE,
            candidateRevision = CANDIDATE,
            projectionKind = KeePassWriteProjectionKind.NONE,
            remotePayload = payload("change-old"),
        )
        repository.markCandidateDurable("tx-old")
        repository.beginIntent(
            transactionId = "tx-new",
            databaseId = DATABASE_ID,
            baseRevision = CANDIDATE,
            candidateRevision = NEWER,
            projectionKind = KeePassWriteProjectionKind.NONE,
            remotePayload = payload("change-new", workingHash = NEWER.sha256),
        )
        repository.markCandidateDurable("tx-new")

        assertEquals(
            KeePassRemoteOutboxState.SUPERSEDED.name,
            repository.getOutboxByTransaction("tx-old")?.state,
        )
        assertEquals(
            KeePassRemoteOutboxState.PENDING.name,
            repository.getOutboxByTransaction("tx-new")?.state,
        )
        assertEquals("tx-new", repository.getRunnableOutboxForDatabase(DATABASE_ID)?.transactionId)
    }

    @Test
    fun beginIntent_storesAndRetrievesRecoveryDescriptor() = runBlocking {
        val descriptor = WriteRecoveryDescriptor.PasskeyCreateBind(
            databaseId = DATABASE_ID,
            passkeyCredentialId = "cred-1",
            passkeyNativeUuid = "uuid-1",
            targetPasswordRecordId = 100L,
            targetPasswordNativeUuid = "uuid-pass-1"
        )
        val intent = repository.beginIntent(
            transactionId = "tx-descriptor",
            databaseId = DATABASE_ID,
            baseRevision = BASE,
            candidateRevision = CANDIDATE,
            projectionKind = KeePassWriteProjectionKind.PASSKEY_CREATE_AND_BIND,
            remotePayload = null,
            recoveryDescriptor = descriptor
        )
        assertEquals(descriptor, intent.recoveryDescriptor)

        val retrieved = repository.getIntent("tx-descriptor")
        assertNotNull(retrieved)
        assertEquals(descriptor, retrieved?.recoveryDescriptor)
    }

    @Test
    fun isTransactionCandidateDurable_distinguishesPreAndPostDurable() = runBlocking {
        repository.beginIntent(
            transactionId = "tx-durable-check",
            databaseId = DATABASE_ID,
            baseRevision = BASE,
            candidateRevision = CANDIDATE,
            projectionKind = KeePassWriteProjectionKind.PASSKEY_CREATE_AND_BIND,
            remotePayload = null
        )
        assertFalse(repository.isTransactionCandidateDurable("tx-durable-check"))

        repository.markCandidateDurable("tx-durable-check")
        assertTrue(repository.isTransactionCandidateDurable("tx-durable-check"))

        repository.markProjectionApplied("tx-durable-check")
        assertTrue(repository.isTransactionCandidateDurable("tx-durable-check"))
    }

    private fun payload(changeId: String, workingHash: String = CANDIDATE.sha256): KeePassRemoteUploadPayload {
        val changeSet = KeePassChangeSet(
            changeId = changeId,
            databaseId = DATABASE_ID,
            target = KeePassChangeTarget.GROUP,
            operation = KeePassChangeOperation.RENAME_GROUP,
            entryUuid = null,
            baseFingerprint = null,
            structurePatch = KeePassStructureChangePatch(
                sourceGroupPath = "Root/Old",
                sourceGroupUuid = "00000000-0000-0000-0000-000000000001",
                newGroupName = "New",
            ),
        )
        return KeePassRemoteUploadPayload(
            changeSets = listOf(changeSet),
            remoteEtag = "etag-1",
            baseHash = BASE.sha256,
            workingHashAtChange = workingHash,
        )
    }

    companion object {
        private const val DATABASE_ID = 7L
        private val BASE = KeePassSourceRevision("base", 100L)
        private val CANDIDATE = KeePassSourceRevision("candidate", 120L)
        private val NEWER = KeePassSourceRevision("newer", 140L)
        private val UNKNOWN = KeePassSourceRevision("unknown", 130L)
    }
}
