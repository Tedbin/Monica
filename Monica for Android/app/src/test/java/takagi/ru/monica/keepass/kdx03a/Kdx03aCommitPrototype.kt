package takagi.ru.monica.keepass.kdx03a

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import app.keemobile.kotpass.models.TimeData
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.Properties
import java.util.UUID
import kotlinx.coroutines.CancellationException
import takagi.ru.monica.keepass.KeePassSourceRevision
import takagi.ru.monica.keepass.KeePassWriteRecoveryDecision
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * KDX-03-A test-only commit prototype.
 *
 * It uses the real KDBX codec and real file replacement, but its ledger and
 * projection are deliberately small test-only stores. It is not a production
 * write implementation and must not be wired into repositories or UI.
 *
 * The commit point is the successful atomic replacement of [sourcePath] by a
 * fully fsynced candidate. Failures before that point must leave the source
 * revision unchanged. Failures after that point must retain the candidate
 * revision and recovery materials until an explicit recovery decision.
 */
internal class Kdx03aCommitPrototype(
    private val rootDir: Path,
    private val credentials: Credentials = Credentials.from(
        EncryptedValue.fromString(FIXTURE_PASSWORD),
    ),
) {
    private val sourcePath = rootDir.resolve(SOURCE_FILE)
    private val candidatesDir = rootDir.resolve(CANDIDATES_DIR)
    private val recoveryDir = rootDir.resolve(RECOVERY_DIR)
    private val ledgerPath = rootDir.resolve(LEDGER_FILE)
    private val projectionPath = rootDir.resolve(PROJECTION_FILE)

    private var locked = false
    private var lockGeneration = 0L

    init {
        Files.createDirectories(rootDir)
        Files.createDirectories(candidatesDir)
        Files.createDirectories(recoveryDir)
    }

    fun initializeFromFixture(bytes: ByteArray) {
        writeSynced(sourcePath, bytes)
        deleteIfExists(ledgerPath)
        deleteIfExists(projectionPath)
        deleteTree(candidatesDir)
        deleteTree(recoveryDir)
        Files.createDirectories(candidatesDir)
        Files.createDirectories(recoveryDir)
        locked = false
        lockGeneration = 0L
    }

    fun lock() {
        synchronized(this) {
            locked = true
            lockGeneration += 1L
        }
    }

    fun lockGeneration(): Long = synchronized(this) { lockGeneration }

    fun isLocked(): Boolean = synchronized(this) { locked }

    fun commit(request: Kdx03aWriteRequest): Kdx03aCommitResult = synchronized(this) {
        if (locked) {
            return@synchronized Kdx03aCommitResult.Locked(
                transactionId = request.transactionId,
                stage = Kdx03aStage.PREPARE,
                sourceRevision = sourceRevisionOrNull()?.sha256,
            )
        }

        var sourceCommitted = false
        var projectionApplied = false
        var ledger: Kdx03aLedger? = null
        var stage = Kdx03aStage.PREPARE

        try {
            injectFault(request.fault, stage, Kdx03aFaultBoundary.BEFORE, sourceCommitted)

            val sourceBytes = Files.readAllBytes(sourcePath)
            val baseRevision = revisionOf(sourceBytes)
            val database = decodeDatabase(sourceBytes)
            val existing = findEntry(database, request.entryUuid)
                ?: findEntryByTitle(database, request.marker)
            if (existing != null) {
                if (entryTitle(existing) != request.marker) {
                    return@synchronized Kdx03aCommitResult.Conflict(
                        transactionId = request.transactionId,
                        expected = request.marker,
                        actual = entryTitle(existing),
                    )
                }
                applyProjection(request.entryUuid, request.marker)
                return@synchronized Kdx03aCommitResult.AlreadyCommitted(
                    transactionId = request.transactionId,
                    revision = baseRevision.sha256,
                )
            }

            ledger = Kdx03aLedger(
                transactionId = request.transactionId,
                entryUuid = request.entryUuid,
                baseRevision = baseRevision,
                candidateRevision = null,
                state = Kdx03aLedgerState.PREPARED,
                candidateFile = null,
                recoveryFile = null,
                sourceTempFile = null,
            )
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03aFaultBoundary.AFTER, sourceCommitted)

            stage = Kdx03aStage.CANDIDATE_CREATE
            injectFault(request.fault, stage, Kdx03aFaultBoundary.BEFORE, sourceCommitted)
            val candidateBytes = encodeCandidate(database, request)
            val candidateRevision = revisionOf(candidateBytes)
            val candidatePath = candidatePath(request.transactionId)
            val candidateTemp = candidatePath.resolveSibling("${candidatePath.fileName}.tmp")
            writeSynced(candidateTemp, candidateBytes)
            moveAtomic(candidateTemp, candidatePath)
            ledger = ledger.copy(
                candidateRevision = candidateRevision,
                state = Kdx03aLedgerState.CANDIDATE_READY,
                candidateFile = relative(candidatePath),
            )
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03aFaultBoundary.AFTER, sourceCommitted)

            stage = Kdx03aStage.CANDIDATE_VERIFY
            injectFault(request.fault, stage, Kdx03aFaultBoundary.BEFORE, sourceCommitted)
            verifyCandidate(candidatePath, request)
            ledger = ledger.copy(state = Kdx03aLedgerState.VERIFIED)
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03aFaultBoundary.AFTER, sourceCommitted)

            stage = Kdx03aStage.INTENT
            injectFault(request.fault, stage, Kdx03aFaultBoundary.BEFORE, sourceCommitted)
            val recoveryPath = recoveryPath(request.transactionId)
            writeSynced(recoveryPath, sourceBytes)
            requireRevision(recoveryPath, baseRevision)
            ledger = ledger.copy(
                state = Kdx03aLedgerState.INTENT,
                recoveryFile = relative(recoveryPath),
            )
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03aFaultBoundary.AFTER, sourceCommitted)

            stage = Kdx03aStage.SOURCE_PERSIST
            injectFault(request.fault, stage, Kdx03aFaultBoundary.BEFORE, sourceCommitted)
            val sourceTemp = candidatesDir.resolve("source-${request.transactionId}.tmp")
            ledger = ledger.copy(sourceTempFile = relative(sourceTemp))
            writeLedger(ledger)
            writeSynced(sourceTemp, candidateBytes)
            moveAtomic(sourceTemp, sourcePath)
            sourceCommitted = true
            val persistedRevision = revisionOf(Files.readAllBytes(sourcePath))
            check(persistedRevision == candidateRevision) {
                "source revision did not match the candidate after replacement"
            }
            injectFault(request.fault, stage, Kdx03aFaultBoundary.AFTER, sourceCommitted)

            ledger = ledger.copy(
                state = Kdx03aLedgerState.DURABLE,
                sourceTempFile = null,
            )
            writeLedger(ledger)

            stage = Kdx03aStage.PROJECTION
            injectFault(request.fault, stage, Kdx03aFaultBoundary.BEFORE, sourceCommitted)
            applyProjectionFromSource(request.entryUuid)
            projectionApplied = true
            ledger = ledger.copy(state = Kdx03aLedgerState.APPLIED)
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03aFaultBoundary.AFTER, sourceCommitted)

            cleanupAfterSuccessfulCommit(ledger)
            Kdx03aCommitResult.Committed(
                transactionId = request.transactionId,
                revision = candidateRevision,
                projectionApplied = true,
            )
        } catch (signal: Kdx03aLockSignal) {
            if (projectionApplied) {
                Kdx03aCommitResult.Committed(
                    transactionId = request.transactionId,
                    revision = sourceRevisionOrNull() ?: ledger?.baseRevision ?: EMPTY_REVISION,
                    projectionApplied = true,
                    locked = true,
                )
            } else if (sourceCommitted) {
                durableNeedsRecovery(
                    request = request,
                    ledger = ledger,
                    stage = signal.stage,
                    locked = true,
                )
            } else {
                abortBeforeCommit(ledger)
                Kdx03aCommitResult.Locked(
                    transactionId = request.transactionId,
                    stage = signal.stage,
                    sourceRevision = sourceRevisionOrNull()?.sha256,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (death: Kdx03aSimulatedProcessDeath) {
            throw death
        } catch (error: Throwable) {
            if (projectionApplied) {
                Kdx03aCommitResult.Committed(
                    transactionId = request.transactionId,
                    revision = sourceRevisionOrNull() ?: ledger?.baseRevision ?: EMPTY_REVISION,
                    projectionApplied = true,
                )
            } else if (sourceCommitted) {
                durableNeedsRecovery(
                    request = request,
                    ledger = ledger,
                    stage = stage,
                    locked = false,
                )
            } else {
                abortBeforeCommit(ledger)
                Kdx03aCommitResult.Aborted(
                    transactionId = request.transactionId,
                    stage = stage,
                    reason = error.message ?: error.javaClass.simpleName,
                )
            }
        }
    }

    /**
     * Replays only the derived projection or classifies the source revision.
     * This method never replaces the source file.
     */
    fun recover(): Kdx03aRecoveryResult = synchronized(this) {
        val ledger = readLedger() ?: return@synchronized Kdx03aRecoveryResult.NoRecovery
        when (ledger.state) {
            Kdx03aLedgerState.APPLIED -> {
                if (!locked) cleanupAfterSuccessfulCommit(ledger)
                return@synchronized Kdx03aRecoveryResult.AlreadyApplied(
                    transactionId = ledger.transactionId,
                    revision = ledger.candidateRevision ?: ledger.baseRevision,
                    cleaned = !locked,
                )
            }
            Kdx03aLedgerState.ABORTED -> {
                cleanupAfterAbort(ledger)
                return@synchronized Kdx03aRecoveryResult.Aborted(
                    transactionId = ledger.transactionId,
                    revision = ledger.baseRevision,
                )
            }
            Kdx03aLedgerState.CONFLICT -> {
                return@synchronized Kdx03aRecoveryResult.Conflict(
                    transactionId = ledger.transactionId,
                    expected = ledger.candidateRevision ?: ledger.baseRevision,
                    actual = sourceRevisionOrNull() ?: EMPTY_REVISION,
                    retained = true,
                )
            }
            Kdx03aLedgerState.RESTORED -> {
                return@synchronized Kdx03aRecoveryResult.Aborted(
                    transactionId = ledger.transactionId,
                    revision = ledger.baseRevision,
                )
            }
            Kdx03aLedgerState.PREPARED,
            Kdx03aLedgerState.CANDIDATE_READY,
            Kdx03aLedgerState.VERIFIED,
            Kdx03aLedgerState.INTENT,
            Kdx03aLedgerState.DURABLE,
            -> recoverPending(ledger)
        }
    }

    /**
     * Explicit source restoration. It is separate from projection replay and
     * is never invoked automatically by [recover].
     */
    fun restoreRecoveryCopy(
        transactionId: String,
        authorized: Boolean,
    ): Kdx03aSourceRestoreResult = synchronized(this) {
        if (!authorized) {
            return@synchronized Kdx03aSourceRestoreResult.PermissionDenied
        }
        if (locked) {
            return@synchronized Kdx03aSourceRestoreResult.Locked
        }
        val ledger = readLedger()
            ?: return@synchronized Kdx03aSourceRestoreResult.MissingRecovery
        if (ledger.transactionId != transactionId) {
            return@synchronized Kdx03aSourceRestoreResult.MissingRecovery
        }
        val recoveryFile = ledger.recoveryFile
            ?: return@synchronized Kdx03aSourceRestoreResult.MissingRecovery
        val recoveryPath = rootDir.resolve(recoveryFile)
        if (!Files.isRegularFile(recoveryPath)) {
            return@synchronized Kdx03aSourceRestoreResult.MissingRecovery
        }
        val recoveryBytes = Files.readAllBytes(recoveryPath)
        if (revisionOf(recoveryBytes) != ledger.baseRevision) {
            return@synchronized Kdx03aSourceRestoreResult.CorruptRecovery
        }
        val restoreTemp = candidatesDir.resolve("restore-${ledger.transactionId}.tmp")
        writeSynced(restoreTemp, recoveryBytes)
        moveAtomic(restoreTemp, sourcePath)
        writeLedger(ledger.copy(state = Kdx03aLedgerState.RESTORED))
        Kdx03aSourceRestoreResult.Restored(
            transactionId = transactionId,
            revision = ledger.baseRevision,
        )
    }

    fun sourceRevision(): KeePassSourceRevision = revisionOf(Files.readAllBytes(sourcePath))

    fun readSourceEntries(): List<Kdx03aEntryView> =
        flattenEntries(decodeDatabase(Files.readAllBytes(sourcePath)).content.group)
            .map { it.toView() }

    fun projectionEntries(): Map<String, String> = readProjection()

    fun rootForTest(): Path = rootDir

    fun storageSnapshot(markers: List<String>): List<Kdx03aStorageEntry> {
        if (!Files.exists(rootDir)) return emptyList()
        return Files.walk(rootDir).use { stream ->
            stream.filter(Files::isRegularFile)
                .map { path ->
                    val bytes = Files.readAllBytes(path)
                    Kdx03aStorageEntry(
                        relativePath = relative(path),
                        sizeBytes = bytes.size.toLong(),
                        sha256 = revisionOf(bytes).sha256,
                        plaintextMarkers = markers.filter { marker ->
                            containsAscii(bytes, marker)
                        },
                    )
                }
                .sorted(compareBy { it.relativePath })
                .toList()
        }
    }

    /**
     * Test-only external writer used to create a conflict revision. It never
     * uses the prototype ledger and is not part of the commit protocol.
     */
    fun simulateExternalSourceRevision(marker: String) {
        val database = decodeDatabase(Files.readAllBytes(sourcePath))
        val ver4 = database as? KeePassDatabase.Ver4x
            ?: error("KDX-03-A fixture must be a KDBX 4 database")
        val entry = testEntry(
            uuid = UUID.nameUUIDFromBytes("external:$marker".toByteArray()),
            marker = marker,
        )
        val updated = ver4.copy(
            content = ver4.content.copy(
                group = ver4.content.group.copy(
                    entries = ver4.content.group.entries + entry,
                ),
            ),
        )
        writeSynced(sourcePath, encodeDatabase(updated))
    }

    private fun recoverPending(ledger: Kdx03aLedger): Kdx03aRecoveryResult {
        val current = sourceRevisionOrNull()
            ?: return Kdx03aRecoveryResult.Conflict(
                transactionId = ledger.transactionId,
                expected = ledger.candidateRevision ?: ledger.baseRevision,
                actual = EMPTY_REVISION,
                retained = true,
            )
        val candidate = ledger.candidateRevision
        if (candidate == null) {
            return if (current == ledger.baseRevision) {
                writeLedger(ledger.copy(state = Kdx03aLedgerState.ABORTED))
                cleanupAfterAbort(ledger)
                Kdx03aRecoveryResult.Aborted(
                    transactionId = ledger.transactionId,
                    revision = ledger.baseRevision,
                )
            } else {
                writeLedger(ledger.copy(state = Kdx03aLedgerState.CONFLICT))
                Kdx03aRecoveryResult.Conflict(
                    transactionId = ledger.transactionId,
                    expected = ledger.baseRevision,
                    actual = current,
                    retained = true,
                )
            }
        }

        return when (
            KeePassWriteRecoveryDecision.decide(
                currentRevision = current,
                baseRevision = ledger.baseRevision,
                candidateRevision = candidate,
            )
        ) {
            KeePassWriteRecoveryDecision.ABORT_BASE -> {
                writeLedger(ledger.copy(state = Kdx03aLedgerState.ABORTED))
                cleanupAfterAbort(ledger)
                Kdx03aRecoveryResult.Aborted(
                    transactionId = ledger.transactionId,
                    revision = ledger.baseRevision,
                )
            }
            KeePassWriteRecoveryDecision.REPLAY_CANDIDATE -> {
                val durable = ledger.copy(state = Kdx03aLedgerState.DURABLE)
                writeLedger(durable)
                applyProjectionFromSource(ledger.entryUuid)
                writeLedger(durable.copy(state = Kdx03aLedgerState.APPLIED))
                if (!locked) {
                    cleanupAfterSuccessfulCommit(durable)
                }
                Kdx03aRecoveryResult.Durable(
                    transactionId = ledger.transactionId,
                    revision = candidate,
                    projectionApplied = true,
                    cleaned = !locked,
                )
            }
            KeePassWriteRecoveryDecision.CONFLICT_UNKNOWN -> {
                writeLedger(ledger.copy(state = Kdx03aLedgerState.CONFLICT))
                Kdx03aRecoveryResult.Conflict(
                    transactionId = ledger.transactionId,
                    expected = candidate,
                    actual = current,
                    retained = true,
                )
            }
        }
    }

    private fun durableNeedsRecovery(
        request: Kdx03aWriteRequest,
        ledger: Kdx03aLedger?,
        stage: Kdx03aStage,
        locked: Boolean,
    ): Kdx03aCommitResult {
        val durable = ledger?.copy(state = Kdx03aLedgerState.DURABLE)
        durable?.let(::writeLedger)
        return Kdx03aCommitResult.DurableNeedsRecovery(
            transactionId = request.transactionId,
            revision = sourceRevisionOrNull() ?: durable?.candidateRevision ?: EMPTY_REVISION,
            stage = stage,
            projectionPending = true,
            recoveryRetained = durable?.recoveryFile != null,
            candidateRetained = durable?.candidateFile != null,
            locked = locked,
        )
    }

    private fun abortBeforeCommit(ledger: Kdx03aLedger?) {
        ledger?.let { writeLedger(it.copy(state = Kdx03aLedgerState.ABORTED)) }
        ledger?.let(::cleanupAfterAbort)
    }

    private fun cleanupAfterSuccessfulCommit(ledger: Kdx03aLedger) {
        ledger.candidateFile?.let { deleteIfExists(rootDir.resolve(it)) }
        ledger.recoveryFile?.let { deleteIfExists(rootDir.resolve(it)) }
        ledger.sourceTempFile?.let { deleteIfExists(rootDir.resolve(it)) }
    }

    private fun cleanupAfterAbort(ledger: Kdx03aLedger) {
        ledger.candidateFile?.let { deleteIfExists(rootDir.resolve(it)) }
        ledger.recoveryFile?.let { deleteIfExists(rootDir.resolve(it)) }
        ledger.sourceTempFile?.let { deleteIfExists(rootDir.resolve(it)) }
        deleteIfExists(candidatePath(ledger.transactionId))
        deleteIfExists(candidatePath(ledger.transactionId).resolveSibling(
            "${candidatePath(ledger.transactionId).fileName}.tmp",
        ))
        deleteIfExists(candidatesDir.resolve("source-${ledger.transactionId}.tmp"))
    }

    private fun injectFault(
        fault: Kdx03aFault?,
        stage: Kdx03aStage,
        boundary: Kdx03aFaultBoundary,
        sourceCommitted: Boolean,
    ) {
        if (fault?.stage != stage || fault.boundary != boundary) return
        when (fault.mode) {
            Kdx03aFaultMode.LOCK -> {
                lock()
                throw Kdx03aLockSignal(stage)
            }
            Kdx03aFaultMode.CANCEL -> throw Kdx03aCancelledException(stage)
            Kdx03aFaultMode.PROCESS_DEATH -> throw Kdx03aSimulatedProcessDeath(stage)
            Kdx03aFaultMode.FAIL -> throw IOException(
                "injected failure at $stage/$boundary (sourceCommitted=$sourceCommitted)",
            )
        }
    }

    private fun encodeCandidate(
        database: KeePassDatabase,
        request: Kdx03aWriteRequest,
    ): ByteArray {
        val ver4 = database as? KeePassDatabase.Ver4x
            ?: error("KDX-03-A fixture must be a KDBX 4 database")
        val entry = testEntry(
            uuid = UUID.fromString(request.entryUuid),
            marker = request.marker,
        )
        val updated = ver4.copy(
            content = ver4.content.copy(
                group = ver4.content.group.copy(
                    entries = ver4.content.group.entries + entry,
                ),
            ),
        )
        return encodeDatabase(updated)
    }

    private fun verifyCandidate(candidatePath: Path, request: Kdx03aWriteRequest) {
        val database = decodeDatabase(Files.readAllBytes(candidatePath))
        val matches = flattenEntries(database.content.group)
            .filter { it.uuid.toString() == request.entryUuid || entryTitle(it) == request.marker }
        check(matches.size == 1) {
            "candidate verification expected exactly one marker entry, found ${matches.size}"
        }
        check(entryTitle(matches.single()) == request.marker) {
            "candidate marker did not match the requested marker"
        }
    }

    private fun applyProjectionFromSource(entryUuid: String) {
        val database = decodeDatabase(Files.readAllBytes(sourcePath))
        val entry = findEntry(database, entryUuid)
            ?: error("projection replay could not find entry $entryUuid")
        applyProjection(entryUuid, entryTitle(entry))
    }

    private fun applyProjection(entryUuid: String, marker: String) {
        val projection = readProjection().toMutableMap()
        val existing = projection[entryUuid]
        if (existing != null && existing != marker) {
            throw IOException("projection conflict for entry $entryUuid")
        }
        if (existing == marker) return
        projection[entryUuid] = marker
        writeProjection(projection)
    }

    private fun readProjection(): Map<String, String> {
        if (!Files.isRegularFile(projectionPath)) return emptyMap()
        val properties = Properties()
        Files.newInputStream(projectionPath).use(properties::load)
        return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }

    private fun writeProjection(projection: Map<String, String>) {
        val properties = Properties()
        projection.toSortedMap().forEach { (key, value) -> properties.setProperty(key, value) }
        writePropertiesAtomic(projectionPath, properties)
    }

    private fun writeLedger(ledger: Kdx03aLedger) {
        val properties = Properties().apply {
            setProperty("transactionId", ledger.transactionId)
            setProperty("entryUuid", ledger.entryUuid)
            setProperty("baseHash", ledger.baseRevision.sha256)
            setProperty("baseSize", ledger.baseRevision.sizeBytes.toString())
            setProperty("candidateHash", ledger.candidateRevision?.sha256.orEmpty())
            setProperty("candidateSize", ledger.candidateRevision?.sizeBytes?.toString().orEmpty())
            setProperty("state", ledger.state.name)
            setProperty("candidateFile", ledger.candidateFile.orEmpty())
            setProperty("recoveryFile", ledger.recoveryFile.orEmpty())
            setProperty("sourceTempFile", ledger.sourceTempFile.orEmpty())
        }
        writePropertiesAtomic(ledgerPath, properties)
    }

    private fun readLedger(): Kdx03aLedger? {
        if (!Files.isRegularFile(ledgerPath)) return null
        return runCatching {
            val properties = Properties()
            Files.newInputStream(ledgerPath).use(properties::load)
            val candidateHash = properties.getProperty("candidateHash").orEmpty()
            val candidateSize = properties.getProperty("candidateSize").orEmpty()
            Kdx03aLedger(
                transactionId = requireNotNull(properties.getProperty("transactionId")),
                entryUuid = requireNotNull(properties.getProperty("entryUuid")),
                baseRevision = KeePassSourceRevision(
                    sha256 = requireNotNull(properties.getProperty("baseHash")),
                    sizeBytes = requireNotNull(properties.getProperty("baseSize")).toLong(),
                ),
                candidateRevision = if (candidateHash.isBlank()) {
                    null
                } else {
                    KeePassSourceRevision(candidateHash, candidateSize.toLong())
                },
                state = Kdx03aLedgerState.valueOf(requireNotNull(properties.getProperty("state"))),
                candidateFile = properties.getProperty("candidateFile").orEmpty().ifBlank { null },
                recoveryFile = properties.getProperty("recoveryFile").orEmpty().ifBlank { null },
                sourceTempFile = properties.getProperty("sourceTempFile").orEmpty().ifBlank { null },
            )
        }.getOrNull()
    }

    private fun writePropertiesAtomic(path: Path, properties: Properties) {
        val bytes = ByteArrayOutputStream().use { output ->
            properties.store(output, "KDX-03-A test-only state")
            output.toByteArray()
        }
        val temporary = path.resolveSibling("${path.fileName}.tmp")
        writeSynced(temporary, bytes)
        moveAtomic(temporary, path)
    }

    private fun decodeDatabase(bytes: ByteArray): KeePassDatabase =
        KeePassDatabase.decode(
            ByteArrayInputStream(bytes),
            credentials,
            contentParser = KeePassCodecSupport.contentParser,
            cipherProviders = KeePassCodecSupport.cipherProviders,
        )

    private fun encodeDatabase(database: KeePassDatabase): ByteArray =
        ByteArrayOutputStream().use { output ->
            database.encode(
                output,
                contentParser = KeePassCodecSupport.contentParser,
                cipherProviders = KeePassCodecSupport.cipherProviders,
            )
            output.toByteArray()
        }

    private fun findEntry(database: KeePassDatabase, entryUuid: String): Entry? =
        flattenEntries(database.content.group).firstOrNull {
            it.uuid.toString().equals(entryUuid, ignoreCase = true)
        }

    private fun findEntryByTitle(database: KeePassDatabase, marker: String): Entry? =
        flattenEntries(database.content.group).firstOrNull {
            entryTitle(it) == marker
        }

    private fun flattenEntries(group: Group): List<Entry> {
        val entries = group.entries.toMutableList()
        group.groups.forEach { child -> entries += flattenEntries(child) }
        return entries
    }

    private fun Entry.toView(): Kdx03aEntryView = Kdx03aEntryView(
        uuid = uuid.toString(),
        title = entryTitle(this),
        userName = fields["UserName"]?.content.orEmpty(),
        password = fields["Password"]?.content.orEmpty(),
        notes = fields["Notes"]?.content.orEmpty(),
    )

    private fun entryTitle(entry: Entry): String = entry.fields["Title"]?.content.orEmpty()

    private fun testEntry(uuid: UUID, marker: String): Entry = Entry(
        uuid = uuid,
        times = fixedTime(),
        fields = EntryFields.of(
            "Title" to EntryValue.Plain(marker),
            "UserName" to EntryValue.Plain("KDX03A_USER"),
            "Password" to EntryValue.Encrypted(
                EncryptedValue.fromString(FIXTURE_ENTRY_PASSWORD),
            ),
            "URL" to EntryValue.Plain("https://example.invalid/kdx03a"),
            "Notes" to EntryValue.Plain("KDX03A_TEST_ONLY_NOTE"),
            "KDX03A_CUSTOM" to EntryValue.Plain("KDX03A_TEST_ONLY_CUSTOM"),
        ),
    )

    private fun fixedTime(): TimeData = TimeData(
        creationTime = FIXTURE_INSTANT,
        lastAccessTime = FIXTURE_INSTANT,
        lastModificationTime = FIXTURE_INSTANT,
        locationChanged = FIXTURE_INSTANT,
        expiryTime = null,
        expires = false,
        usageCount = 0,
    )

    private fun sourceRevisionOrNull(): KeePassSourceRevision? =
        runCatching { revisionOf(Files.readAllBytes(sourcePath)) }.getOrNull()

    private fun requireRevision(path: Path, expected: KeePassSourceRevision) {
        val actual = revisionOf(Files.readAllBytes(path))
        check(actual == expected) { "revision mismatch for $path" }
    }

    private fun revisionOf(bytes: ByteArray): KeePassSourceRevision =
        KeePassSourceRevision(
            sha256 = MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) },
            sizeBytes = bytes.size.toLong(),
        )

    private fun writeSynced(path: Path, bytes: ByteArray) {
        path.parent?.let(Files::createDirectories)
        FileOutputStream(path.toFile()).use { output ->
            output.write(bytes)
            output.flush()
            output.fd.sync()
        }
    }

    private fun moveAtomic(source: Path, destination: Path) {
        try {
            Files.move(
                source,
                destination,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (unsupported: AtomicMoveNotSupportedException) {
            throw IOException("atomic replacement is required for KDX-03-A", unsupported)
        }
    }

    private fun candidatePath(transactionId: String): Path =
        candidatesDir.resolve("candidate-$transactionId.kdbx")

    private fun recoveryPath(transactionId: String): Path =
        recoveryDir.resolve("recovery-$transactionId-base.kdbx")

    private fun relative(path: Path): String = rootDir.relativize(path).toString()

    private fun deleteIfExists(path: Path) {
        runCatching { Files.deleteIfExists(path) }
    }

    private fun deleteTree(path: Path) {
        if (!Files.exists(path)) return
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.delete(it) } }
        }
    }

    private fun containsAscii(bytes: ByteArray, marker: String): Boolean {
        val needle = marker.toByteArray(Charsets.UTF_8)
        if (needle.isEmpty() || needle.size > bytes.size) return false
        for (start in 0..bytes.size - needle.size) {
            var matches = true
            for (index in needle.indices) {
                if (bytes[start + index] != needle[index]) {
                    matches = false
                    break
                }
            }
            if (matches) return true
        }
        return false
    }

    private class Kdx03aLockSignal(val stage: Kdx03aStage) : RuntimeException()

    private companion object {
        const val SOURCE_FILE = "source.kdbx"
        const val CANDIDATES_DIR = "candidates"
        const val RECOVERY_DIR = "recovery"
        const val LEDGER_FILE = "ledger.properties"
        const val PROJECTION_FILE = "projection.properties"
        const val FIXTURE_PASSWORD = "kdx02-password-fixture"
        const val FIXTURE_ENTRY_PASSWORD = "{{SECRET_kdx03a_fixture}}"
        val FIXTURE_INSTANT: Instant = Instant.parse("2026-01-01T00:00:00Z")
        val EMPTY_REVISION = KeePassSourceRevision("", 0L)
    }
}

