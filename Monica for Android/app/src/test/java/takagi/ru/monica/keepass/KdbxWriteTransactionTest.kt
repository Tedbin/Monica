package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.CandidateEncodingLease
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.models.Meta
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import takagi.ru.monica.data.KeePassDatabaseSourceType
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase

@RunWith(RobolectricTestRunner::class)
class KdbxWriteTransactionTest {
    @Test
    fun `successful commit orders intent replacement and finalization`() = runBlocking {
        val fixture = fixture()
        val commit = fixture.transaction.commit(
            request = fixture.request(),
            mutation = { fixture.updatedPlan() },
        )

        assertTrue(commit.outcome is KdbxWriteOutcome.Committed)
        assertEquals(
            listOf("encode", "verify", "intent", "replace", "durable", "projection"),
            fixture.events,
        )
        assertTrue(fixture.artifact.closed)
        assertEquals(fixture.artifact.revision, (commit.outcome as KdbxWriteOutcome.Committed).revision)
    }

    @Test
    fun `verification failure never persists an intent or replaces the source`() = runBlocking {
        val fixture = fixture()
        fixture.source.verifyError = IOException("candidate rejected")

        val commit = fixture.transaction.commit(
            request = fixture.request(),
            mutation = { fixture.updatedPlan() },
        )

        val outcome = commit.outcome as KdbxWriteOutcome.NotCommitted
        assertEquals(KdbxWriteStage.CANDIDATE_VERIFY, outcome.stage)
        assertFalse(fixture.events.contains("intent"))
        assertFalse(fixture.events.contains("replace"))
        assertTrue(fixture.artifact.closed)
    }

    @Test
    fun `replacement failure after source advance becomes durable recovery`() = runBlocking {
        val fixture = fixture()
        fixture.source.replaceError = IOException("post-replace failure")
        fixture.source.advanceBeforeReplaceError = true
        fixture.ledger.recoveryResolution = KdbxRecoveryResolution.DURABLE

        val commit = fixture.transaction.commit(
            request = fixture.request(),
            mutation = { fixture.updatedPlan() },
        )

        val outcome = commit.outcome as KdbxWriteOutcome.DurableNeedsRecovery
        assertEquals(KdbxWriteStage.REPLACE, outcome.stage)
        assertEquals(fixture.artifact.revision, outcome.revision)
        assertEquals(listOf("encode", "verify", "intent", "replace", "recover"), fixture.events)
        assertTrue(fixture.artifact.closed)
    }

    @Test
    fun `cancellation after replacement still classifies recovery outside cancelled context`() = runBlocking {
        val fixture = fixture()
        val cancelledJob = Job()
        fixture.source.cancelJobOnReplace = cancelledJob
        fixture.source.replaceCancellation = CancellationException("cancelled after replacement")
        fixture.ledger.requireActiveRecovery = true
        fixture.ledger.recoveryResolution = KdbxRecoveryResolution.DURABLE

        val thrown = runCatching {
            withContext(cancelledJob) {
                fixture.transaction.commit(
                    request = fixture.request(),
                    mutation = { fixture.updatedPlan() },
                )
            }
        }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
        assertEquals(listOf("encode", "verify", "intent", "replace", "recover"), fixture.events)
        val outcome = fixture.transaction.outcome("tx-test")?.outcome
        assertTrue(outcome is KdbxWriteOutcome.DurableNeedsRecovery)
        assertTrue(fixture.artifact.closed)
    }

    @Test
    fun `prepared artifact uses the same verification and commit lifecycle`() = runBlocking {
        val fixture = fixture()
        val commit = fixture.transaction.commitArtifactLocked(
            request = fixture.request(),
            session = fixture.source.session,
            artifact = fixture.artifact,
            plan = fixture.updatedPlan(),
        )

        assertTrue(commit.outcome is KdbxWriteOutcome.Committed)
        assertEquals(
            listOf("verify", "intent", "replace", "durable", "projection"),
            fixture.events,
        )
        assertTrue(fixture.artifact.closed)
    }

    @Test
    fun `commit records the base check phase`() = runBlocking {
        val fixture = fixture()
        val aggregator = ActionTraceAggregator(actionId = "aggregator-action")

        fixture.transaction.commit(
            request = fixture.request().copy(
                actionId = "action-test",
                traceAggregator = aggregator,
            ),
            mutation = { fixture.updatedPlan() },
        )

        assertTrue(aggregator.getSpans().any { it.phase == WritePhase.BASE_CHECK })
    }

    @Test
    fun `trace uses one effective action id when the request omits it`() = runBlocking {
        val fixture = fixture()
        val aggregator = ActionTraceAggregator(actionId = "aggregator-action")
        val request = fixture.request().copy(traceAggregator = aggregator)

        fixture.transaction.commit(
            request = request,
            mutation = { fixture.updatedPlan() },
        )

        val actionIds = aggregator.getSpans().map { it.context.actionId }.distinct()
        assertEquals(listOf(request.effectiveActionId), actionIds)
    }

