package takagi.ru.monica.keepass.kdx12

import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.database.modifiers.modifyBinaries
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.BinaryReference
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.Group
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import org.junit.rules.TemporaryFolder
import okio.ByteString.Companion.toByteString
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultAttachmentCommit
import takagi.ru.monica.keepass.ActiveVaultAttachmentIds
import takagi.ru.monica.keepass.ActiveVaultAttachmentMetadata
import takagi.ru.monica.keepass.ActiveVaultAttachmentMutationPort
import takagi.ru.monica.keepass.ActiveVaultAttachmentReader
import takagi.ru.monica.keepass.ActiveVaultAttachmentSnapshot
import takagi.ru.monica.keepass.ActiveVaultAttachmentWriteFailure
import takagi.ru.monica.keepass.ActiveVaultAttachmentWriteService
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultEntryMapper
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.KeePassNativeManagement
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bFixture

/**
 * KDX-12-A fictional fixtures.
 *
 * All names and bytes are invented, and the KDBX is generated at test runtime
 * through the real kotpass codec. No binary sample or user content is committed.
 */
internal object Kdx12Fixture {
    const val PASSWORD = Kdx05aFixture.PASSWORD
    const val DATABASE_ID = Kdx05aFixture.DATABASE_ID
    const val OTHER_DATABASE_ID = Kdx05aFixture.OTHER_DATABASE_ID
    const val ENTRY_TITLE = Kdx05aFixture.PASSWORD_TITLE

    const val TEXT_NAME = "kdx12-notes.txt"
    const val TEXT_MIME = "text/plain"
    const val TEXT_PLAINTEXT = "KDX12_TEXT_PLAINTEXT_MARKER_0192837465"
    const val IMAGE_NAME = "kdx12-diagram.png"
    const val IMAGE_MIME = "image/png"

    val textBytes: ByteArray = TEXT_PLAINTEXT.toByteArray(Charsets.UTF_8)
    val imageBytes: ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x4B, 0x44, 0x58, 0x31, 0x32, 0x2D, 0x50, 0x4E, 0x47,
    )

    fun uuid(title: String = ENTRY_TITLE): String = Kdx05aFixture.uuid(title)

    fun activeBytes(): ByteArray {
        val database = Kdx05bFixture.decodeBytes(Kdx05aFixture.activeBytes())
        val targetUuid = UUID.fromString(uuid())
        val group = database.content.group
        val updatedEntries = group.entries.map { entry ->
            if (entry.uuid == targetUuid) {
                entry.copy(
                    binaries = listOf(
                        BinaryReference(textBinary().hash, TEXT_NAME),
                        BinaryReference(imageBinary().hash, IMAGE_NAME),
                    ),
                )
            } else {
                entry
            }
        }
        return Kdx05bFixture.encodeDatabase(
            database
                .copy(content = database.content.copy(group = group.copy(entries = updatedEntries)))
                .modifyBinaries { pool ->
                    pool + (textBinary().hash to textBinary()) + (imageBinary().hash to imageBinary())
                }
        )
    }

    fun otherBytes(): ByteArray = Kdx05aFixture.otherBytes()

    fun writeActive(folder: TemporaryFolder, name: String = "kdx12-active.kdbx"): File =
        File(folder.root, name).also { it.writeBytes(activeBytes()) }

    fun writeOther(folder: TemporaryFolder, name: String = "kdx12-other.kdbx"): File =
        File(folder.root, name).also { it.writeBytes(otherBytes()) }

    fun decode(bytes: ByteArray): KeePassDatabase = Kdx05bFixture.decodeBytes(bytes)

    fun encode(database: KeePassDatabase): ByteArray = Kdx05bFixture.encodeDatabase(database)

    fun sha256(file: File): String = sha256(Files.readAllBytes(file.toPath()))

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    fun attachmentId(hashHex: String, fileName: String): String =
        ActiveVaultAttachmentIds.encode(hashHex, fileName)

    fun expectedId(bytes: ByteArray, fileName: String): String =
        attachmentId(sha256(bytes), fileName)

    private fun textBinary(): BinaryData =
        BinaryData.Uncompressed(false, textBytes).toCompressed()

    private fun imageBinary(): BinaryData =
        BinaryData.Uncompressed(true, imageBytes).toCompressed()
}

