package takagi.ru.monica.keepass.kdx16

import app.keemobile.kotpass.database.CandidateEncodingLease
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import takagi.ru.monica.keepass.KdbxContentBinding
import takagi.ru.monica.keepass.KdbxContentCommitDescriptor
import takagi.ru.monica.keepass.KdbxContentKind
import takagi.ru.monica.keepass.KdbxContentOperation
import takagi.ru.monica.keepass.KdbxEncodedArtifact
import takagi.ru.monica.keepass.KdbxFinalizationResult
import takagi.ru.monica.keepass.KdbxLoadedSession
import takagi.ru.monica.keepass.KdbxMutationPlan
import takagi.ru.monica.keepass.KdbxProjectionReplayRequest
import takagi.ru.monica.keepass.KdbxRecoveryLedgerPort
import takagi.ru.monica.keepass.KdbxRecoveryProjectionPort
import takagi.ru.monica.keepass.KdbxRecoveryRecord
import takagi.ru.monica.keepass.KdbxRecoveryRollbackPort
import takagi.ru.monica.keepass.KdbxRecoveryState
import takagi.ru.monica.keepass.KdbxWriteAdapters
import takagi.ru.monica.keepass.KdbxWriteCommit
import takagi.ru.monica.keepass.KdbxWriteLedgerPort
import takagi.ru.monica.keepass.KdbxWriteLocks
import takagi.ru.monica.keepass.KdbxWriteOutboxPort
import takagi.ru.monica.keepass.KdbxWriteOutcome
import takagi.ru.monica.keepass.KdbxWriteProjectionPort
import takagi.ru.monica.keepass.KdbxWriteRecoveryExecutor
import takagi.ru.monica.keepass.KdbxWriteRequest
import takagi.ru.monica.keepass.KdbxWriteSession
import takagi.ru.monica.keepass.KdbxWriteSourcePort
import takagi.ru.monica.keepass.KdbxWriteStage
import takagi.ru.monica.keepass.KdbxWriteTransaction
import takagi.ru.monica.keepass.KeePassProjectionState
import takagi.ru.monica.keepass.KeePassRemoteUploadPayload
import takagi.ru.monica.keepass.KeePassSourceRevision
import takagi.ru.monica.keepass.KeePassWriteCommitState
import takagi.ru.monica.keepass.KeePassWriteProjectionKind
import takagi.ru.monica.keepass.KeePassWriteRecoveryDecision
import takagi.ru.monica.keepass.TransactionSpanCollector
import takagi.ru.monica.keepass.WriteRecoveryDescriptor
import takagi.ru.monica.keepass.toKdbxRecoveryRecord

@RunWith(RobolectricTestRunner::class)
class Kdx16TransactionRecoveryIntegrationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `password create commits and persists the native identity`() = runBlocking {
        val base = Kdx16Fixture.baseDatabase()
        val uuid = Kdx16Fixture.entryUuid("KDX16_NEW_PASSWORD")
        val updated = Kdx16Fixture.newEntry(base, "KDX16_NEW_PASSWORD", emptyMap(), uuid)
        val fixture = fixture(base, updated, uuid)

        val commit = fixture.transaction.commit(fixture.request()) {
            Kdx16Fixture.plan(updated, uuid)
        }