    private fun fixture(): Fixture {
        val credentials = Credentials.from(EncryptedValue.fromString("password"))
        val base = KeePassDatabase.Ver4x.create(
            rootName = "Base",
            meta = Meta(),
            credentials = credentials,
        )
        val updated = KeePassDatabase.Ver4x.create(
            rootName = "Updated",
            meta = Meta(),
            credentials = credentials,
        )
        val revision = KeePassSourceRevision("base", 10)
        val candidateRevision = KeePassSourceRevision("candidate", 20)
        val events = mutableListOf<String>()
        val artifact = FakeArtifact(
            file = File.createTempFile("kdbx-write-test-", ".kdbx").apply { deleteOnExit() },
            revision = candidateRevision,
        )
        val source = FakeSource(
            session = KdbxLoadedSession(
                database = LocalKeePassDatabase(
                    id = 7,
                    name = "Test",
                    filePath = "test.kdbx",
                    storageLocation = KeePassStorageLocation.INTERNAL,
                    sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
                ),
                credentials = credentials,
                keePassDatabase = base,
                sourceEtag = null,
                sourceLastModified = null,
                sourceRevision = revision,
            ),
            currentRevision = revision,
            artifact = artifact,
            events = events,
        )
        val ledger = FakeLedger(events)
        val projection = FakeProjection(events)
        val outbox = FakeOutbox(events)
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
            artifact = artifact,
            updated = updated,
            events = events,
        )
    }

    private data class Fixture(
        val transaction: KdbxWriteTransaction,
        val source: FakeSource,
        val ledger: FakeLedger,
        val artifact: FakeArtifact,
        val updated: KeePassDatabase,
        val events: MutableList<String>,
    ) {
        fun request() = KdbxWriteRequest(
            databaseId = 7,
            expectedBaseRevision = source.session.sourceRevision,
            transactionId = "tx-test",
        )

        fun updatedPlan() = KdbxMutationPlan(
            updatedDatabase = updated,
            result = Unit,
            projectionKind = KeePassWriteProjectionKind.ENTRY_COUNT,
        )
    }

    private class FakeSource(
        val session: KdbxLoadedSession,
        var currentRevision: KeePassSourceRevision,
        private val artifact: FakeArtifact,
        private val events: MutableList<String>,
    ) : KdbxWriteSourcePort {
        var verifyError: Throwable? = null
        var replaceError: Throwable? = null
        var replaceCancellation: CancellationException? = null
        var cancelJobOnReplace: Job? = null
        var advanceBeforeReplaceError = false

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
            verifyError?.let { throw it }
        }

        override suspend fun <T> replaceCandidate(
            session: KdbxLoadedSession,
            request: KdbxWriteRequest,
            plan: KdbxMutationPlan<T>,
            artifact: KdbxEncodedArtifact,
            spanCollector: TransactionSpanCollector,
        ) {
            events += "replace"
            cancelJobOnReplace?.cancel()
            replaceCancellation?.let { throw it }
            if (advanceBeforeReplaceError) {
                currentRevision = artifact.revision
            }
            replaceError?.let { throw it }
            currentRevision = artifact.revision
        }

        override suspend fun triggerPrecomputation(
            session: KdbxLoadedSession,
            plan: KdbxMutationPlan<*>,
        ) = Unit

        override fun isRemoteSource(session: KdbxLoadedSession): Boolean = false

        override suspend fun beforeReplacement(databaseId: Long) = Unit

        override suspend fun afterCandidateVerification(databaseId: Long) = Unit

        override fun normalizeFailure(operation: String, databaseId: Long, error: Throwable): Throwable =
            error

        override fun invalidate(databaseId: Long) = Unit
    }

    private class FakeLedger(
        private val events: MutableList<String>,
    ) : KdbxWriteLedgerPort {
        var recoveryResolution = KdbxRecoveryResolution.UNKNOWN
        var requireActiveRecovery = false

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
        }

        override suspend fun markCandidateDurable(transactionId: String) {
            events += "durable"
        }

        override suspend fun recoverAfterFailure(
            transactionId: String,
            currentRevision: KeePassSourceRevision,
            baseRevision: KeePassSourceRevision,
            candidateRevision: KeePassSourceRevision,
        ): KdbxRecoveryResolution {
            events += "recover"
            if (requireActiveRecovery) {
                currentCoroutineContext().ensureActive()
            }
            return recoveryResolution
        }
    }

    private class FakeProjection(
        private val events: MutableList<String>,
    ) : KdbxWriteProjectionPort {
        override suspend fun apply(
            transactionId: String,
            session: KdbxLoadedSession,
            plan: KdbxMutationPlan<*>,
        ) {
            events += "projection"
        }
    }

    private class FakeOutbox(
        private val events: MutableList<String>,
    ) : KdbxWriteOutboxPort {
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

    private class FakeArtifact(
        override val file: File,
        override val revision: KeePassSourceRevision,
    ) : KdbxEncodedArtifact {
        override val lease: CandidateEncodingLease? = null
        override var verificationReceipt: CandidateVerificationReceipt? = null
        var closed = false

        override fun close() {
            closed = true
        }
    }
}
