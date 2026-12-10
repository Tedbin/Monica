package takagi.ru.monica.keepass.kdx16

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.CandidateEncodingLease
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.data.KeePassDatabaseSourceType
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.keepass.KdbxCredentialArtifactCleaner
import takagi.ru.monica.keepass.KdbxCredentialChangeGateway
import takagi.ru.monica.keepass.KdbxCredentialChangeProtocol
import takagi.ru.monica.keepass.KdbxCredentialChangeRecovery
import takagi.ru.monica.keepass.KdbxCredentialChangeRequest
import takagi.ru.monica.keepass.KdbxCredentialChangeResult
import takagi.ru.monica.keepass.KdbxCredentialDurableVerification
import takagi.ru.monica.keepass.KdbxCredentialFaultMode
import takagi.ru.monica.keepass.KdbxCredentialFaultPlan
import takagi.ru.monica.keepass.KdbxCredentialFinalization
import takagi.ru.monica.keepass.KdbxCredentialMaterial
import takagi.ru.monica.keepass.KdbxCredentialPrepareResult
import takagi.ru.monica.keepass.KdbxCredentialPrepared
import takagi.ru.monica.keepass.KdbxCredentialRecoveryDisposition
import takagi.ru.monica.keepass.KdbxCredentialStage
import takagi.ru.monica.keepass.KdbxCredentialBoundary
import takagi.ru.monica.keepass.KdbxEncodedArtifact
import takagi.ru.monica.keepass.KdbxLoadedSession
import takagi.ru.monica.keepass.KdbxMutationPlan
import takagi.ru.monica.keepass.KdbxProjectionReplayRequest
import takagi.ru.monica.keepass.KdbxRecoveryLedgerPort
import takagi.ru.monica.keepass.KdbxRecoveryProjectionPort
import takagi.ru.monica.keepass.KdbxRecoveryRecord
import takagi.ru.monica.keepass.KdbxRecoveryResolution
import takagi.ru.monica.keepass.KdbxRecoveryRollbackPort
import takagi.ru.monica.keepass.KdbxWriteAdapters
import takagi.ru.monica.keepass.KdbxWriteBoundaryHook
import takagi.ru.monica.keepass.KdbxWriteCommit
import takagi.ru.monica.keepass.KdbxWriteLedgerPort
import takagi.ru.monica.keepass.KdbxWriteLocks
import takagi.ru.monica.keepass.KdbxWriteOutboxPort
import takagi.ru.monica.keepass.KdbxWriteProjectionPort
import takagi.ru.monica.keepass.KdbxWriteRecoveryExecutor
import takagi.ru.monica.keepass.KdbxWriteRequest
import takagi.ru.monica.keepass.KdbxWriteSourcePort
import takagi.ru.monica.keepass.KdbxWriteTransaction
import takagi.ru.monica.keepass.KeePassDatabaseCredentialEditor
import takagi.ru.monica.keepass.KeePassDatabaseSettingsEditor
import takagi.ru.monica.keepass.KeePassKeyFileChangeMode
import takagi.ru.monica.keepass.KeePassProjectionState
import takagi.ru.monica.keepass.KeePassRemoteUploadPayload
import takagi.ru.monica.keepass.KeePassSourceRevision
import takagi.ru.monica.keepass.KeePassSourceSafety
import takagi.ru.monica.keepass.KeePassWriteCommitState
import takagi.ru.monica.keepass.KeePassWriteProjectionKind
import takagi.ru.monica.keepass.KeePassWriteRecoveryDecision
import takagi.ru.monica.keepass.TransactionSpanCollector
import takagi.ru.monica.keepass.WriteRecoveryDescriptor
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * KDX-16-B device evidence on the real Android filesystem.
 *
 * It exercises the production protocol and shared write transaction with a
 * real KDBX file, real fsync/atomic rename and real credential re-open. The
 * ledger/projection adapters are in-memory test doubles; no Room schema or
 * shared DAO is involved.
 */
