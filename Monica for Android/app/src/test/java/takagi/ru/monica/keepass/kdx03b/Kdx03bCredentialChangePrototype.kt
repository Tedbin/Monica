package takagi.ru.monica.keepass.kdx03b

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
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
import kotlinx.coroutines.CancellationException
import takagi.ru.monica.keepass.KeePassDatabaseCredentialEditor
import takagi.ru.monica.keepass.KeePassSourceRevision
import takagi.ru.monica.keepass.KeePassWriteRecoveryDecision
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * KDX-03-B test-only credential-change state machine.
 *
 * The source KDBX, candidate, historical recovery copies, and replacement
 * file protocol are real. Registration and projection remain test-only
 * properties files. This class is not a production credential-change path and
 * must not be wired into the app.
 *
 * Commit point: the atomic replacement of [sourcePath] by a fully fsynced
 * candidate encoded with the requested composite credential. Failures before
 * that point leave the source and all historical copies untouched. Failures
 * after that point retain the durable candidate revision and never rewrite the
 * source with old credential material.
 */
internal class Kdx03bCredentialChangePrototype(
    private val rootDir: Path,
    private var oldCredential: Kdx03bCredentialMaterial = Kdx03bCredentialMaterial.Password(
        OLD_FIXTURE_PASSWORD,
    ),
    private var newCredential: Kdx03bCredentialMaterial = Kdx03bCredentialMaterial.Password(
        NEW_FIXTURE_PASSWORD,
    ),
) {
    private val sourcePath = rootDir.resolve(SOURCE_FILE)
    private val candidatesDir = rootDir.resolve(CANDIDATES_DIR)
    private val recoveryDir = rootDir.resolve(RECOVERY_DIR)
    private val historicalDir = rootDir.resolve(HISTORICAL_DIR)
    private val ledgerPath = rootDir.resolve(LEDGER_FILE)
    private val registrationPath = rootDir.resolve(REGISTRATION_FILE)
    private val projectionPath = rootDir.resolve(PROJECTION_FILE)

    private var locked = false
    private var lockGeneration = 0L

    init {
        Files.createDirectories(rootDir)
        Files.createDirectories(candidatesDir)
        Files.createDirectories(recoveryDir)
        Files.createDirectories(historicalDir)
    }

    fun initializeFromFixture(
        bytes: ByteArray,
        historicalCopies: List<ByteArray> = emptyList(),
    ) {
        writeSynced(sourcePath, bytes)
        deleteIfExists(ledgerPath)
        deleteIfExists(registrationPath)
        deleteIfExists(projectionPath)
        deleteTree(candidatesDir)
        deleteTree(recoveryDir)
        deleteTree(historicalDir)
        Files.createDirectories(candidatesDir)
        Files.createDirectories(recoveryDir)
        Files.createDirectories(historicalDir)
        historicalCopies.forEachIndexed { index, copy ->
            writeSynced(historicalPath(index + 1), copy)
        }
        locked = false
        lockGeneration = 0L
    }

    fun lock() {
        synchronized(this) {
            locked = true
            lockGeneration += 1L
        }
    }

    fun isLocked(): Boolean = synchronized(this) { locked }

    fun lockGeneration(): Long = synchronized(this) { lockGeneration }

    fun changeCredentials(
        request: Kdx03bCredentialChangeRequest,
    ): Kdx03bCredentialChangeResult = synchronized(this) {
        if (locked) {
            return@synchronized Kdx03bCredentialChangeResult.Locked(
                transactionId = request.transactionId,
                stage = Kdx03bCredentialStage.PREPARE,
            )
        }
        if (request.readOnly) {
            return@synchronized Kdx03bCredentialChangeResult.ReadOnlyRejected(
                transactionId = request.transactionId,
            )
        }

        val historicalBefore = historicalRevisions()
        var sourceCommitted = false
        var registrationUpdated = false
        var projectionFinalized = false
        var ledger: Kdx03bLedger? = null
        var stage = Kdx03bCredentialStage.PREPARE

        try {
            injectFault(request.fault, stage, Kdx03bFaultBoundary.BEFORE, sourceCommitted)
            val sourceBytes = Files.readAllBytes(sourcePath)
            val baseRevision = revisionOf(sourceBytes)
            val alreadyChangedDatabase = runCatching {
                decodeDatabase(sourceBytes, newCredentials())
            }.getOrNull()
            if (alreadyChangedDatabase != null) {
                val existingMarkerCount = markerCount(alreadyChangedDatabase, request.marker)
                if (existingMarkerCount == 1) {
                    applyProjection(request.marker)
                    return@synchronized Kdx03bCredentialChangeResult.AlreadyCommitted(
                        transactionId = request.transactionId,
                        revision = baseRevision,
                    )
                }
                if (existingMarkerCount > 1) {
                    return@synchronized Kdx03bCredentialChangeResult.Aborted(
                        transactionId = request.transactionId,
                        stage = stage,
                        reason = "duplicate marker entries already present",
                    )
                }
            }
            val baseDatabase = decodeDatabase(sourceBytes, oldCredentials())
            val existingMarkerCount = markerCount(baseDatabase, request.marker)
            if (existingMarkerCount > 0) {
                if (existingMarkerCount == 1) {
                    applyProjection(request.marker)
                    return@synchronized Kdx03bCredentialChangeResult.AlreadyCommitted(
                        transactionId = request.transactionId,
                        revision = baseRevision,
                    )
                }
                return@synchronized Kdx03bCredentialChangeResult.Aborted(
                    transactionId = request.transactionId,
                    stage = stage,
                    reason = "duplicate marker entries already present",
                )
            }
            requireHistoricalCopiesOpenWithOldCredential(historicalBefore)

            ledger = Kdx03bLedger(
                transactionId = request.transactionId,
                markerDigest = digestOf(request.marker),
                baseRevision = baseRevision,
                candidateRevision = null,
                state = Kdx03bLedgerState.PREPARED,
                candidateFile = null,
                recoveryFile = null,
                sourceTempFile = null,
            )
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03bFaultBoundary.AFTER, sourceCommitted)

            stage = Kdx03bCredentialStage.CANDIDATE_CREATE
            injectFault(request.fault, stage, Kdx03bFaultBoundary.BEFORE, sourceCommitted)
            val candidateBytes = encodeCandidate(baseDatabase, request)
            val candidateRevision = revisionOf(candidateBytes)
            val candidatePath = candidatePath(request.transactionId)
            val candidateTemp = candidatePath.resolveSibling("${candidatePath.fileName}.tmp")
            writeSynced(candidateTemp, candidateBytes)
            moveAtomic(candidateTemp, candidatePath)
            ledger = ledger.copy(
                candidateRevision = candidateRevision,
                state = Kdx03bLedgerState.CANDIDATE_READY,
                candidateFile = relative(candidatePath),
            )
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03bFaultBoundary.AFTER, sourceCommitted)

            stage = Kdx03bCredentialStage.CANDIDATE_VERIFY
            injectFault(request.fault, stage, Kdx03bFaultBoundary.BEFORE, sourceCommitted)
            verifyCandidate(candidatePath, request)
            ledger = ledger.copy(state = Kdx03bLedgerState.VERIFIED)
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03bFaultBoundary.AFTER, sourceCommitted)

            stage = Kdx03bCredentialStage.SOURCE_WRITE
            val recoveryPath = recoveryPath(request.transactionId)
            writeSynced(recoveryPath, sourceBytes)
            requireRevision(recoveryPath, baseRevision)
            ledger = ledger.copy(
                state = Kdx03bLedgerState.INTENT,
                recoveryFile = relative(recoveryPath),
            )
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03bFaultBoundary.BEFORE, sourceCommitted)

            val sourceTemp = candidatesDir.resolve("source-${request.transactionId}.tmp")
            ledger = ledger.copy(sourceTempFile = relative(sourceTemp))
            writeLedger(ledger)
            writeSynced(sourceTemp, candidateBytes)
            moveAtomic(sourceTemp, sourcePath)
            sourceCommitted = true
            requireRevision(sourcePath, candidateRevision)
            injectFault(request.fault, stage, Kdx03bFaultBoundary.AFTER, sourceCommitted)

            ledger = ledger.copy(
                state = Kdx03bLedgerState.DURABLE,
                sourceTempFile = null,
            )
            writeLedger(ledger)

            stage = Kdx03bCredentialStage.REGISTRATION_UPDATE
            injectFault(request.fault, stage, Kdx03bFaultBoundary.BEFORE, sourceCommitted)
            writeRegistration(
                Kdx03bRegistration(
                    transactionId = request.transactionId,
                    credentialFingerprint = credentialFingerprint(newCredentials()),
                    sourceRevision = candidateRevision.sha256,
                ),
            )
            registrationUpdated = true
            ledger = ledger.copy(state = Kdx03bLedgerState.REGISTERED)
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03bFaultBoundary.AFTER, sourceCommitted)

            stage = Kdx03bCredentialStage.PROJECTION_FINALIZE
            injectFault(request.fault, stage, Kdx03bFaultBoundary.BEFORE, sourceCommitted)
            applyProjection(request.marker)
            projectionFinalized = true
            ledger = ledger.copy(state = Kdx03bLedgerState.APPLIED)
            writeLedger(ledger)
            injectFault(request.fault, stage, Kdx03bFaultBoundary.AFTER, sourceCommitted)

            cleanupAfterSuccessfulChange(ledger)
            Kdx03bCredentialChangeResult.Committed(
                transactionId = request.transactionId,
                revision = candidateRevision,
                registrationUpdated = true,
                projectionFinalized = true,
            )
        } catch (signal: Kdx03bLockSignal) {
            if (projectionFinalized) {
                Kdx03bCredentialChangeResult.Committed(
                    transactionId = request.transactionId,
                    revision = sourceRevisionOrNull() ?: ledger?.candidateRevision ?: EMPTY_REVISION,
                    registrationUpdated = registrationUpdated,
                    projectionFinalized = true,
                )
            } else if (sourceCommitted) {
                durableNeedsRecovery(request, ledger, signal.stage, locked = true)
            } else {
                abortBeforeCommit(ledger)
                Kdx03bCredentialChangeResult.Locked(
                    transactionId = request.transactionId,
                    stage = signal.stage,
                )
            }
        } catch (cancelled: CancellationException) {
            if (sourceCommitted) {
                throw Kdx03bInterruptedAfterCommit(
                    stage = (cancelled as? Kdx03bCancelledException)?.stage
                        ?: Kdx03bCredentialStage.SOURCE_WRITE,
                    cause = cancelled,
                    ledger = ledger,
                )
            }
            abortBeforeCommit(ledger)
            throw cancelled
        } catch (death: Kdx03bSimulatedProcessDeath) {
            throw death
        } catch (error: Throwable) {
            if (projectionFinalized) {
                Kdx03bCredentialChangeResult.Committed(
                    transactionId = request.transactionId,
                    revision = sourceRevisionOrNull() ?: ledger?.candidateRevision ?: EMPTY_REVISION,
                    registrationUpdated = registrationUpdated,
                    projectionFinalized = true,
                )
            } else if (sourceCommitted) {
                durableNeedsRecovery(request, ledger, stage, locked = false)
            } else {
                abortBeforeCommit(ledger)
                Kdx03bCredentialChangeResult.Aborted(
                    transactionId = request.transactionId,
                    stage = stage,
                    reason = error.message ?: error.javaClass.simpleName,
                )
            }
        }
    }

    /**
     * Classifies and finalizes recovery. It never replaces the source, never
     * rewrites historical copies, and never changes credentials.
     */
    fun recover(): Kdx03bRecoveryResult = synchronized(this) {
        val ledger = readLedger() ?: return@synchronized Kdx03bRecoveryResult.NoRecovery
        return@synchronized when (ledger.state) {
            Kdx03bLedgerState.APPLIED -> {
                if (!locked) cleanupAfterSuccessfulChange(ledger)
                Kdx03bRecoveryResult.AlreadyApplied(
                    transactionId = ledger.transactionId,
                    revision = ledger.candidateRevision ?: ledger.baseRevision,
                    cleaned = !locked,
                )
            }
            Kdx03bLedgerState.ABORTED -> {
                cleanupAfterAbort(ledger)
                Kdx03bRecoveryResult.Aborted(
                    transactionId = ledger.transactionId,
                    revision = ledger.baseRevision,
                )
            }
            Kdx03bLedgerState.CONFLICT -> Kdx03bRecoveryResult.Conflict(
                transactionId = ledger.transactionId,
                expected = ledger.candidateRevision ?: ledger.baseRevision,
                actual = sourceRevisionOrNull() ?: EMPTY_REVISION,
                retained = true,
            )
            Kdx03bLedgerState.RESTORED -> Kdx03bRecoveryResult.Aborted(
                transactionId = ledger.transactionId,
                revision = ledger.baseRevision,
            )
            else -> recoverPending(ledger)
        }
    }

    /**
     * Explicit source restoration is separate from projection replay and is
     * permitted only with a fresh authorization while unlocked. It restores
     * the transaction recovery copy, not a historical credential copy.
     */
    fun restoreTransactionRecovery(
        transactionId: String,
        authorized: Boolean,
    ): Kdx03bRestoreResult = synchronized(this) {
        if (!authorized) return@synchronized Kdx03bRestoreResult.PermissionDenied
        if (locked) return@synchronized Kdx03bRestoreResult.Locked
        val ledger = readLedger() ?: return@synchronized Kdx03bRestoreResult.MissingRecovery
        if (ledger.transactionId != transactionId) {
            return@synchronized Kdx03bRestoreResult.MissingRecovery
        }
        val recoveryFile = ledger.recoveryFile
            ?: return@synchronized Kdx03bRestoreResult.MissingRecovery
        val recoveryPath = rootDir.resolve(recoveryFile)
        if (!Files.isRegularFile(recoveryPath)) {
            return@synchronized Kdx03bRestoreResult.MissingRecovery
        }
        val recoveryBytes = Files.readAllBytes(recoveryPath)
        if (revisionOf(recoveryBytes) != ledger.baseRevision) {
            return@synchronized Kdx03bRestoreResult.CorruptRecovery
        }
        val restoreTemp = candidatesDir.resolve("restore-${ledger.transactionId}.tmp")
        writeSynced(restoreTemp, recoveryBytes)
        moveAtomic(restoreTemp, sourcePath)
        writeLedger(ledger.copy(state = Kdx03bLedgerState.RESTORED))
        Kdx03bRestoreResult.Restored(
            transactionId = transactionId,
            revision = ledger.baseRevision,
        )
    }

    /** Read-only loading has no write side effect. */
    fun readOnlyLoad(credential: Kdx03bCredentialMaterial): Kdx03bReadOnlyLoadResult {
        if (locked) return Kdx03bReadOnlyLoadResult.Locked
        val bytes = runCatching { Files.readAllBytes(sourcePath) }.getOrNull()
            ?: return Kdx03bReadOnlyLoadResult.SourceUnavailable
        return runCatching {
            val database = decodeDatabase(bytes, credential.toCredentials())
            val markerCount = flattenEntries(database.content.group)
                .count { entryTitle(it) == REVISION_MARKER }
            Kdx03bReadOnlyLoadResult.Loaded(
                revision = revisionOf(bytes),
                revisionMarkerCount = markerCount,
            )
        }.getOrElse { error ->
            if (error is Kdx03bMarkerMismatch) {
                Kdx03bReadOnlyLoadResult.CorruptSource(error.message.orEmpty())
            } else {
                Kdx03bReadOnlyLoadResult.InvalidCredential
            }
        }
    }

    /** Reopens a historical copy with a supplied credential without modifying it. */
    fun readHistoricalCopy(
        index: Int,
        credential: Kdx03bCredentialMaterial,
    ): Kdx03bHistoricalCopyResult {
        val path = historicalPath(index)
        if (!Files.isRegularFile(path)) {
            return Kdx03bHistoricalCopyResult.Missing
        }
        val before = revisionOf(Files.readAllBytes(path))
        val decoded = runCatching {
            decodeDatabase(Files.readAllBytes(path), credential.toCredentials())
        }.getOrNull()
        val after = revisionOf(Files.readAllBytes(path))
        return if (decoded == null) {
            Kdx03bHistoricalCopyResult.Rejected(
                revision = before,
                unchanged = before == after,
            )
        } else {
            Kdx03bHistoricalCopyResult.Opened(
                revision = before,
                unchanged = before == after,
            )
        }
    }

    fun sourceRevision(): KeePassSourceRevision = revisionOf(Files.readAllBytes(sourcePath))

    fun historicalRevisions(): List<KeePassSourceRevision> {
        if (!Files.isDirectory(historicalDir)) return emptyList()
        return Files.list(historicalDir).use { stream ->
            stream.filter { path -> path.fileName.toString().startsWith(HISTORICAL_PREFIX) }
                .sorted()
                .map { path -> revisionOf(Files.readAllBytes(path)) }
                .toList()
        }
    }

    fun sourceMarkerCount(marker: String): Int {
        val database = decodeDatabase(Files.readAllBytes(sourcePath), newCredentials())
        return flattenEntries(database.content.group).count { entryTitle(it) == marker }
    }

    fun projectionEntries(): Map<String, String> = readProperties(projectionPath)

    fun registration(): Map<String, String> = readProperties(registrationPath)

    fun rootForTest(): Path = rootDir

    fun storageSnapshot(markers: List<String>): List<Kdx03bStorageEntry> {
        if (!Files.exists(rootDir)) return emptyList()
        return Files.walk(rootDir).use { stream ->
            stream.filter(Files::isRegularFile)
                .map { path ->
                    val bytes = Files.readAllBytes(path)
                    Kdx03bStorageEntry(
                        relativePath = relative(path),
                        sizeBytes = bytes.size.toLong(),
                        sha256 = revisionOf(bytes).sha256,
                        plaintextMarkers = markers.filter { marker -> containsAscii(bytes, marker) },
                    )
                }
                .sorted(compareBy { it.relativePath })
                .toList()
        }
    }

    /** Test-only external source mutation; not part of the change protocol. */
    fun simulateExternalSourceRevision(marker: String) {
        val database = decodeDatabase(Files.readAllBytes(sourcePath), newCredentials())
        val updated = appendEntry(database, marker)
        writeSynced(sourcePath, encodeDatabase(updated))
    }

    private fun recoverPending(ledger: Kdx03bLedger): Kdx03bRecoveryResult {
        val current = sourceRevisionOrNull()
            ?: return Kdx03bRecoveryResult.Conflict(
                transactionId = ledger.transactionId,
                expected = ledger.candidateRevision ?: ledger.baseRevision,
                actual = EMPTY_REVISION,
                retained = true,
            )
        val candidate = ledger.candidateRevision
        if (candidate == null) {
            return if (current == ledger.baseRevision) {
                writeLedger(ledger.copy(state = Kdx03bLedgerState.ABORTED))
                cleanupAfterAbort(ledger)
                Kdx03bRecoveryResult.Aborted(
                    transactionId = ledger.transactionId,
                    revision = ledger.baseRevision,
                )
            } else {
                writeLedger(ledger.copy(state = Kdx03bLedgerState.CONFLICT))
                Kdx03bRecoveryResult.Conflict(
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
                writeLedger(ledger.copy(state = Kdx03bLedgerState.ABORTED))
                cleanupAfterAbort(ledger)
                Kdx03bRecoveryResult.Aborted(
                    transactionId = ledger.transactionId,
                    revision = ledger.baseRevision,
                )
            }
            KeePassWriteRecoveryDecision.REPLAY_CANDIDATE -> {
                val durable = ledger.copy(state = Kdx03bLedgerState.DURABLE)
                writeLedger(durable)
                applyProjectionFromSource(ledger)
                writeRegistration(
                    Kdx03bRegistration(
                        transactionId = ledger.transactionId,
                        credentialFingerprint = credentialFingerprint(newCredentials()),
                        sourceRevision = candidate.sha256,
                    ),
                )
                writeLedger(durable.copy(state = Kdx03bLedgerState.APPLIED))
                if (!locked) cleanupAfterSuccessfulChange(durable)
                Kdx03bRecoveryResult.Durable(
                    transactionId = ledger.transactionId,
                    revision = candidate,
                    registrationUpdated = true,
                    projectionApplied = true,
                    cleaned = !locked,
                )
            }
            KeePassWriteRecoveryDecision.CONFLICT_UNKNOWN -> {
                writeLedger(ledger.copy(state = Kdx03bLedgerState.CONFLICT))
                Kdx03bRecoveryResult.Conflict(
                    transactionId = ledger.transactionId,
                    expected = candidate,
                    actual = current,
                    retained = true,
                )
            }
        }
    }

    private fun durableNeedsRecovery(
        request: Kdx03bCredentialChangeRequest,
        ledger: Kdx03bLedger?,
        stage: Kdx03bCredentialStage,
        locked: Boolean,
    ): Kdx03bCredentialChangeResult.DurableNeedsRecovery {
        val durable = ledger?.copy(state = Kdx03bLedgerState.DURABLE)
        durable?.let(::writeLedger)
        return Kdx03bCredentialChangeResult.DurableNeedsRecovery(
            transactionId = request.transactionId,
            revision = sourceRevisionOrNull() ?: durable?.candidateRevision ?: EMPTY_REVISION,
            stage = stage,
            registrationPending = true,
            projectionPending = true,
            recoveryRetained = durable?.recoveryFile != null,
            candidateRetained = durable?.candidateFile != null,
            locked = locked,
        )
    }

    private fun abortBeforeCommit(ledger: Kdx03bLedger?) {
        ledger?.let { writeLedger(it.copy(state = Kdx03bLedgerState.ABORTED)) }
        ledger?.let(::cleanupAfterAbort)
    }

    private fun cleanupAfterSuccessfulChange(ledger: Kdx03bLedger) {
        ledger.candidateFile?.let { deleteIfExists(rootDir.resolve(it)) }
        ledger.recoveryFile?.let { deleteIfExists(rootDir.resolve(it)) }
        ledger.sourceTempFile?.let { deleteIfExists(rootDir.resolve(it)) }
        deleteIfExists(candidatePath(ledger.transactionId))
        deleteIfExists(candidatePath(ledger.transactionId).resolveSibling(
            "${candidatePath(ledger.transactionId).fileName}.tmp",
        ))
        deleteIfExists(candidatesDir.resolve("source-${ledger.transactionId}.tmp"))
    }

    private fun cleanupAfterAbort(ledger: Kdx03bLedger) {
        cleanupAfterSuccessfulChange(ledger)
        deleteIfExists(ledgerPath)
    }

    private fun injectFault(
        fault: Kdx03bFault?,
        stage: Kdx03bCredentialStage,
        boundary: Kdx03bFaultBoundary,
        sourceCommitted: Boolean,
    ) {
        if (fault?.stage != stage || fault.boundary != boundary) return
        when (fault.mode) {
            Kdx03bFaultMode.LOCK -> {
                lock()
                throw Kdx03bLockSignal(stage)
            }
            Kdx03bFaultMode.CANCEL -> throw Kdx03bCancelledException(stage)
            Kdx03bFaultMode.PROCESS_DEATH -> throw Kdx03bSimulatedProcessDeath(stage)
            Kdx03bFaultMode.FAIL -> throw IOException(
                "injected failure at $stage/$boundary (sourceCommitted=$sourceCommitted)",
            )
        }
    }

    private fun encodeCandidate(
        database: KeePassDatabase,
        request: Kdx03bCredentialChangeRequest,
    ): ByteArray {
        val withCredentials = KeePassDatabaseCredentialEditor.replace(
            database = database,
            credentials = newCredentials(),
            nowProvider = { FIXTURE_INSTANT },
        )
        return encodeDatabase(appendEntry(withCredentials, request.marker))
    }

    private fun appendEntry(database: KeePassDatabase, marker: String): KeePassDatabase {
        val ver4 = database as? KeePassDatabase.Ver4x
            ?: error("KDX-03-B fixture must be a KDBX 4 database")
        val existing = flattenEntries(ver4.content.group).firstOrNull {
            entryTitle(it) == marker || entryTitle(it) == REVISION_MARKER
        }
        if (existing != null) {
            return ver4.copy(
                content = ver4.content.copy(
                    group = replaceEntry(ver4.content.group, existing.uuid, existing.copy(
                        fields = app.keemobile.kotpass.models.EntryFields.of(
                            *existing.fields.entries
                                .map { (key, value) ->
                                    key to if (key == "Title") {
                                        app.keemobile.kotpass.models.EntryValue.Plain(marker)
                                    } else {
                                        value
                                    }
                                }
                                .toTypedArray(),
                        ),
                    )),
                ),
            )
        }
        val entry = testEntry(
            uuid = java.util.UUID.nameUUIDFromBytes("kdx03b:$marker".toByteArray()),
            marker = marker,
        )
        return ver4.copy(
            content = ver4.content.copy(
                group = ver4.content.group.copy(
                    entries = ver4.content.group.entries + entry,
                ),
            ),
        )
    }

    private fun replaceEntry(
        group: app.keemobile.kotpass.models.Group,
        uuid: java.util.UUID,
        replacement: app.keemobile.kotpass.models.Entry,
    ): app.keemobile.kotpass.models.Group = group.copy(
        entries = group.entries.map { if (it.uuid == uuid) replacement else it },
        groups = group.groups.map { child -> replaceEntry(child, uuid, replacement) },
    )

    private fun verifyCandidate(candidatePath: Path, request: Kdx03bCredentialChangeRequest) {
        val candidate = decodeDatabase(Files.readAllBytes(candidatePath), newCredentials())
        val markerCount = flattenEntries(candidate.content.group).count {
            entryTitle(it) == request.marker
        }
        check(markerCount == 1) {
            "candidate verification expected exactly one marker entry, found $markerCount"
        }
        check(runCatching {
            decodeDatabase(Files.readAllBytes(candidatePath), oldCredentials())
        }.isFailure) {
            "candidate still opened with the previous credential"
        }
    }

    private fun requireMarker(
        database: KeePassDatabase,
        marker: String,
        expectedCount: Int,
    ) {
        val actual = markerCount(database, marker)
        if (actual != expectedCount) {
            throw Kdx03bMarkerMismatch("expected $expectedCount marker(s), found $actual")
        }
    }

    private fun markerCount(database: KeePassDatabase, marker: String): Int =
        flattenEntries(database.content.group).count { entryTitle(it) == marker }

    private fun requireHistoricalCopiesOpenWithOldCredential(
        revisions: List<KeePassSourceRevision>,
    ) {
        revisions.forEachIndexed { index, revision ->
            val path = historicalPath(index + 1)
            check(revisionOf(Files.readAllBytes(path)) == revision) {
                "historical copy $index changed during credential change"
            }
            decodeDatabase(Files.readAllBytes(path), oldCredentials())
        }
    }

    private fun applyProjection(marker: String) {
        val projection = readProperties(projectionPath).toMutableMap()
        projection[marker] = REVISION_MARKER
        writePropertiesAtomic(projectionPath, projection)
    }

    private fun applyProjectionFromSource(ledger: Kdx03bLedger) {
        val database = decodeDatabase(Files.readAllBytes(sourcePath), newCredentials())
        val marker = flattenEntries(database.content.group)
            .firstOrNull { entryTitle(it).startsWith("KDX03B_") }
            ?.let(::entryTitle)
            ?: throw IOException("projection replay could not find the credential-change marker")
        check(digestOf(marker) == ledger.markerDigest) {
            "projection replay marker did not match the durable transaction"
        }
        applyProjection(marker)
    }

    private fun writeRegistration(registration: Kdx03bRegistration) {
        writePropertiesAtomic(
            registrationPath,
            mapOf(
                "transactionId" to registration.transactionId,
                "credentialFingerprint" to registration.credentialFingerprint,
                "sourceRevision" to registration.sourceRevision,
            ),
        )
    }

    private fun writeLedger(ledger: Kdx03bLedger) {
        writePropertiesAtomic(
            ledgerPath,
            mapOf(
                "transactionId" to ledger.transactionId,
                "markerDigest" to ledger.markerDigest,
                "baseHash" to ledger.baseRevision.sha256,
                "baseSize" to ledger.baseRevision.sizeBytes.toString(),
                "candidateHash" to ledger.candidateRevision?.sha256.orEmpty(),
                "candidateSize" to ledger.candidateRevision?.sizeBytes?.toString().orEmpty(),
                "state" to ledger.state.name,
                "candidateFile" to ledger.candidateFile.orEmpty(),
                "recoveryFile" to ledger.recoveryFile.orEmpty(),
                "sourceTempFile" to ledger.sourceTempFile.orEmpty(),
            ),
        )
    }

    private fun readLedger(): Kdx03bLedger? {
        if (!Files.isRegularFile(ledgerPath)) return null
        return runCatching {
            val properties = readProperties(ledgerPath)
            val candidateHash = properties["candidateHash"].orEmpty()
            val candidateSize = properties["candidateSize"].orEmpty()
            Kdx03bLedger(
                transactionId = requireNotNull(properties["transactionId"]),
                markerDigest = requireNotNull(properties["markerDigest"]),
                baseRevision = KeePassSourceRevision(
                    sha256 = requireNotNull(properties["baseHash"]),
                    sizeBytes = requireNotNull(properties["baseSize"]).toLong(),
                ),
                candidateRevision = if (candidateHash.isBlank()) {
                    null
                } else {
                    KeePassSourceRevision(candidateHash, candidateSize.toLong())
                },
                state = Kdx03bLedgerState.valueOf(requireNotNull(properties["state"])),
                candidateFile = properties["candidateFile"].orEmpty().ifBlank { null },
                recoveryFile = properties["recoveryFile"].orEmpty().ifBlank { null },
                sourceTempFile = properties["sourceTempFile"].orEmpty().ifBlank { null },
            )
        }.getOrNull()
    }

    private fun readProperties(path: Path): Map<String, String> {
        if (!Files.isRegularFile(path)) return emptyMap()
        return runCatching {
            val properties = Properties()
            Files.newInputStream(path).use(properties::load)
            properties.stringPropertyNames().associateWith { properties.getProperty(it) }
        }.getOrDefault(emptyMap())
    }

    private fun writePropertiesAtomic(path: Path, values: Map<String, String>) {
        val properties = Properties()
        values.toSortedMap().forEach { (key, value) -> properties.setProperty(key, value) }
        val bytes = ByteArrayOutputStream().use { output ->
            properties.store(output, "KDX-03-B test-only state")
            output.toByteArray()
        }
        val temporary = path.resolveSibling("${path.fileName}.tmp")
        writeSynced(temporary, bytes)
        moveAtomic(temporary, path)
    }

    private fun oldCredentials(): Credentials = oldCredential.toCredentials()

    private fun newCredentials(): Credentials = newCredential.toCredentials()

    private fun credentialFingerprint(credentials: Credentials): String =
        MessageDigest.getInstance("SHA-256")
            .digest(credentials.computeIdentityFingerprint())
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun decodeDatabase(bytes: ByteArray, credentials: Credentials): KeePassDatabase =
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

    private fun flattenEntries(group: app.keemobile.kotpass.models.Group): List<app.keemobile.kotpass.models.Entry> {
        val entries = group.entries.toMutableList()
        group.groups.forEach { child -> entries += flattenEntries(child) }
        return entries
    }

    private fun entryTitle(entry: app.keemobile.kotpass.models.Entry): String =
        entry.fields["Title"]?.content.orEmpty()

    private fun testEntry(uuid: java.util.UUID, marker: String): app.keemobile.kotpass.models.Entry =
        app.keemobile.kotpass.models.Entry(
            uuid = uuid,
            times = fixedTime(),
            fields = app.keemobile.kotpass.models.EntryFields.of(
                "Title" to app.keemobile.kotpass.models.EntryValue.Plain(marker),
                "UserName" to app.keemobile.kotpass.models.EntryValue.Plain("KDX03B_USER"),
                "Password" to app.keemobile.kotpass.models.EntryValue.Encrypted(
                    EncryptedValue.fromString(FIXTURE_ENTRY_PASSWORD),
                ),
                "URL" to app.keemobile.kotpass.models.EntryValue.Plain(
                    "https://example.invalid/kdx03b",
                ),
                "Notes" to app.keemobile.kotpass.models.EntryValue.Plain(
                    "KDX03B_TEST_ONLY_NOTE",
                ),
            ),
        )

    private fun fixedTime(): app.keemobile.kotpass.models.TimeData =
        app.keemobile.kotpass.models.TimeData(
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
        check(revisionOf(Files.readAllBytes(path)) == expected) {
            "revision mismatch for $path"
        }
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
            throw IOException("atomic replacement is required for KDX-03-B", unsupported)
        }
    }

    private fun candidatePath(transactionId: String): Path =
        candidatesDir.resolve("candidate-$transactionId.kdbx")

    private fun recoveryPath(transactionId: String): Path =
        recoveryDir.resolve("recovery-$transactionId-base.kdbx")

    private fun historicalPath(index: Int): Path =
        historicalDir.resolve("$HISTORICAL_PREFIX$index.kdbx")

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

    private fun digestOf(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private class Kdx03bLockSignal(val stage: Kdx03bCredentialStage) : RuntimeException()

    private class Kdx03bMarkerMismatch(message: String) : RuntimeException(message)

    private companion object {
        const val SOURCE_FILE = "source.kdbx"
        const val CANDIDATES_DIR = "candidates"
        const val RECOVERY_DIR = "recovery"
        const val HISTORICAL_DIR = "historical"
        const val LEDGER_FILE = "ledger.properties"
        const val REGISTRATION_FILE = "registration.properties"
        const val PROJECTION_FILE = "projection.properties"
        const val HISTORICAL_PREFIX = "historical-"
        const val OLD_FIXTURE_PASSWORD = "kdx02-password-fixture"
        const val NEW_FIXTURE_PASSWORD = "{{SECRET_kdx03b_new}}"
        const val FIXTURE_ENTRY_PASSWORD = "{{SECRET_kdx03b_fixture}}"
        const val REVISION_MARKER = "KDX03B_REVISION"
        val FIXTURE_INSTANT: Instant = Instant.parse("2026-01-01T00:00:00Z")
        val EMPTY_REVISION = KeePassSourceRevision("", 0L)
    }
}