internal enum class Kdx03aStage {
    PREPARE,
    CANDIDATE_CREATE,
    CANDIDATE_VERIFY,
    INTENT,
    SOURCE_PERSIST,
    PROJECTION,
}

internal enum class Kdx03aFaultBoundary {
    BEFORE,
    AFTER,
}

internal enum class Kdx03aFaultMode {
    LOCK,
    CANCEL,
    PROCESS_DEATH,
    FAIL,
}

internal data class Kdx03aFault(
    val stage: Kdx03aStage,
    val mode: Kdx03aFaultMode,
    val boundary: Kdx03aFaultBoundary = Kdx03aFaultBoundary.AFTER,
)

internal data class Kdx03aWriteRequest(
    val transactionId: String,
    val entryUuid: String,
    val marker: String,
    val fault: Kdx03aFault? = null,
)

internal data class Kdx03aEntryView(
    val uuid: String,
    val title: String,
    val userName: String,
    val password: String,
    val notes: String,
)

internal data class Kdx03aStorageEntry(
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String,
    val plaintextMarkers: List<String>,
)

internal sealed interface Kdx03aCommitResult {
    data class Committed(
        val transactionId: String,
        val revision: KeePassSourceRevision,
        val projectionApplied: Boolean,
        val locked: Boolean = false,
    ) : Kdx03aCommitResult