@RunWith(AndroidJUnit4::class)
class Kdx16bCredentialDeviceTest {
    private lateinit var root: File

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(context.cacheDir, "kdx16b-device-${UUID.randomUUID()}").also { it.mkdirs() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun credentialChangeReopensWithNewCredentialAndKeepsHistoricalCopy() = runBlocking {
        val harness = DeviceHarness(root)
        val historical = harness.seedHistorical()
        val historicalDigest = sha256(historical)

        val result = harness.change("kdx16b-device-new-passphrase")

        val success = result as KdbxCredentialChangeResult.Success
        assertEquals(harness.revision(), success.revision)
        assertTrue(harness.opensWith("kdx16b-device-new-passphrase"))
        assertFalse(harness.opensWith(DeviceHarness.OLD_PASSWORD))
        assertEquals(1, harness.entries("kdx16b-device-new-passphrase"))
        assertEquals(1, harness.replaceCalls)
        assertFalse(success.boundary.internalKeyFileCopyCreated)
        assertFalse(success.boundary.fallbackOpenMaterialPersisted)
        assertEquals(historicalDigest, sha256(historical))
        assertTrue(harness.opensFileWith(historical, DeviceHarness.OLD_PASSWORD))
        assertFalse(harness.opensFileWith(historical, "kdx16b-device-new-passphrase"))
        assertTrue(harness.danglingCandidates().isEmpty())
    }

    @Test
    fun externalRevisionConflictPreservesTheExternalSource() = runBlocking {
        val harness = DeviceHarness(root)
        val expected = harness.revision()
        val external = harness.encodeAlternateSource()
        harness.writeExternalSource(external)

        val result = harness.change(
            newPassword = "kdx16b-device-new-passphrase",
            expectedRevision = expected,
        )

        assertTrue(result is KdbxCredentialChangeResult.ConcurrentConflict)
        assertArrayEquals(external, harness.sourceBytes())
        assertEquals(0, harness.replaceCalls)
    }

    @Test
    fun postCommitFailureIsDurableAndRecoveryDoesNotRewriteTheSource() = runBlocking {
        val harness = DeviceHarness(root)
        val fault = KdbxCredentialFaultPlan(
            stage = KdbxCredentialStage.REPLACE,
            mode = KdbxCredentialFaultMode.FAIL,
            boundary = KdbxCredentialBoundary.AFTER,
        )

        val result = harness.change(
            newPassword = "kdx16b-device-new-passphrase",
            fault = fault,
        )

        assertTrue(result is KdbxCredentialChangeResult.PostCommitDurableRecoveryNeeded)
        assertTrue(harness.opensWith("kdx16b-device-new-passphrase"))
        assertEquals(1, harness.replaceCalls)

        val report = harness.recover()

        assertEquals(
            KdbxCredentialRecoveryDisposition.DURABLE,
            report.notices.single().disposition,
        )
        assertTrue(report.requiresNewCredentialReentry)
        assertEquals("recovery must not rewrite the source", 1, harness.replaceCalls)
        assertEquals(1, harness.projectionReplayCalls())
        assertEquals(1, harness.entries("kdx16b-device-new-passphrase"))
        assertTrue(harness.danglingCandidates().isEmpty())
    }

    private class DeviceHarness(root: File) {
        val rootDir = root
        val sourceFile = File(root, "source.kdbx")
        val cacheDir = File(root, "cache").also { it.mkdirs() }
        val historicalDir = File(root, "historical").also { it.mkdirs() }
        val ledger = DeviceLedger()
        val projection = DeviceProjection(ledger)
        val rollback = DeviceRollback()
        val sourceAdapter = DeviceSource(root, sourceFile, cacheDir)
        val oldCredentials = Credentials.from(EncryptedValue.fromString(OLD_PASSWORD))
        val replaceCalls: Int
            get() = sourceAdapter.replaceCalls

        init {
            writeSynced(sourceFile, createSource(OLD_PASSWORD))
        }

        fun revision(): KeePassSourceRevision = KeePassSourceSafety.revisionOf(sourceFile)

        fun sourceBytes(): ByteArray = sourceFile.readBytes()

        fun writeExternalSource(bytes: ByteArray) {
            writeSynced(sourceFile, bytes)
        }

        fun seedHistorical(): File =
            File(historicalDir, "historical-1.kdbx").also { writeSynced(it, sourceBytes()) }

        fun opensWith(password: String): Boolean = runCatching {
            decode(sourceBytes(), Credentials.from(EncryptedValue.fromString(password)))
        }.isSuccess

        fun opensFileWith(file: File, password: String): Boolean = runCatching {
            decode(file.readBytes(), Credentials.from(EncryptedValue.fromString(password)))
        }.isSuccess

        fun entries(password: String): Int = flattenEntries(
            decode(sourceBytes(), Credentials.from(EncryptedValue.fromString(password))).content.group
        ).size

        fun danglingCandidates(): List<File> =
            cacheDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("keepass-credential-") }
                .orEmpty()

        fun projectionReplayCalls(): Int = projection.replayCalls

        fun encodeAlternateSource(): ByteArray = createSource("kdx16b-device-external", "EXTERNAL")

        suspend fun change(
            newPassword: String,
            expectedRevision: KeePassSourceRevision = revision(),
            fault: takagi.ru.monica.keepass.KdbxCredentialFaultInjector =
                takagi.ru.monica.keepass.KdbxCredentialFaultInjector.None,
        ): KdbxCredentialChangeResult {
            val transactionId = UUID.randomUUID().toString()
            val request = KdbxCredentialChangeRequest(
                databaseId = DATABASE_ID,
                expectedBaseRevision = expectedRevision,
                newCredential = KdbxCredentialMaterial.of(newPassword, null),
                keyFileMode = KeePassKeyFileChangeMode.KEEP_CURRENT,
                transactionId = transactionId,
            )
            return KdbxCredentialChangeProtocol(faultInjector = fault).change(
                request,
                Gateway(request, sourceAdapter, ledger, projection, rollback, this),
            )
        }

        fun recover(): takagi.ru.monica.keepass.KdbxCredentialRecoveryReport = runBlocking {
            val executor = KdbxWriteRecoveryExecutor(
                ledger = ledger,
                projection = projection,
                rollback = rollback,
            )
            KdbxCredentialChangeRecovery(
                executor = executor,
                ledger = ledger,
                artifactCleaner = KdbxCredentialArtifactCleaner { transactionId ->
                    cacheDir.listFiles()
                        ?.filter {
                            it.isFile &&
                                it.name.startsWith("keepass-credential-$DATABASE_ID-") &&
                                it.name.contains(transactionId.replace("-", ""))
                        }
                        ?.count { it.delete() }
                        ?: 0
                },
            ).recover(DATABASE_ID, revision())
        }

        companion object {
            const val OLD_PASSWORD = "kdx16b-device-old-passphrase"
            const val DATABASE_ID = 1602L

            fun createSource(
                password: String,
                title: String = "KDX16B_DEVICE_ENTRY",
            ): ByteArray {
                val credentials = Credentials.from(EncryptedValue.fromString(password))
                val base = KeePassDatabase.Ver4x.create(
                    rootName = "Root",
                    meta = Meta(generator = "KDX16B", name = "KDX16B device fixture"),
                    credentials = credentials,
                )
                val salt = when (val kdf = base.header.kdfParameters) {
                    is KdfParameters.Aes -> kdf.seed
                    is KdfParameters.Argon2 -> kdf.salt
                }
                val fast = base.copy(
                    header = base.header.copy(
                        kdfParameters = KdfParameters.Aes(rounds = 100U, seed = salt),
                    ),
                )
                val entry = Entry(
                    uuid = UUID.nameUUIDFromBytes(title.toByteArray()),
                    fields = EntryFields.of(
                        "Title" to EntryValue.Plain(title),
                        "Password" to EntryValue.Plain("kdx16b-device-secret"),
                    ),
                )
                val withEntry = fast.copy(
                    content = fast.content.copy(
                        group = fast.content.group.copy(entries = listOf(entry)),
                    ),
                )
                return encode(withEntry)
            }

            fun encode(database: KeePassDatabase): ByteArray =
                ByteArrayOutputStream().use { output ->
                    database.encode(output, random = SecureRandom())
                    output.toByteArray()
                }

            fun decode(bytes: ByteArray, credentials: Credentials): KeePassDatabase =
                KeePassDatabase.decode(
                    ByteArrayInputStream(bytes),
                    credentials,
                    contentParser = KeePassCodecSupport.contentParser,
                    cipherProviders = KeePassCodecSupport.cipherProviders,
                )

            fun writeSynced(file: File, bytes: ByteArray) {
                file.parentFile?.mkdirs()
                FileOutputStream(file).use { output ->
                    output.write(bytes)
                    output.flush()
                    output.fd.sync()
                }
            }

            fun flattenEntries(
                group: app.keemobile.kotpass.models.Group,
            ): List<Entry> {
                val entries = group.entries.toMutableList()
                group.groups.forEach { child -> entries += flattenEntries(child) }
                return entries
            }
        }
    }