internal enum class Kdx03bCredentialStage {
    PREPARE,
    CANDIDATE_CREATE,
    CANDIDATE_VERIFY,
    SOURCE_WRITE,
    REGISTRATION_UPDATE,
    PROJECTION_FINALIZE,
}

internal enum class Kdx03bFaultBoundary {
    BEFORE,
    AFTER,
}

internal enum class Kdx03bFaultMode {
    LOCK,
    CANCEL,
    PROCESS_DEATH,
    FAIL,
}

internal data class Kdx03bFault(
    val stage: Kdx03bCredentialStage,
    val mode: Kdx03bFaultMode,
    val boundary: Kdx03bFaultBoundary = Kdx03bFaultBoundary.AFTER,
)

internal data class Kdx03bCredentialChangeRequest(
    val transactionId: String,
    val marker: String,
    val readOnly: Boolean = false,
    val fault: Kdx03bFault? = null,
)

internal sealed interface Kdx03bCredentialMaterial {
    data class Password(val value: String) : Kdx03bCredentialMaterial

    data class PasswordAndKeyFile(
        val password: String,
        val keyFile: ByteArray,
    ) : Kdx03bCredentialMaterial {
        override fun equals(other: Any?): Boolean =
            other is PasswordAndKeyFile &&
                password == other.password &&
                keyFile.contentEquals(other.keyFile)

        override fun hashCode(): Int = 31 * password.hashCode() + keyFile.contentHashCode()
    }