internal class Kdx12MutableClock(start: Long = 1_000L) : () -> Long {
    private var now = start
    override fun invoke(): Long = now

    fun advanceBy(millis: Long) {
        now += millis
    }
}

internal sealed interface Kdx12PortBehavior {
    data object Normal : Kdx12PortBehavior
    data object CommitWithoutWriting : Kdx12PortBehavior
    data object StaleRevision : Kdx12PortBehavior
    data class Refuse(val failure: ActiveVaultFailure) : Kdx12PortBehavior
}

/** Writes through the same kotpass mutation helpers as production, atomically. */
internal class Kdx12FakePort(
    private val file: File,
    var behavior: Kdx12PortBehavior = Kdx12PortBehavior.Normal,
) : ActiveVaultAttachmentMutationPort {
    var addCalls: Int = 0
        private set
    var replaceCalls: Int = 0
        private set
    var removeCalls: Int = 0
        private set
    var commits: Int = 0
        private set

    override suspend fun add(
        lease: ActiveVaultLease,
        entryUuid: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean,
    ): ActiveVaultAttachmentCommit = mutate(
        lease = lease,
        entryUuid = entryUuid,
        operation = { database, uuid ->
            KeePassNativeManagement.addAttachment(
                database = database,
                entryUuid = uuid,
                fileName = fileName,
                bytes = bytes,
                memoryProtection = memoryProtection,
                compressed = true,
            )
        },
        expectation = { snapshot, entry ->
            entry.attachments.firstOrNull {
                it.attachmentId == Kdx12Fixture.expectedId(bytes, fileName)
            }
        },
    ).also { addCalls += 1 }

    override suspend fun replace(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean,
    ): ActiveVaultAttachmentCommit = mutate(
        lease = lease,
        entryUuid = entryUuid,
        operation = { database, uuid ->
            val reference = ActiveVaultAttachmentIds.decode(attachmentId)
                ?: error("Invalid attachment reference")
            val removed = KeePassNativeManagement.deleteAttachment(
                database = database,
                entryUuid = uuid,
                hash = reference.hashHex.hexToBytes().toByteString(),
                currentName = reference.fileName,
            )
            KeePassNativeManagement.addAttachment(
                database = removed,
                entryUuid = uuid,
                fileName = fileName,
                bytes = bytes,
                memoryProtection = memoryProtection,
                compressed = true,
            )
        },
        expectation = { snapshot, entry ->
            entry.attachments.firstOrNull {
                it.attachmentId == Kdx12Fixture.expectedId(bytes, fileName)
            }
        },
    ).also { replaceCalls += 1 }

    override suspend fun remove(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
    ): ActiveVaultAttachmentCommit = mutate(
        lease = lease,
        entryUuid = entryUuid,
        operation = { database, uuid ->
            val reference = ActiveVaultAttachmentIds.decode(attachmentId)
                ?: error("Invalid attachment reference")
            KeePassNativeManagement.deleteAttachment(
                database = database,
                entryUuid = uuid,
                hash = reference.hashHex.hexToBytes().toByteString(),
                currentName = reference.fileName,
            )
        },
        expectation = { _, entry ->
            if (entry.attachments.any { it.attachmentId == attachmentId }) {
                error("Attachment still present after delete")
            }
            null
        },
    ).also { removeCalls += 1 }

    private fun mutate(
        lease: ActiveVaultLease,
        entryUuid: String,
        operation: (KeePassDatabase, UUID) -> KeePassDatabase,
        expectation: (ActiveVaultAttachmentSnapshot, ActiveVaultEntry) -> ActiveVaultAttachmentMetadata?,
    ): ActiveVaultAttachmentCommit {
        when (val current = behavior) {
            is Kdx12PortBehavior.Refuse -> return ActiveVaultAttachmentCommit.NotCommitted(
                current.failure,
                "injected",
            )
            Kdx12PortBehavior.CommitWithoutWriting -> {
                val entries = ActiveVaultEntryMapper.flatten(
                    Kdx12Fixture.decode(readBytes()),
                    lease.databaseId,
                )
                val entry = entries.firstOrNull {
                    it.uuid.equals(entryUuid, ignoreCase = true)
                } ?: return ActiveVaultAttachmentCommit.NotCommitted(
                    ActiveVaultFailure.EntryNotFound,
                    "entry-not-found",
                )
                val snapshot = ActiveVaultAttachmentSnapshot(
                    databaseId = lease.databaseId,
                    sourceRevision = "kc12-noop-${lease.sourceRevision}",
                    entries = entries,
                    binaryPool = Kdx12Fixture.decode(readBytes()).binaries,
                )
                return ActiveVaultAttachmentCommit.Committed(
                    databaseId = lease.databaseId,
                    sourceRevision = snapshot.sourceRevision,
                    snapshot = snapshot,
                    entryUuid = entry.uuid,
                    attachment = expectation(snapshot, entry),
                )
            }
            Kdx12PortBehavior.StaleRevision -> {
                val currentBytes = readBytes()
                val database = Kdx12Fixture.decode(currentBytes)
                val uuid = UUID.fromString(entryUuid)
                val updated = operation(database, uuid)
                val encoded = Kdx12Fixture.encode(updated)
                writeAtomically(encoded)
                commits += 1
                return ActiveVaultAttachmentCommit.Committed(
                    databaseId = lease.databaseId,
                    sourceRevision = lease.sourceRevision,
                    snapshot = snapshot(encoded, lease.databaseId, lease.sourceRevision),
                    entryUuid = entryUuid,
                    attachment = null,
                )
            }
            Kdx12PortBehavior.Normal -> Unit
        }

        val currentBytes = readBytes()
        if (Kdx12Fixture.sha256(currentBytes) != lease.sourceRevision) {
            return ActiveVaultAttachmentCommit.NotCommitted(
                ActiveVaultFailure.SourceChanged,
                "fixture-source-changed",
            )
        }
        val database = Kdx12Fixture.decode(currentBytes)
        val uuid = UUID.fromString(entryUuid)
        val updated = operation(database, uuid)
        val encoded = Kdx12Fixture.encode(updated)
        writeAtomically(encoded)
        commits += 1

        val revision = Kdx12Fixture.sha256(encoded)
        val snapshot = snapshot(encoded, lease.databaseId, revision)
        val entry = snapshot.matching(entryUuid).singleOrNull()
            ?: return ActiveVaultAttachmentCommit.DurableNeedsRecovery(
                lease.databaseId,
                revision,
                "fixture-read-back-failed",
            )
        return ActiveVaultAttachmentCommit.Committed(
            databaseId = lease.databaseId,
            sourceRevision = revision,
            snapshot = snapshot,
            entryUuid = entry.uuid,
            attachment = expectation(snapshot, entry),
        )
    }

    private fun snapshot(
        bytes: ByteArray,
        databaseId: Long,
        revision: String,
    ): ActiveVaultAttachmentSnapshot {
        val database = Kdx12Fixture.decode(bytes)
        return ActiveVaultAttachmentSnapshot(
            databaseId = databaseId,
            sourceRevision = revision,
            entries = ActiveVaultEntryMapper.flatten(database, databaseId),
            binaryPool = database.binaries,
        )
    }

    private fun readBytes(): ByteArray = Files.readAllBytes(file.toPath())

    private fun writeAtomically(bytes: ByteArray) {
        val parent = file.parentFile ?: error("Fixture file has no parent directory")
        val temp = File.createTempFile("${file.name}.", ".tmp", parent)
        try {
            FileOutputStream(temp).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            try {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun String.hexToBytes(): ByteArray {
        require(length % 2 == 0) { "Invalid hex length" }
        return ByteArray(length / 2) { index ->
            substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }
}

internal class Kdx12Harness(
    private val folder: TemporaryFolder,
    val file: File = Kdx12Fixture.writeActive(folder),
    readOnly: Boolean = false,
    val clock: Kdx12MutableClock = Kdx12MutableClock(),
) {
    val authority = ActiveVaultAccessAuthority(
        clock = clock,
        sessionTimeoutMillis = 10 * 60 * 1000L,
        backgroundTimeoutMillis = 10 * 60 * 1000L,
    )
    val port = Kdx12FakePort(file)
    val service = ActiveVaultAttachmentWriteService(authority, port)
    val reader = ActiveVaultAttachmentReader(authority)

    private var session: ActiveVaultSession? = null
    private var lease: ActiveVaultLease? = null

    init {
        open(readOnly = readOnly)
    }

    fun currentSession(): ActiveVaultSession = session ?: error("No live session")
    fun currentLease(): ActiveVaultLease = lease ?: error("No live lease")

    fun open(
        password: String = Kdx12Fixture.PASSWORD,
        readOnly: Boolean = false,
        sourceFile: File = file,
        databaseId: Long = Kdx12Fixture.DATABASE_ID,
    ): ActiveVaultLease {
        val source = ActiveVaultSource(
            databaseId = databaseId,
            sourceId = "kdx12:${sourceFile.name}",
            readOnly = readOnly,
            bytesReader = { runCatching { Files.readAllBytes(sourceFile.toPath()) }.getOrNull() },
        )
        val opened = when (
            val result = authority.open(
                ActiveVaultOpenRequest(
                    source = source,
                    credential = ActiveVaultCredential.Password(password),
                )
            )
        ) {
            is ActiveVaultOpenResult.Opened -> result.session
            is ActiveVaultOpenResult.Failed -> error("Expected open success, got ${result.failure}")
        }
        session = opened
        return newLease()
    }

    fun newLease(): ActiveVaultLease {
        val active = session ?: error("No live session")
        val granted = when (
            val result = authority.requestScopedLease(
                session = active,
                requestId = UUID.randomUUID().toString(),
                purpose = ActiveVaultPurpose.ATTACHMENT,
                caller = caller(),
                ttlMillis = 5 * 60 * 1000L,
            )
        ) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${result.failure}")
        }
        lease = granted
        return granted
    }

    fun rebase(
        lease: ActiveVaultLease,
        snapshot: ActiveVaultAttachmentSnapshot,
    ): ActiveVaultAttachmentWriteFailure? =
        when (
            val result = authority.rebaseAfterCommittedWrite(
                lease = lease,
                committedRevision = snapshot.sourceRevision,
                entries = snapshot.entries,
                attachments = snapshot,
            )
        ) {
            is ActiveVaultOpenResult.Opened -> {
                session = result.session
                null
            }
            is ActiveVaultOpenResult.Failed -> when (result.failure) {
                ActiveVaultFailure.Locked,
                ActiveVaultFailure.Expired,
                ActiveVaultFailure.UnknownLease -> ActiveVaultAttachmentWriteFailure.Locked
                ActiveVaultFailure.SourceChanged -> ActiveVaultAttachmentWriteFailure.SourceChanged
                ActiveVaultFailure.ReadOnly -> ActiveVaultAttachmentWriteFailure.ReadOnly
                ActiveVaultFailure.CrossVaultRejected ->
                    ActiveVaultAttachmentWriteFailure.CrossVaultRejected
                else -> ActiveVaultAttachmentWriteFailure.VerificationFailed
            }
        }

    fun caller(): ActiveVaultCaller = ActiveVaultCaller(
        callerId = "kdx12-tests",
        processName = "kdx12-tests",
    )

    fun detail(lease: ActiveVaultLease = currentLease(), uuid: String = Kdx12Fixture.uuid()):
        ActiveVaultEntry {
        return when (val result = authority.detail(lease, uuid)) {
            is takagi.ru.monica.keepass.ActiveVaultReadResult.Success -> result.value
            is takagi.ru.monica.keepass.ActiveVaultReadResult.Failure ->
                error("Expected detail, got ${result.failure}")
        }
    }

    fun tempFiles(): List<File> =
        folder.root.walkTopDown().filter { it.isFile }.toList()
}