    private class Gateway(
        private val request: KdbxCredentialChangeRequest,
        private val sourceAdapter: DeviceSource,
        private val ledger: DeviceLedger,
        private val projection: DeviceProjection,
        private val rollback: DeviceRollback,
        private val harness: DeviceHarness,
    ) : KdbxCredentialChangeGateway {
        private var candidate: KeePassDatabase? = null

        override suspend fun prepare(
            request: KdbxCredentialChangeRequest,
        ): KdbxCredentialPrepareResult {
            val current = harness.revision()
            if (current != request.expectedBaseRevision) {
                return KdbxCredentialPrepareResult.Conflict(current)
            }
            val base = runCatching {
                DeviceHarness.decode(harness.sourceBytes(), harness.oldCredentials)
            }.getOrElse {
                return KdbxCredentialPrepareResult.Rejected("current-credential-rejected")
            }
            val prepared = KdbxCredentialPrepared(
                baseRevision = current,
                baseDatabase = base,
                baseCredentials = harness.oldCredentials,
            )
            sourceAdapter.prepared = prepared
            return KdbxCredentialPrepareResult.Ready(prepared)
        }

        override suspend fun commit(
            request: KdbxCredentialChangeRequest,
            prepared: KdbxCredentialPrepared,
            boundaryHook: KdbxWriteBoundaryHook,
        ): KdbxWriteCommit<Unit> {
            val newCredentials = request.newCredential.credentials()
            val updated = KeePassDatabaseCredentialEditor.replace(
                prepared.baseDatabase,
                newCredentials,
            )
            candidate = updated
            sourceAdapter.prepared = prepared
            val plan = KdbxMutationPlan(
                updatedDatabase = updated,
                result = Unit,
                projectionKind = KeePassWriteProjectionKind.DATABASE_METADATA,
                recoveryDescriptor = WriteRecoveryDescriptor.CredentialChange(
                    databaseId = request.databaseId,
                    keyFileMode = request.keyFileMode.name,
                    passwordPresent = true,
                    keyFilePresent = false,
                ),
                candidateVerifier = { _, artifact ->
                    val oldStillOpens = runCatching {
                        DeviceHarness.decode(artifact.file.readBytes(), prepared.baseCredentials)
                    }.isSuccess
                    check(!oldStillOpens) { "old-credential-still-opens-candidate" }
                },
            )
            return KdbxWriteTransaction(
                adapters = KdbxWriteAdapters(
                    source = sourceAdapter,
                    ledger = ledger,
                    projection = projection,
                    outbox = DeviceOutbox,
                ),
                locks = DeviceLocks,
            ).commit(
                request = KdbxWriteRequest(
                    databaseId = request.databaseId,
                    expectedBaseRevision = request.expectedBaseRevision,
                    transactionId = request.transactionId,
                    forceSyncWrite = true,
                    boundaryHook = boundaryHook,
                    artifactNamePrefix = request.artifactNamePrefix,
                ),
            ) { plan }
        }

        override suspend fun verifyDurable(
            request: KdbxCredentialChangeRequest,
            prepared: KdbxCredentialPrepared,
            durableRevision: KeePassSourceRevision,
        ): KdbxCredentialDurableVerification {
            val current = harness.revision()
            if (current != durableRevision) {
                return KdbxCredentialDurableVerification(current, false, false)
            }
            val bytes = harness.sourceBytes()
            val newCredentials = request.newCredential.credentials()
            val reopened = runCatching {
                DeviceHarness.decode(bytes, newCredentials)
            }.getOrNull()
            val oldRejected = runCatching {
                DeviceHarness.decode(bytes, prepared.baseCredentials)
            }.isFailure
            return KdbxCredentialDurableVerification(
                revision = durableRevision,
                newCredentialOpens = reopened != null &&
                    DeviceHarness.flattenEntries(reopened.content.group).size ==
                    DeviceHarness.flattenEntries(prepared.baseDatabase.content.group).size,
                oldCredentialRejected = oldRejected,
            )
        }

        override suspend fun finalize(
            request: KdbxCredentialChangeRequest,
            prepared: KdbxCredentialPrepared,
            durableRevision: KeePassSourceRevision,
        ): KdbxCredentialFinalization {
            val database = candidate ?: error("candidate missing")
            return KdbxCredentialFinalization(
                settings = KeePassDatabaseSettingsEditor.snapshot(
                    databaseId = request.databaseId,
                    database = database,
                    readOnly = false,
                ),
                retainedInternalKeyFile = false,
            )
        }

        override suspend fun currentRevision(
            request: KdbxCredentialChangeRequest,
        ): KeePassSourceRevision? = runCatching { harness.revision() }.getOrNull()

    }