    data class KeyFileOnly(val keyFile: ByteArray) : Kdx03bCredentialMaterial {
        override fun equals(other: Any?): Boolean =
            other is KeyFileOnly && keyFile.contentEquals(other.keyFile)

        override fun hashCode(): Int = keyFile.contentHashCode()
    }
}

internal fun Kdx03bCredentialMaterial.toCredentials(): Credentials = when (this) {
    is Kdx03bCredentialMaterial.Password ->
        Credentials.from(EncryptedValue.fromString(value))
    is Kdx03bCredentialMaterial.PasswordAndKeyFile ->
        Credentials.from(EncryptedValue.fromString(password), keyFile)
    is Kdx03bCredentialMaterial.KeyFileOnly ->
        Credentials.from(keyFile)
}

internal data class Kdx03bStorageEntry(
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String,
    val plaintextMarkers: List<String>,
)

internal sealed interface Kdx03bCredentialChangeResult {
    data class Committed(
        val transactionId: String,
        val revision: KeePassSourceRevision,
        val registrationUpdated: Boolean,
        val projectionFinalized: Boolean,
    ) : Kdx03bCredentialChangeResult

    data class DurableNeedsRecovery(
        val transactionId: String,
        val revision: KeePassSourceRevision,
        val stage: Kdx03bCredentialStage,
        val registrationPending: Boolean,
        val projectionPending: Boolean,
        val recoveryRetained: Boolean,
        val candidateRetained: Boolean,
        val locked: Boolean,
    ) : Kdx03bCredentialChangeResult