    data class DurableNeedsRecovery(
        val transactionId: String,
        val revision: KeePassSourceRevision,
        val stage: Kdx03aStage,
        val projectionPending: Boolean,
        val recoveryRetained: Boolean,
        val candidateRetained: Boolean,
        val locked: Boolean,
    ) : Kdx03aCommitResult

    data class Aborted(
        val transactionId: String,
        val stage: Kdx03aStage,
        val reason: String,
    ) : Kdx03aCommitResult

    data class Locked(
        val transactionId: String,
        val stage: Kdx03aStage,
        val sourceRevision: String?,
    ) : Kdx03aCommitResult

    data class Conflict(
        val transactionId: String,
        val expected: String,
        val actual: String,
    ) : Kdx03aCommitResult

    data class AlreadyCommitted(
        val transactionId: String,
        val revision: String,
    ) : Kdx03aCommitResult
}

internal sealed interface Kdx03aRecoveryResult {
    data class Aborted(
        val transactionId: String,
        val revision: KeePassSourceRevision,
    ) : Kdx03aRecoveryResult

    data class Durable(
        val transactionId: String,
        val revision: KeePassSourceRevision,
        val projectionApplied: Boolean,
        val cleaned: Boolean,
    ) : Kdx03aRecoveryResult

    data class AlreadyApplied(
        val transactionId: String,
        val revision: KeePassSourceRevision,
        val cleaned: Boolean,
    ) : Kdx03aRecoveryResult