    private class DeviceSource(
        private val root: File,
        private val sourceFile: File,
        private val cacheDir: File,
    ) : KdbxWriteSourcePort {
        var prepared: KdbxCredentialPrepared? = null
        var replaceCalls: Int = 0
            private set

        override suspend fun openSession(request: KdbxWriteRequest): KdbxLoadedSession {
            val base = prepared ?: error("prepared missing")
            return KdbxLoadedSession(
                database = LocalKeePassDatabase(
                    id = DeviceHarness.DATABASE_ID,
                    name = "KDX16B device",
                    filePath = sourceFile.path,
                    storageLocation = KeePassStorageLocation.INTERNAL,
                    sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
                ),
                credentials = base.baseCredentials,
                keePassDatabase = base.baseDatabase,
                sourceEtag = null,
                sourceLastModified = null,
                sourceRevision = KeePassSourceSafety.revisionOf(sourceFile),
            )
        }

        override suspend fun currentRevision(session: KdbxLoadedSession): KeePassSourceRevision =
            KeePassSourceSafety.revisionOf(sourceFile)

        override suspend fun <T> encodeCandidate(
            session: KdbxLoadedSession,
            request: KdbxWriteRequest,
            plan: KdbxMutationPlan<T>,
            spanCollector: TransactionSpanCollector,
        ): KdbxEncodedArtifact {
            val prefix = request.artifactNamePrefix ?: "keepass-encoded-"
            val file = File.createTempFile(prefix, ".kdbx", cacheDir)
            val bytes = DeviceHarness.encode(plan.updatedDatabase)
            DeviceHarness.writeSynced(file, bytes)
            return DeviceArtifact(file, KeePassSourceSafety.revisionOf(bytes))
        }

        override suspend fun <T> verifyCandidate(
            session: KdbxLoadedSession,
            request: KdbxWriteRequest,
            plan: KdbxMutationPlan<T>,
            artifact: KdbxEncodedArtifact,
            spanCollector: TransactionSpanCollector,
        ) {
            val decoded = DeviceHarness.decode(
                artifact.file.readBytes(),
                plan.updatedDatabase.credentials,
            )
            check(
                DeviceHarness.flattenEntries(decoded.content.group).size ==
                    DeviceHarness.flattenEntries(plan.updatedDatabase.content.group).size,
            )
        }

        override suspend fun <T> replaceCandidate(
            session: KdbxLoadedSession,
            request: KdbxWriteRequest,
            plan: KdbxMutationPlan<T>,
            artifact: KdbxEncodedArtifact,
            spanCollector: TransactionSpanCollector,
        ) {
            replaceCalls += 1
            val temp = File(root, "source-${request.transactionId}.tmp")
            DeviceHarness.writeSynced(temp, artifact.file.readBytes())
            Files.move(
                temp.toPath(),
                sourceFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        }

        override suspend fun triggerPrecomputation(
            session: KdbxLoadedSession,
            plan: KdbxMutationPlan<*>,
        ) = Unit

        override fun isRemoteSource(session: KdbxLoadedSession): Boolean = false

        override suspend fun beforeReplacement(databaseId: Long) {
            val base = prepared ?: return
            check(KeePassSourceSafety.revisionOf(sourceFile) == base.baseRevision)
        }

        override suspend fun afterCandidateVerification(databaseId: Long) = Unit

        override fun normalizeFailure(
            operation: String,
            databaseId: Long,
            error: Throwable,
        ): Throwable = error

        override fun invalidate(databaseId: Long) = Unit
    }

    private class DeviceArtifact(
        override val file: File,
        override val revision: KeePassSourceRevision,
    ) : KdbxEncodedArtifact {
        override val lease: CandidateEncodingLease? = null
        override var verificationReceipt: takagi.ru.monica.keepass.CandidateVerificationReceipt? = null

        override fun close() {
            runCatching { file.delete() }
        }
    }

    private class DeviceLedger : KdbxWriteLedgerPort, KdbxRecoveryLedgerPort {
        val records = LinkedHashMap<String, KdbxRecoveryRecord>()

        override suspend fun beginIntent(
            transactionId: String,
            databaseId: Long,
            baseRevision: KeePassSourceRevision,
            candidateRevision: KeePassSourceRevision,
            projectionKind: KeePassWriteProjectionKind,
            remotePayload: KeePassRemoteUploadPayload?,
            recoveryDescriptor: WriteRecoveryDescriptor?,
        ) {
            records[transactionId] = KdbxRecoveryRecord(
                transactionId = transactionId,
                databaseId = databaseId,
                baseRevision = baseRevision,
                candidateRevision = candidateRevision,
                projectionKind = projectionKind,
                commitState = KeePassWriteCommitState.INTENT,
                projectionState = KeePassProjectionState.PENDING,
                content = null,
                idempotencyKey = "device:$transactionId",
                descriptor = recoveryDescriptor,
            )
        }

        override suspend fun markCandidateDurable(transactionId: String) {
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(commitState = KeePassWriteCommitState.DURABLE)
            }
        }

        override suspend fun recoverAfterFailure(
            transactionId: String,
            currentRevision: KeePassSourceRevision,
            baseRevision: KeePassSourceRevision,
            candidateRevision: KeePassSourceRevision,
        ): KdbxRecoveryResolution = when (
            KeePassWriteRecoveryDecision.decide(currentRevision, baseRevision, candidateRevision)
        ) {
            KeePassWriteRecoveryDecision.ABORT_BASE -> {
                markAborted(transactionId)
                KdbxRecoveryResolution.ABORTED
            }
            KeePassWriteRecoveryDecision.REPLAY_CANDIDATE -> KdbxRecoveryResolution.DURABLE
            KeePassWriteRecoveryDecision.CONFLICT_UNKNOWN -> {
                markConflict(transactionId, currentRevision)
                KdbxRecoveryResolution.CONFLICT
            }
        }

        override suspend fun recoverable(databaseId: Long): List<KdbxRecoveryRecord> =
            records.values.filter { it.databaseId == databaseId }

        override suspend fun get(transactionId: String): KdbxRecoveryRecord? = records[transactionId]

        override suspend fun markDurable(transactionId: String) = markCandidateDurable(transactionId)

        override suspend fun markProjectionApplied(transactionId: String) {
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(projectionState = KeePassProjectionState.APPLIED)
            }
        }