    data class Aborted(
        val transactionId: String,
        val stage: Kdx03bCredentialStage,
        val reason: String,
    ) : Kdx03bCredentialChangeResult

    data class Locked(
        val transactionId: String,
        val stage: Kdx03bCredentialStage,
    ) : Kdx03bCredentialChangeResult

    data class ReadOnlyRejected(
        val transactionId: String,
    ) : Kdx03bCredentialChangeResult

    data class AlreadyCommitted(
        val transactionId: String,
        val revision: KeePassSourceRevision,
    ) : Kdx03bCredentialChangeResult
}

internal sealed interface Kdx03bRecoveryResult {
    data class Aborted(
        val transactionId: String,
        val revision: KeePassSourceRevision,
    ) : Kdx03bRecoveryResult

    data class Durable(
        val transactionId: String,
        val revision: KeePassSourceRevision,
        val registrationUpdated: Boolean,
        val projectionApplied: Boolean,
        val cleaned: Boolean,
    ) : Kdx03bRecoveryResult

    data class AlreadyApplied(
        val transactionId: String,
        val revision: KeePassSourceRevision,
        val cleaned: Boolean,
    ) : Kdx03bRecoveryResult

    data class Conflict(
        val transactionId: String,
        val expected: KeePassSourceRevision,
        val actual: KeePassSourceRevision,
        val retained: Boolean,
    ) : Kdx03bRecoveryResult