        assertTrue(commit.outcome is KdbxWriteOutcome.Committed)
        val descriptor = fixture.ledger.contentDescriptor()
        assertNotNull(descriptor)
        assertEquals(KdbxContentKind.PASSWORD, descriptor!!.kind)
        assertEquals(KdbxContentOperation.CREATE, descriptor.operation)
        assertEquals(uuid.toString(), descriptor.identity.nativeUuid)
        assertEquals(
            listOf("encode", "verify", "intent", "replace", "durable", "projection"),
            fixture.events,
        )
    }

    @Test
    fun `passkey steam and attachment plans are classified without caller descriptors`() =
        runBlocking {
            val base = Kdx16Fixture.baseDatabase()

            val passkeyUuid = Kdx16Fixture.entryUuid(Kdx16Fixture.PASSKEY_TITLE)
            val passkey = fixture(base, Kdx16Fixture.passkeyDatabase(), passkeyUuid)
            passkey.transaction.commit(passkey.request()) {
                Kdx16Fixture.plan(passkey.updatedDatabase, passkeyUuid)
            }
            assertEquals(KdbxContentKind.PASSKEY, passkey.ledger.contentDescriptor()?.kind)
            assertTrue(passkey.ledger.contentDescriptor()?.binding is KdbxContentBinding.Passkey)

            val steamUuid = Kdx16Fixture.entryUuid(Kdx16Fixture.STEAM_TITLE)
            val steam = fixture(base, Kdx16Fixture.steamDatabase(), steamUuid)
            steam.transaction.commit(steam.request()) {
                Kdx16Fixture.plan(steam.updatedDatabase, steamUuid)
            }
            assertEquals(KdbxContentKind.STEAM, steam.ledger.contentDescriptor()?.kind)
            val steamBinding = steam.ledger.contentDescriptor()?.binding
            assertTrue(steamBinding is KdbxContentBinding.Steam)
            assertNotNull((steamBinding as KdbxContentBinding.Steam).maFileAttachmentId)

            val attachment = fixture(
                base,
                Kdx16Fixture.attach(base, Kdx16Fixture.PASSWORD_TITLE),
                Unit,
            )
            attachment.transaction.commit(attachment.request()) {
                Kdx16Fixture.plan(attachment.updatedDatabase, Unit).copy(
                    projectionKind = KeePassWriteProjectionKind.ENTRY_COUNT,
                )
            }
            assertEquals(KdbxContentKind.ATTACHMENT, attachment.ledger.contentDescriptor()?.kind)
            val attachmentBinding = attachment.ledger.contentDescriptor()?.binding
            assertTrue(attachmentBinding is KdbxContentBinding.Attachment)
            assertTrue(
                (attachmentBinding as KdbxContentBinding.Attachment)
                    .attachmentIds.single()
                    .startsWith("v1:"),
            )
        }

    @Test
    fun `invalid content plan is rejected before encode intent and replace`() = runBlocking {
        val base = Kdx16Fixture.baseDatabase()
        val noteUuid = Kdx16Fixture.entryUuid("KDX16_NOTE")
        val noteUpdated = Kdx16Fixture.newEntry(
            base,
            "KDX16_NOTE",
            mapOf(
                "MonicaItemType" to app.keemobile.kotpass.models.EntryValue.Plain("NOTE"),
            ),
            noteUuid,
        )
        val wrongDescriptor = KdbxContentCommitDescriptor.create(
            kind = KdbxContentKind.PASSWORD,
            databaseId = Kdx16Fixture.DATABASE_ID,
            nativeUuid = noteUuid.toString(),
        )
        val fixture = fixture(base, noteUpdated, noteUuid)

        val commit = fixture.transaction.commit(fixture.request()) {
            Kdx16Fixture.plan(noteUpdated, noteUuid).copy(contentCommit = wrongDescriptor)
        }

        val outcome = commit.outcome as KdbxWriteOutcome.NotCommitted
        assertEquals(KdbxWriteStage.CONTENT_PROTOCOL, outcome.stage)
        assertTrue(fixture.events.isEmpty())
        assertEquals(0, fixture.source.replaceCalls)
        assertTrue(fixture.ledger.records.isEmpty())
    }

    @Test
    fun `create plan for an existing native uuid is rejected`() = runBlocking {
        val base = Kdx16Fixture.baseDatabase()
        val existing = Kdx16Fixture.existingEntryUuid(Kdx16Fixture.PASSWORD_TITLE)
        val updated = Kdx16Fixture.updateEntryFields(
            base,
            Kdx16Fixture.PASSWORD_TITLE,
            mapOf("Password" to app.keemobile.kotpass.models.EntryValue.Plain("kdx16-new")),
        )
        val duplicate = KdbxContentCommitDescriptor.create(
            kind = KdbxContentKind.PASSWORD,
            databaseId = Kdx16Fixture.DATABASE_ID,
            nativeUuid = existing.toString(),
        )
        val fixture = fixture(base, updated, existing)

        val commit = fixture.transaction.commit(fixture.request()) {
            Kdx16Fixture.plan(updated, existing).copy(contentCommit = duplicate)
        }

        val outcome = commit.outcome as KdbxWriteOutcome.NotCommitted
        assertEquals(KdbxWriteStage.CONTENT_PROTOCOL, outcome.stage)
        assertEquals("content-already-exists", outcome.cause.message)
        assertFalse(fixture.events.contains("encode"))
        assertEquals(0, fixture.source.replaceCalls)
    }

    @Test
    fun `delete classifies the removed native entry`() = runBlocking {
        val base = Kdx16Fixture.baseDatabase()
        val updated = Kdx16Fixture.removeEntry(base, Kdx16Fixture.NOTE_TITLE)
        val fixture = fixture(base, updated, true)

        fixture.transaction.commit(fixture.request()) {
            Kdx16Fixture.plan(updated, true).copy(
                projectionKind = KeePassWriteProjectionKind.ENTRY_COUNT,
            )
        }

        val descriptor = fixture.ledger.contentDescriptor()
        assertNotNull(descriptor)
        assertEquals(KdbxContentKind.NOTE, descriptor!!.kind)
        assertEquals(KdbxContentOperation.DELETE, descriptor.operation)
        assertEquals(
            Kdx16Fixture.existingEntryUuid(Kdx16Fixture.NOTE_TITLE).toString(),
            descriptor.identity.nativeUuid,
        )
    }

    @Test
    fun `projection failure returns durable recovery and replay never rewrites the source`() =
        runBlocking {
            val base = Kdx16Fixture.baseDatabase()
            val updated = Kdx16Fixture.attach(base, Kdx16Fixture.PASSWORD_TITLE)
            val fixture = fixture(base, updated, Unit)
            fixture.projection.failApply = true

            val commit = fixture.transaction.commit(fixture.request()) {
                Kdx16Fixture.plan(updated, Unit).copy(
                    projectionKind = KeePassWriteProjectionKind.ENTRY_COUNT,
                )
            }

            val outcome = commit.outcome as KdbxWriteOutcome.DurableNeedsRecovery
            assertEquals(KdbxWriteStage.ROOM_CALLBACK, outcome.stage)
            assertEquals(fixture.candidateRevision, outcome.revision)
            assertEquals(1, fixture.source.replaceCalls)
            assertEquals(1, fixture.projection.applyCalls)
            assertEquals(0, fixture.projection.replayCalls)

            val record = fixture.ledger.records.getValue("tx-kdx16")
            assertEquals(KeePassWriteCommitState.DURABLE, record.commitState)
            assertEquals(KeePassProjectionState.PENDING, record.projectionState)
            assertEquals(KdbxContentKind.ATTACHMENT, record.content?.kind)

            val executor = KdbxWriteRecoveryExecutor(
                ledger = fixture.ledger,
                projection = fixture.projection,
                rollback = fixture.rollback,
            )
            val report = executor.recover(
                Kdx16Fixture.DATABASE_ID,
                fixture.candidateRevision,
            )
            assertEquals(
                KdbxRecoveryState.PROJECTION_REPLAYED,
                report.outcomes.single().state,
            )
            assertEquals(1, fixture.projection.replayCalls)
            assertEquals(
                record.content?.projectionKey,
                fixture.projection.replayRequests.single().projectionKey,
            )
            assertEquals(1, fixture.source.replaceCalls)

            val second = executor.recover(
                Kdx16Fixture.DATABASE_ID,
                fixture.candidateRevision,
            )
            assertTrue(second.outcomes.isEmpty())
            val direct = executor.recoverRecord(
                fixture.ledger.records.getValue("tx-kdx16"),
                fixture.candidateRevision,
            )
            assertEquals(KdbxRecoveryState.ALREADY_APPLIED, direct.state)
            assertEquals(1, fixture.projection.replayCalls)
            assertEquals(1, fixture.source.replaceCalls)
            assertEquals(0, fixture.rollback.count)
        }

    private fun fixture(
        base: app.keemobile.kotpass.database.KeePassDatabase,
        updated: app.keemobile.kotpass.database.KeePassDatabase,
        result: Any?,
    ): Fixture {
        val baseRevision = Kdx16Fixture.revision("kdx16-base", 100L)
        val candidateRevision = Kdx16Fixture.revision("kdx16-candidate", 200L)
        val session = Kdx16Fixture.session(base, baseRevision)
        val artifact = FakeArtifact(
            file = temporaryFolder.newFile("kdx16-$result.kdbx"),
            revision = candidateRevision,
        )
        val events = mutableListOf<String>()
        val source = RecordingSource(session, candidateRevision, artifact, events)
        val ledger = RecordingLedger(events)
        val projection = RecordingProjection(events)
        val outbox = RecordingOutbox()
        val rollback = RecordingRollback()
        val transaction = KdbxWriteTransaction(
            adapters = KdbxWriteAdapters(source, ledger, projection, outbox),
            locks = object : KdbxWriteLocks {
                override suspend fun <T> withDatabaseLock(
                    databaseId: Long,
                    block: suspend () -> T,
                ): T = block()
            },
        )
        return Fixture(
            transaction = transaction,
            source = source,
            ledger = ledger,
            projection = projection,
            rollback = rollback,
            events = events,
            candidateRevision = candidateRevision,
            updatedDatabase = updated,
            result = result,
        )
    }

    private data class Fixture(
        val transaction: KdbxWriteTransaction,
        val source: RecordingSource,
        val ledger: RecordingLedger,
        val projection: RecordingProjection,
        val rollback: RecordingRollback,
        val events: MutableList<String>,
        val candidateRevision: KeePassSourceRevision,
        val updatedDatabase: app.keemobile.kotpass.database.KeePassDatabase,
        val result: Any?,
    ) {
        fun request(): KdbxWriteRequest = KdbxWriteRequest(
            databaseId = Kdx16Fixture.DATABASE_ID,
            expectedBaseRevision = source.session.sourceRevision,
            transactionId = "tx-kdx16",
        )
    }

    private class RecordingSource(
        val session: KdbxLoadedSession,
        private val candidateRevision: KeePassSourceRevision,
        private val artifact: FakeArtifact,
        private val events: MutableList<String>,
    ) : KdbxWriteSourcePort {
        var currentRevision: KeePassSourceRevision = session.sourceRevision
        var replaceCalls: Int = 0
            private set

        override suspend fun openSession(request: KdbxWriteRequest): KdbxLoadedSession = session

        override suspend fun currentRevision(session: KdbxLoadedSession): KeePassSourceRevision =
            currentRevision

        override suspend fun <T> encodeCandidate(
            session: KdbxLoadedSession,
            request: KdbxWriteRequest,
            plan: KdbxMutationPlan<T>,
            spanCollector: TransactionSpanCollector,
        ): KdbxEncodedArtifact {
            events += "encode"
            return artifact
        }

        override suspend fun <T> verifyCandidate(
            session: KdbxLoadedSession,
            request: KdbxWriteRequest,
            plan: KdbxMutationPlan<T>,
            artifact: KdbxEncodedArtifact,
            spanCollector: TransactionSpanCollector,
        ) {
            events += "verify"
        }

        override suspend fun <T> replaceCandidate(
            session: KdbxLoadedSession,
            request: KdbxWriteRequest,
            plan: KdbxMutationPlan<T>,
            artifact: KdbxEncodedArtifact,
            spanCollector: TransactionSpanCollector,
        ) {
            events += "replace"
            replaceCalls += 1
            currentRevision = candidateRevision
        }

        override suspend fun triggerPrecomputation(
            session: KdbxLoadedSession,
            plan: KdbxMutationPlan<*>,
        ) = Unit

        override fun isRemoteSource(session: KdbxLoadedSession): Boolean = false

        override suspend fun beforeReplacement(databaseId: Long) = Unit

        override suspend fun afterCandidateVerification(databaseId: Long) = Unit

        override fun normalizeFailure(
            operation: String,
            databaseId: Long,
            error: Throwable,
        ): Throwable = error

        override fun invalidate(databaseId: Long) = Unit
    }

    private class RecordingLedger(
        private val events: MutableList<String>,
    ) : KdbxWriteLedgerPort, KdbxRecoveryLedgerPort {
        val records = LinkedHashMap<String, KdbxRecoveryRecord>()
        private var descriptor: WriteRecoveryDescriptor? = null

        fun contentDescriptor(): KdbxContentCommitDescriptor? =
            descriptor?.let(KdbxContentCommitDescriptor::fromRecoveryDescriptor)

        override suspend fun beginIntent(
            transactionId: String,
            databaseId: Long,
            baseRevision: KeePassSourceRevision,
            candidateRevision: KeePassSourceRevision,
            projectionKind: KeePassWriteProjectionKind,
            remotePayload: KeePassRemoteUploadPayload?,
            recoveryDescriptor: WriteRecoveryDescriptor?,
        ) {
            events += "intent"
            descriptor = recoveryDescriptor
            records[transactionId] = KdbxRecoveryRecord(
                transactionId = transactionId,
                databaseId = databaseId,
                baseRevision = baseRevision,
                candidateRevision = candidateRevision,
                projectionKind = projectionKind,
                commitState = KeePassWriteCommitState.INTENT,
                projectionState = if (projectionKind == KeePassWriteProjectionKind.NONE) {
                    KeePassProjectionState.NONE
                } else {
                    KeePassProjectionState.PENDING
                },
                content = recoveryDescriptor?.let(
                    KdbxContentCommitDescriptor::fromRecoveryDescriptor,
                ),
                idempotencyKey = "kdx16:$transactionId",
            )
        }

        override suspend fun markCandidateDurable(transactionId: String) {
            events += "durable"
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(commitState = KeePassWriteCommitState.DURABLE)
            }
        }

        override suspend fun recoverAfterFailure(
            transactionId: String,
            currentRevision: KeePassSourceRevision,
            baseRevision: KeePassSourceRevision,
            candidateRevision: KeePassSourceRevision,
        ): takagi.ru.monica.keepass.KdbxRecoveryResolution = when (
            KeePassWriteRecoveryDecision.decide(
                currentRevision = currentRevision,
                baseRevision = baseRevision,
                candidateRevision = candidateRevision,
            )
        ) {
            KeePassWriteRecoveryDecision.ABORT_BASE -> {
                markAborted(transactionId)
                takagi.ru.monica.keepass.KdbxRecoveryResolution.ABORTED
            }
            KeePassWriteRecoveryDecision.REPLAY_CANDIDATE ->
                takagi.ru.monica.keepass.KdbxRecoveryResolution.DURABLE
            KeePassWriteRecoveryDecision.CONFLICT_UNKNOWN -> {
                markConflict(transactionId, currentRevision)
                takagi.ru.monica.keepass.KdbxRecoveryResolution.CONFLICT
            }
        }

        override suspend fun recoverable(databaseId: Long): List<KdbxRecoveryRecord> =
            records.values.filter { record ->
                record.databaseId == databaseId &&
                    (record.commitState == KeePassWriteCommitState.INTENT ||
                        record.projectionState == KeePassProjectionState.PENDING)
            }

        override suspend fun get(transactionId: String): KdbxRecoveryRecord? =
            records[transactionId]

        override suspend fun markDurable(transactionId: String) {
            markCandidateDurable(transactionId)
        }

        override suspend fun markProjectionApplied(transactionId: String) {
            events += "applied"
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(
                    projectionState = if (record.projectionKind == KeePassWriteProjectionKind.NONE) {
                        KeePassProjectionState.NONE
                    } else {
                        KeePassProjectionState.APPLIED
                    },
                )
            }
        }

        override suspend fun markAborted(transactionId: String) {
            events += "aborted"
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(
                    commitState = KeePassWriteCommitState.ABORTED,
                    projectionState = if (record.projectionKind == KeePassWriteProjectionKind.NONE) {
                        KeePassProjectionState.NONE
                    } else {
                        KeePassProjectionState.ABORTED
                    },
                )
            }
        }

        override suspend fun markConflict(
            transactionId: String,
            currentRevision: KeePassSourceRevision,
        ) {
            events += "conflict"
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(
                    commitState = KeePassWriteCommitState.CONFLICT,
                    projectionState = if (record.projectionKind == KeePassWriteProjectionKind.NONE) {
                        KeePassProjectionState.NONE
                    } else {
                        KeePassProjectionState.CONFLICT
                    },
                )
            }
        }
    }

    private class RecordingProjection(
        private val events: MutableList<String>,
    ) : KdbxWriteProjectionPort, KdbxRecoveryProjectionPort {
        var failApply: Boolean = false
        var applyCalls: Int = 0
            private set
        var replayCalls: Int = 0
            private set
        val replayRequests = mutableListOf<KdbxProjectionReplayRequest>()

        override suspend fun apply(
            transactionId: String,
            session: KdbxLoadedSession,
            plan: KdbxMutationPlan<*>,
        ) {
            events += "projection"
            applyCalls += 1
            if (failApply) throw IllegalStateException("kdx16-projection-failure")
        }

        override suspend fun replay(request: KdbxProjectionReplayRequest) {
            replayCalls += 1
            replayRequests += request
        }
    }

    private class RecordingOutbox : KdbxWriteOutboxPort {
        override suspend fun preparePayload(
            session: KdbxLoadedSession,
            plan: KdbxMutationPlan<*>,
            candidateRevision: KeePassSourceRevision,
        ): KeePassRemoteUploadPayload? = null

        override suspend fun markRemotePending(
            session: KdbxLoadedSession,
            candidateRevision: KeePassSourceRevision,
        ) = Unit

        override suspend fun enqueue(databaseId: Long) = Unit
    }

    private class RecordingRollback : KdbxRecoveryRollbackPort {
        var count: Int = 0
            private set

        override suspend fun discard(record: KdbxRecoveryRecord) {
            count += 1
        }
    }

    private class FakeArtifact(
        override val file: File,
        override val revision: KeePassSourceRevision,
    ) : KdbxEncodedArtifact {
        override val lease: CandidateEncodingLease? = null
        override var verificationReceipt: takagi.ru.monica.keepass.CandidateVerificationReceipt? = null

        override fun close() = Unit
    }
}