    data class Conflict(
        val transactionId: String,
        val expected: KeePassSourceRevision,
        val actual: KeePassSourceRevision,
        val retained: Boolean,
    ) : Kdx03aRecoveryResult

    data object NoRecovery : Kdx03aRecoveryResult
}

internal sealed interface Kdx03aSourceRestoreResult {
    data class Restored(
        val transactionId: String,
        val revision: KeePassSourceRevision,
    ) : Kdx03aSourceRestoreResult

    data object PermissionDenied : Kdx03aSourceRestoreResult
    data object Locked : Kdx03aSourceRestoreResult
    data object MissingRecovery : Kdx03aSourceRestoreResult
    data object CorruptRecovery : Kdx03aSourceRestoreResult
}

internal class Kdx03aCancelledException(
    val stage: Kdx03aStage,
) : CancellationException("cancelled at $stage")

internal class Kdx03aSimulatedProcessDeath(
    val stage: Kdx03aStage,
) : RuntimeException("simulated process death at $stage")

private enum class Kdx03aLedgerState {
    PREPARED,
    CANDIDATE_READY,
    VERIFIED,
    INTENT,
    DURABLE,
    APPLIED,
    ABORTED,
    CONFLICT,
    RESTORED,
}

private data class Kdx03aLedger(
    val transactionId: String,
    val entryUuid: String,
    val baseRevision: KeePassSourceRevision,
    val candidateRevision: KeePassSourceRevision?,
    val state: Kdx03aLedgerState,
    val candidateFile: String?,
    val recoveryFile: String?,
    val sourceTempFile: String?,
)