    data object NoRecovery : Kdx03bRecoveryResult
}

internal sealed interface Kdx03bRestoreResult {
    data class Restored(
        val transactionId: String,
        val revision: KeePassSourceRevision,
    ) : Kdx03bRestoreResult

    data object PermissionDenied : Kdx03bRestoreResult
    data object Locked : Kdx03bRestoreResult
    data object MissingRecovery : Kdx03bRestoreResult
    data object CorruptRecovery : Kdx03bRestoreResult
}

internal sealed interface Kdx03bReadOnlyLoadResult {
    data class Loaded(
        val revision: KeePassSourceRevision,
        val revisionMarkerCount: Int,
    ) : Kdx03bReadOnlyLoadResult

    data object InvalidCredential : Kdx03bReadOnlyLoadResult
    data object SourceUnavailable : Kdx03bReadOnlyLoadResult
    data object Locked : Kdx03bReadOnlyLoadResult
    data class CorruptSource(val reason: String) : Kdx03bReadOnlyLoadResult
}

internal sealed interface Kdx03bHistoricalCopyResult {
    data class Opened(
        val revision: KeePassSourceRevision,
        val unchanged: Boolean,
    ) : Kdx03bHistoricalCopyResult

    data class Rejected(
        val revision: KeePassSourceRevision,
        val unchanged: Boolean,
    ) : Kdx03bHistoricalCopyResult

