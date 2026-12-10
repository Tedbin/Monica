package takagi.ru.monica.keepass.kdx16

import app.keemobile.kotpass.database.CandidateEncodingLease
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import kotlinx.coroutines.runBlocking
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
import takagi.ru.monica.keepass.KdbxCredentialFaultInjector
import takagi.ru.monica.keepass.KdbxCredentialFinalization
import takagi.ru.monica.keepass.KdbxCredentialLockGate
import takagi.ru.monica.keepass.KdbxCredentialMaterial
import takagi.ru.monica.keepass.KdbxCredentialPrepareResult
import takagi.ru.monica.keepass.KdbxCredentialPrepared
import takagi.ru.monica.keepass.KdbxCredentialRecoveryReport
import takagi.ru.monica.keepass.KdbxEncodedArtifact
import takagi.ru.monica.keepass.KdbxLoadedSession
import takagi.ru.monica.keepass.KdbxMutationPlan
import takagi.ru.monica.keepass.KdbxProjectionReplayRequest
import takagi.ru.monica.keepass.KdbxRecoveryLedgerPort
import takagi.ru.monica.keepass.KdbxRecoveryProjectionPort
import takagi.ru.monica.keepass.KdbxRecoveryRecord
import takagi.ru.monica.keepass.KdbxRecoveryResolution
import takagi.ru.monica.keepass.KdbxRecoveryRollbackPort
import takagi.ru.monica.keepass.KdbxRecoveryState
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
 * KDX-16-B file-backed harness.
 *
 * It uses the production [KdbxWriteTransaction] and
 * [KdbxCredentialChangeProtocol] with a real KDBX file, real encode/decode and
 * a real atomic source replacement. Only the non-secret ledger/projection
 * adapters are test doubles, mirroring the KDX-16-A fixtures.
 */