        override suspend fun markAborted(transactionId: String) {
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(
                    commitState = KeePassWriteCommitState.ABORTED,
                    projectionState = KeePassProjectionState.ABORTED,
                )
            }
        }

        override suspend fun markConflict(
            transactionId: String,
            currentRevision: KeePassSourceRevision,
        ) {
            records.computeIfPresent(transactionId) { _, record ->
                record.copy(
                    commitState = KeePassWriteCommitState.CONFLICT,
                    projectionState = KeePassProjectionState.CONFLICT,
                )
            }
        }
    }

    private class DeviceProjection(
        private val ledger: DeviceLedger,
    ) : KdbxWriteProjectionPort, KdbxRecoveryProjectionPort {
        var replayCalls: Int = 0
            private set

        override suspend fun apply(
            transactionId: String,
            session: KdbxLoadedSession,
            plan: KdbxMutationPlan<*>,
        ) {
            ledger.markProjectionApplied(transactionId)
        }

        override suspend fun replay(request: KdbxProjectionReplayRequest) {
            replayCalls += 1
        }
    }

    private class DeviceRollback : KdbxRecoveryRollbackPort {
        override suspend fun discard(record: KdbxRecoveryRecord) = Unit
    }

    private object DeviceOutbox : KdbxWriteOutboxPort {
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

    private object DeviceLocks : KdbxWriteLocks {
        override suspend fun <T> withDatabaseLock(
            databaseId: Long,
            block: suspend () -> T,
        ): T = block()
    }

    private fun sha256(file: File): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