    data object Missing : Kdx03bHistoricalCopyResult
}

internal class Kdx03bCancelledException(
    val stage: Kdx03bCredentialStage,
) : CancellationException("cancelled at $stage")

internal class Kdx03bSimulatedProcessDeath(
    val stage: Kdx03bCredentialStage,
) : RuntimeException("simulated process death at $stage")

internal class Kdx03bInterruptedAfterCommit(
    val stage: Kdx03bCredentialStage,
    cause: CancellationException,
    val ledger: Any?,
) : CancellationException("cancelled after commit at $stage") {
    init {
        initCause(cause)
    }
}

private enum class Kdx03bLedgerState {
    PREPARED,
    CANDIDATE_READY,
    VERIFIED,
    INTENT,
    DURABLE,
    REGISTERED,
    APPLIED,
    ABORTED,
    CONFLICT,
    RESTORED,
}

private data class Kdx03bLedger(
    val transactionId: String,
    val markerDigest: String,
    val baseRevision: KeePassSourceRevision,
    val candidateRevision: KeePassSourceRevision?,
    val state: Kdx03bLedgerState,
    val candidateFile: String?,
    val recoveryFile: String?,
    val sourceTempFile: String?,
)

private data class Kdx03bRegistration(
    val transactionId: String,
    val credentialFingerprint: String,
    val sourceRevision: String,
)