internal class Kdx16CredentialHarness(
    root: File,
    sourceBytes: ByteArray,
    val baseMaterial: KdbxCredentialMaterial,
    val databaseId: Long = Kdx16Fixture.DATABASE_ID,
) {
    val rootDir: File = root.also { it.mkdirs() }
    val sourceFile = File(rootDir, "source.kdbx")
    val cacheDir = File(rootDir, "cache").also { it.mkdirs() }
    val historicalDir = File(rootDir, "historical").also { it.mkdirs() }
    val fallbackDir = File(rootDir, "fallback").also { it.mkdirs() }

    private val ledger = HarnessLedger()
    private val projection = HarnessProjection(ledger)
    private val rollback = HarnessRollback()
    private val sourceAdapter = HarnessSource()
    private val cleaner = KdbxCredentialArtifactCleaner { transactionId ->
        danglingCandidates(transactionId).count { runCatching { it.delete() }.getOrDefault(false) }
    }

    var replaceCalls: Int = 0
        private set
    var encodeCalls: Int = 0
        private set
    var finalizeCalls: Int = 0
        private set
    var finalizedPasswordPresent: Boolean? = null
        private set
    var finalizedKeyFileMode: KeePassKeyFileChangeMode? = null
        private set
    var protocol: KdbxCredentialChangeProtocol? = null
        private set
    var failFinalize: Boolean = false
    var failVerifyDurable: Boolean = false

    init {
        writeSynced(sourceFile, sourceBytes)
    }

    fun revision(): KeePassSourceRevision = KeePassSourceSafety.revisionOf(sourceFile)

    fun sourceBytes(): ByteArray = sourceFile.readBytes()

    fun writeExternalSource(bytes: ByteArray) {
        writeSynced(sourceFile, bytes)
    }

    fun seedHistorical(bytes: ByteArray, index: Int = 1): File =
        File(historicalDir, "historical-$index.kdbx").also { writeSynced(it, bytes) }

    fun historicalFiles(): List<File> = historicalDir.listFiles()?.sortedBy { it.name }.orEmpty()

    fun danglingCandidates(transactionId: String): List<File> {
        val prefix = credentialArtifactPrefix(transactionId)
        return cacheDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith(prefix) }
            .orEmpty()
    }

    fun createOrphanCandidate(transactionId: String): File =
        File(cacheDir, "${credentialArtifactPrefix(transactionId)}orphan.kdbx").also {
            it.writeBytes(byteArrayOf(1, 2, 3))
        }

    private fun credentialArtifactPrefix(transactionId: String): String =
        "keepass-credential-$databaseId-${transactionId.replace("-", "")}-"

    fun deleteFallbackFilesRecursively() {
        fallbackDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    fun request(
        newMaterial: KdbxCredentialMaterial,
        keyFileMode: KeePassKeyFileChangeMode = KeePassKeyFileChangeMode.KEEP_CURRENT,
        expectedRevision: KeePassSourceRevision = revision(),
        transactionId: String = "tx-kdx16b",
        readOnly: Boolean = false,
        replacementKeyFileUri: String? = null,
        replacementKeyFileName: String? = null,
        replacementKeyFileFingerprint: String? = null,
    ): KdbxCredentialChangeRequest = KdbxCredentialChangeRequest(
        databaseId = databaseId,
        expectedBaseRevision = expectedRevision,
        newCredential = newMaterial,
        keyFileMode = keyFileMode,
        replacementKeyFileUri = replacementKeyFileUri,
        replacementKeyFileName = replacementKeyFileName,
        replacementKeyFileFingerprint = replacementKeyFileFingerprint,
        transactionId = transactionId,
        readOnly = readOnly,
    )

    suspend fun change(
        request: KdbxCredentialChangeRequest,
        fault: KdbxCredentialFaultInjector = KdbxCredentialFaultInjector.None,
        locked: Boolean = false,
    ): KdbxCredentialChangeResult {
        val protocol = KdbxCredentialChangeProtocol(
            faultInjector = fault,
            lockGate = if (locked) KdbxCredentialLockGate { true } else KdbxCredentialLockGate.Unlocked,
        )
        this.protocol = protocol
        return protocol.change(request, Gateway())
    }

    fun outcome(transactionId: String): KdbxCredentialChangeResult? =
        protocol?.outcome(transactionId)

    fun recover(): KdbxCredentialRecoveryReport = runBlocking {
        val executor = KdbxWriteRecoveryExecutor(
            ledger = ledger,
            projection = projection,
            rollback = rollback,
            sourceRestore = null,
        )
        KdbxCredentialChangeRecovery(
            executor = executor,
            ledger = ledger,
            artifactCleaner = cleaner,
        ).recover(databaseId, revision())
    }

    fun record(transactionId: String): KdbxRecoveryRecord? = ledger.records[transactionId]

    fun projectionApplyCalls(): Int = projection.applyCalls

    fun projectionReplayCalls(): Int = projection.replayCalls

    fun rollbackCalls(): Int = rollback.count

    fun opensWith(material: KdbxCredentialMaterial): Boolean = runCatching {
        decode(sourceBytes(), material.credentials())
    }.isSuccess

    fun opensFileWith(file: File, material: KdbxCredentialMaterial): Boolean = runCatching {
        decode(file.readBytes(), material.credentials())
    }.isSuccess

    fun entryCount(): Int = entryTitlesWith(baseMaterial).size

    fun entryTitlesWith(material: KdbxCredentialMaterial): List<String> = flattenEntries(
        decode(sourceBytes(), material.credentials()).content.group
    ).map { it.fields["Title"]?.content.orEmpty() }.sorted()

    fun entryTitles(): List<String> = entryTitlesWith(baseMaterial)

    private inner class Gateway : KdbxCredentialChangeGateway {
        private var candidateDatabase: KeePassDatabase? = null

        override suspend fun prepare(
            request: KdbxCredentialChangeRequest,
        ): KdbxCredentialPrepareResult {
            val current = revision()
            if (current != request.expectedBaseRevision) {
                return KdbxCredentialPrepareResult.Conflict(current)
            }
            val decoded = runCatching {
                decode(sourceBytes(), baseMaterial.credentials())
            }.getOrElse {
                return KdbxCredentialPrepareResult.Rejected("current-credential-rejected")
            }
            return KdbxCredentialPrepareResult.Ready(
                KdbxCredentialPrepared(
                    baseRevision = request.expectedBaseRevision,
                    baseDatabase = decoded,
                    baseCredentials = baseMaterial.credentials(),
                )
            )
        }

        override suspend fun commit(
            request: KdbxCredentialChangeRequest,
            prepared: KdbxCredentialPrepared,
            boundaryHook: KdbxWriteBoundaryHook,
        ): KdbxWriteCommit<Unit> {
            val newCredentials = request.newCredential.credentials()
            val sameCredential = prepared.sameCredentialAs(newCredentials)
            val updated = KeePassDatabaseCredentialEditor.replace(
                database = prepared.baseDatabase,
                credentials = newCredentials,
            )
            candidateDatabase = updated
            sourceAdapter.prepared = prepared
            val plan = KdbxMutationPlan(
                updatedDatabase = updated,
                result = Unit,
                projectionKind = KeePassWriteProjectionKind.DATABASE_METADATA,
                recoveryDescriptor = WriteRecoveryDescriptor.CredentialChange(
                    databaseId = request.databaseId,
                    keyFileMode = request.keyFileMode.name,
                    passwordPresent = request.newCredential.hasPassword,
                    keyFilePresent = request.newCredential.hasKeyFile,
                ),
                candidateVerifier = { _, artifact ->
                    if (!sameCredential) {
                        val oldStillOpens = runCatching {
                            decode(artifact.file.readBytes(), prepared.baseCredentials)
                        }.isSuccess
                        check(!oldStillOpens) { "old-credential-still-opens-candidate" }
                    }
                },
            )
            val transaction = KdbxWriteTransaction(
                adapters = KdbxWriteAdapters(
                    source = sourceAdapter,
                    ledger = ledger,
                    projection = projection,
                    outbox = NoOutbox,
                ),
                locks = NoLocks,
            )
            return transaction.commit(
                request = KdbxWriteRequest(
                    databaseId = request.databaseId,
                    expectedBaseRevision = request.expectedBaseRevision,
                    transactionId = request.transactionId,
                    forceSyncWrite = true,
                    boundaryHook = boundaryHook,
                    artifactNamePrefix = request.artifactNamePrefix,
                ),
            ) { session ->
                check(session.expectedBaseRevision == prepared.baseRevision) {
                    "base-revision-changed-before-candidate"
                }
                plan
            }
        }

        override suspend fun verifyDurable(
            request: KdbxCredentialChangeRequest,
            prepared: KdbxCredentialPrepared,
            durableRevision: KeePassSourceRevision,
        ): KdbxCredentialDurableVerification {
            if (failVerifyDurable) {
                throw IllegalStateException("kdx16b-verify-durable-failure")
            }
            val current = revision()
            if (current != durableRevision) {
                return KdbxCredentialDurableVerification(current, false, false)
            }
            val bytes = sourceBytes()
            val newCredentials = request.newCredential.credentials()
            val reopened = runCatching { decode(bytes, newCredentials) }.getOrNull()
            val oldRejected = prepared.sameCredentialAs(newCredentials) ||
                runCatching { decode(bytes, prepared.baseCredentials) }.isFailure
            val expectedCount = flattenEntries(prepared.baseDatabase.content.group).size
            val actualCount = reopened?.let { flattenEntries(it.content.group).size }
            return KdbxCredentialDurableVerification(
                revision = durableRevision,
                newCredentialOpens = reopened != null && actualCount == expectedCount,
                oldCredentialRejected = oldRejected,
            )
        }

        override suspend fun finalize(
            request: KdbxCredentialChangeRequest,
            prepared: KdbxCredentialPrepared,
            durableRevision: KeePassSourceRevision,
        ): KdbxCredentialFinalization {
            finalizeCalls += 1
            if (failFinalize) {
                throw IllegalStateException("kdx16b-finalize-failure")
            }
            finalizedPasswordPresent = request.newCredential.hasPassword
            finalizedKeyFileMode = request.keyFileMode
            val candidate = candidateDatabase
                ?: throw IllegalStateException("candidate database missing")
            return KdbxCredentialFinalization(
                settings = KeePassDatabaseSettingsEditor.snapshot(
                    databaseId = request.databaseId,
                    database = candidate,
                    readOnly = false,
                ),
                retainedInternalKeyFile = false,
            )
        }

        override suspend fun currentRevision(
            request: KdbxCredentialChangeRequest,
        ): KeePassSourceRevision? = runCatching { revision() }.getOrNull()
    }

    private inner class HarnessSource : KdbxWriteSourcePort {
        var prepared: KdbxCredentialPrepared? = null

        override suspend fun openSession(request: KdbxWriteRequest): KdbxLoadedSession {
            val base = prepared ?: error("prepared session missing")
            return session(base.baseDatabase, base.baseCredentials, revision())
        }

        override suspend fun currentRevision(session: KdbxLoadedSession): KeePassSourceRevision =
            revision()

        override suspend fun <T> encodeCandidate(
            session: KdbxLoadedSession,
            request: KdbxWriteRequest,
            plan: KdbxMutationPlan<T>,
            spanCollector: TransactionSpanCollector,
        ): KdbxEncodedArtifact {
            encodeCalls += 1
            val prefix = request.artifactNamePrefix ?: "keepass-encoded-"
            val file = File.createTempFile(prefix, ".kdbx", cacheDir)
            val bytes = encode(plan.updatedDatabase)
            writeSynced(file, bytes)
            return HarnessArtifact(file, KeePassSourceSafety.revisionOf(bytes))
        }

        override suspend fun <T> verifyCandidate(
            session: KdbxLoadedSession,
            request: KdbxWriteRequest,
            plan: KdbxMutationPlan<T>,
            artifact: KdbxEncodedArtifact,
            spanCollector: TransactionSpanCollector,
        ) {
            val decoded = decode(artifact.file.readBytes(), plan.updatedDatabase.credentials)
            val expectedTitles = flattenEntries(plan.updatedDatabase.content.group)
                .map { it.fields["Title"]?.content.orEmpty() }
                .sorted()
            val actualTitles = flattenEntries(decoded.content.group)
                .map { it.fields["Title"]?.content.orEmpty() }
                .sorted()
            check(actualTitles == expectedTitles) { "candidate-content-mismatch" }
        }

        override suspend fun <T> replaceCandidate(
            session: KdbxLoadedSession,
            request: KdbxWriteRequest,
            plan: KdbxMutationPlan<T>,
            artifact: KdbxEncodedArtifact,
            spanCollector: TransactionSpanCollector,
        ) {
            replaceCalls += 1
            val temp = File(rootDir, "source-${request.transactionId}.tmp")
            writeSynced(temp, artifact.file.readBytes())
            Files.move(
                temp.toPath(),
                sourceFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            check(revision() == artifact.revision) { "replacement-revision-mismatch" }
        }

        override suspend fun triggerPrecomputation(
            session: KdbxLoadedSession,
            plan: KdbxMutationPlan<*>,
        ) = Unit

        override fun isRemoteSource(session: KdbxLoadedSession): Boolean = false

        override suspend fun beforeReplacement(databaseId: Long) {
            val prepared = prepared ?: return
            check(revision() == prepared.baseRevision) { "source-changed-before-replacement" }
        }

        override suspend fun afterCandidateVerification(databaseId: Long) = Unit

        override fun normalizeFailure(
            operation: String,
            databaseId: Long,
            error: Throwable,
        ): Throwable = error

        override fun invalidate(databaseId: Long) = Unit
    }

    private class HarnessArtifact(
        override val file: File,
        override val revision: KeePassSourceRevision,
    ) : KdbxEncodedArtifact {
        override val lease: CandidateEncodingLease? = null
        override var verificationReceipt: takagi.ru.monica.keepass.CandidateVerificationReceipt? = null

        override fun close() {
            runCatching { file.delete() }
        }
    }

    private class HarnessLedger : KdbxWriteLedgerPort, KdbxRecoveryLedgerPort {
        val records = LinkedHashMap<String, KdbxRecoveryRecord>()
        private val descriptors = HashMap<String, WriteRecoveryDescriptor?>()

        override suspend fun beginIntent(
            transactionId: String,
            databaseId: Long,
            baseRevision: KeePassSourceRevision,
            candidateRevision: KeePassSourceRevision,
            projectionKind: KeePassWriteProjectionKind,
            remotePayload: KeePassRemoteUploadPayload?,
            recoveryDescriptor: WriteRecoveryDescriptor?,
        ) {
            descriptors[transactionId] = recoveryDescriptor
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
                content = null,
                idempotencyKey = "kdx16b:$transactionId",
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
            KeePassWriteRecoveryDecision.decide(
                currentRevision = currentRevision,
                baseRevision = baseRevision,
                candidateRevision = candidateRevision,
            )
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
            records.values.filter { record ->
                record.databaseId == databaseId &&
                    (record.commitState == KeePassWriteCommitState.INTENT ||
                        record.projectionState == KeePassProjectionState.PENDING)
            }

        override suspend fun get(transactionId: String): KdbxRecoveryRecord? = records[transactionId]

        override suspend fun markDurable(transactionId: String) = markCandidateDurable(transactionId)

        override suspend fun markProjectionApplied(transactionId: String) {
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

    private class HarnessProjection(
        private val ledger: HarnessLedger,
    ) : KdbxWriteProjectionPort, KdbxRecoveryProjectionPort {
        var applyCalls: Int = 0
            private set
        var replayCalls: Int = 0
            private set

        override suspend fun apply(
            transactionId: String,
            session: KdbxLoadedSession,
            plan: KdbxMutationPlan<*>,
        ) {
            applyCalls += 1
            ledger.markProjectionApplied(transactionId)
        }

        override suspend fun replay(request: KdbxProjectionReplayRequest) {
            replayCalls += 1
        }
    }

    private class HarnessRollback : KdbxRecoveryRollbackPort {
        var count: Int = 0
            private set

        override suspend fun discard(record: KdbxRecoveryRecord) {
            count += 1
        }
    }

    private object NoOutbox : KdbxWriteOutboxPort {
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

    private object NoLocks : KdbxWriteLocks {
        override suspend fun <T> withDatabaseLock(
            databaseId: Long,
            block: suspend () -> T,
        ): T = block()
    }

    private fun session(
        database: KeePassDatabase,
        credentials: Credentials,
        revision: KeePassSourceRevision,
    ): KdbxLoadedSession = KdbxLoadedSession(
        database = LocalKeePassDatabase(
            id = databaseId,
            name = "KDX-16-B fixture",
            filePath = sourceFile.path,
            storageLocation = KeePassStorageLocation.INTERNAL,
            sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
        ),
        credentials = credentials,
        keePassDatabase = database,
        sourceEtag = null,
        sourceLastModified = null,
        sourceRevision = revision,
    )

    companion object {
        fun decode(bytes: ByteArray, credentials: Credentials): KeePassDatabase =
            KeePassDatabase.decode(
                ByteArrayInputStream(bytes),
                credentials,
                contentParser = KeePassCodecSupport.contentParser,
                cipherProviders = KeePassCodecSupport.cipherProviders,
            )

        fun encode(database: KeePassDatabase): ByteArray =
            ByteArrayOutputStream().use { output ->
                database.encode(output, random = SecureRandom())
                output.toByteArray()
            }

        fun writeSynced(file: File, bytes: ByteArray) {
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
        }

        fun flattenEntries(group: app.keemobile.kotpass.models.Group): List<app.keemobile.kotpass.models.Entry> {
            val entries = group.entries.toMutableList()
            group.groups.forEach { child -> entries += flattenEntries(child) }
            return entries
        }
    }
}
