package takagi.ru.monica.keepass.kdx05b

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.TimeData
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCreateCommit
import takagi.ru.monica.keepass.ActiveVaultContentFields
import takagi.ru.monica.keepass.ActiveVaultCreateDraft
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultKdbxCreatePort
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultLegacyStateSnapshot
import takagi.ru.monica.keepass.ActiveVaultLegacyStateSource
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.ActiveVaultWritableKind
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.utils.KeePassCodecSupport

/**
 * KDX-05-B fictional fixtures.
 *
 * All titles, passwords and note bodies below are invented. The KDBX is
 * generated at test runtime from the existing KDX-05-A fixture, so the committed
 * tree carries no binary sample and no real user content.
 */
internal object Kdx05bFixture {
    const val PASSWORD = Kdx05aFixture.PASSWORD
    const val DATABASE_ID = Kdx05aFixture.DATABASE_ID
    const val OTHER_DATABASE_ID = Kdx05aFixture.OTHER_DATABASE_ID
    const val ACTIVE_FILE = "kdx05b-active.kdbx"

    const val NEW_PASSWORD_TITLE = "KDX05B_WRITTEN_PASSWORD"
    const val NEW_PASSWORD_USER = "KDX05B_WRITTEN_USER"
    const val NEW_PASSWORD_SECRET = "kdx05b-written-secret"
    const val NEW_PASSWORD_URL = "https://example.invalid/kdx05b"
    const val NEW_PASSWORD_NOTE = "KDX05B_WRITTEN_PASSWORD_NOTE"

    const val NEW_NOTE_TITLE = "KDX05B_WRITTEN_NOTE"
    const val NEW_NOTE_BODY = "KDX05B_WRITTEN_NOTE_BODY_SENTINEL"

    const val EMBEDDED_NOTE_FIELD = "monica.content.wallet.note"
    const val EMBEDDED_BANK_CARD_FIELD = "monica.content.wallet.bank_card"
    const val EMBEDDED_NOTE_VALUE = "{\"version\":1,\"id\":\"kdx05b-embedded-note\"}"

    fun newPasswordDraft(): ActiveVaultCreateDraft = ActiveVaultCreateDraft(
        kind = ActiveVaultWritableKind.PASSWORD,
        title = NEW_PASSWORD_TITLE,
        userName = NEW_PASSWORD_USER,
        password = NEW_PASSWORD_SECRET,
        url = NEW_PASSWORD_URL,
        notes = NEW_PASSWORD_NOTE,
    )

    fun newNoteDraft(): ActiveVaultCreateDraft = ActiveVaultCreateDraft(
        kind = ActiveVaultWritableKind.NOTE,
        title = NEW_NOTE_TITLE,
        notes = NEW_NOTE_BODY,
    )

    fun fileSource(
        file: File,
        databaseId: Long = DATABASE_ID,
    ): ActiveVaultSource = ActiveVaultSource(
        databaseId = databaseId,
        sourceId = "kdx05b:${file.name}",
        bytesReader = { runCatching { Files.readAllBytes(file.toPath()) }.getOrNull() },
    )

    fun open(
        authority: ActiveVaultAccessAuthority,
        file: File,
        databaseId: Long = DATABASE_ID,
        password: String = PASSWORD,
    ): ActiveVaultLease {
        val session = when (
            val opened = authority.open(
                ActiveVaultOpenRequest(
                    source = fileSource(file, databaseId),
                    credential = ActiveVaultCredential.Password(password),
                )
            )
        ) {
            is ActiveVaultOpenResult.Opened -> opened.session
            is ActiveVaultOpenResult.Failed -> error("Expected open success, got ${opened.failure}")
        }
        return when (
            val granted = authority.requestMainLease(
                session,
                ActiveVaultCaller("kdx05b-home", "takagi.ru.monica"),
            )
        ) {
            is ActiveVaultLeaseResult.Granted -> granted.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${granted.failure}")
        }
    }

    /** Active KDBX plus embedded child slots on the existing password entry. */
    fun writeWithEmbeddedContent(directory: File): File {
        val bytes = Kdx05aFixture.activeBytes()
        val database = decodeBytes(bytes)
        val group = database.content.group
        val updatedEntries = group.entries.map { entry ->
            if (entry.fields["Title"]?.content == Kdx05aFixture.PASSWORD_TITLE) {
                entry.copy(
                    fields = entry.fields +
                        (EMBEDDED_NOTE_FIELD to EntryValue.Plain(EMBEDDED_NOTE_VALUE)) +
                        (EMBEDDED_BANK_CARD_FIELD to EntryValue.Plain("{\"version\":1}")),
                )
            } else {
                entry
            }
        }
        val updated = database.copy(
            content = database.content.copy(
                group = group.copy(entries = updatedEntries),
            ),
        )
        val file = File(directory, "kdx05b-embedded.kdbx")
        file.writeBytes(encodeDatabase(updated))
        return file
    }

    /** Two entries with one native UUID, used to prove ambiguity fails closed. */
    fun writeAmbiguous(directory: File): File {
        val database = decodeBytes(Kdx05aFixture.activeBytes())
        val group = database.content.group
        val first = group.entries.first()
        val duplicate = first.copy(
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("KDX05B_AMBIGUOUS_DUPLICATE"),
                "UserName" to EntryValue.Plain("KDX05B_AMBIGUOUS_USER"),
            ),
        )
        val updated = database.copy(
            content = database.content.copy(
                group = group.copy(entries = group.entries + duplicate),
            ),
        )
        val file = File(directory, "kdx05b-ambiguous.kdbx")
        file.writeBytes(encodeDatabase(updated))
        return file
    }

    fun decodeBytes(bytes: ByteArray): KeePassDatabase.Ver4x {
        val decoded = KeePassDatabase.decode(
            ByteArrayInputStream(bytes),
            Credentials.from(EncryptedValue.fromString(PASSWORD)),
            contentParser = KeePassCodecSupport.contentParser,
            cipherProviders = KeePassCodecSupport.cipherProviders,
        )
        return decoded as? KeePassDatabase.Ver4x
            ?: error("KDX-05-B fixtures are KDBX 4 databases")
    }

    fun encodeDatabase(database: KeePassDatabase): ByteArray =
        ByteArrayOutputStream().use { output ->
            database.encode(output, random = SecureRandom())
            output.toByteArray()
        }

    fun sha256(file: File): String = sha256(Files.readAllBytes(file.toPath()))

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
}

internal sealed interface Kdx05bCommitBehavior {
    data object Normal : Kdx05bCommitBehavior
    data class Refuse(val failure: ActiveVaultFailure) : Kdx05bCommitBehavior
    data object DurableNeedsRecovery : Kdx05bCommitBehavior
    data class DuplicateUuid(val uuid: String) : Kdx05bCommitBehavior
    data class ForeignDatabase(val databaseId: Long) : Kdx05bCommitBehavior
    data object StaleRevision : Kdx05bCommitBehavior
    data object FailWithException : Kdx05bCommitBehavior
}

/**
 * Test-only KDBX create port.
 *
 * It writes the real encrypted KDBX format through the real codec and an atomic
 * replace. It never touches Room, preferences or legacy files.
 */
internal class Kdx05bWritePort(
    private val file: File,
    private val password: String = Kdx05bFixture.PASSWORD,
    var behavior: Kdx05bCommitBehavior = Kdx05bCommitBehavior.Normal,
    private val uuidFor: (String) -> UUID = { title ->
        UUID.nameUUIDFromBytes("kdx05b:$title".toByteArray())
    },
) : ActiveVaultKdbxCreatePort {
    var attempts: Int = 0
        private set
    var commits: Int = 0
        private set
    var lastCommittedUuid: String? = null
        private set

    /** Optional hook used to inject a lifecycle signal between write and publication. */
    var afterCommit: (() -> Unit)? = null

    override suspend fun createRoot(
        lease: ActiveVaultLease,
        draft: ActiveVaultCreateDraft,
    ): ActiveVaultCreateCommit {
        attempts += 1
        return when (val current = behavior) {
            Kdx05bCommitBehavior.FailWithException ->
                throw IllegalStateException("KDX05B_INJECTED_COMMIT_FAILURE")

            is Kdx05bCommitBehavior.Refuse ->
                ActiveVaultCreateCommit.NotCommitted(current.failure, "injected")

            is Kdx05bCommitBehavior.DuplicateUuid -> ActiveVaultCreateCommit.Committed(
                databaseId = lease.databaseId,
                nativeUuid = current.uuid,
                sourceRevision = "kdx05b-duplicate-revision",
            )

            is Kdx05bCommitBehavior.ForeignDatabase -> {
                val committed = commit(draft, lease, uuidFor(draft.title))
                    ?: return ActiveVaultCreateCommit.NotCommitted(
                        ActiveVaultFailure.SourceChanged,
                        "fixture-source-changed",
                    )
                ActiveVaultCreateCommit.Committed(
                    databaseId = current.databaseId,
                    nativeUuid = committed.first,
                    sourceRevision = committed.second,
                )
            }

            Kdx05bCommitBehavior.StaleRevision -> {
                val committed = commit(draft, lease, uuidFor(draft.title))
                    ?: return ActiveVaultCreateCommit.NotCommitted(
                        ActiveVaultFailure.SourceChanged,
                        "fixture-source-changed",
                    )
                ActiveVaultCreateCommit.Committed(
                    databaseId = lease.databaseId,
                    nativeUuid = committed.first,
                    sourceRevision = lease.sourceRevision,
                )
            }

            Kdx05bCommitBehavior.DurableNeedsRecovery -> {
                val committed = commit(draft, lease, uuidFor(draft.title))
                    ?: return ActiveVaultCreateCommit.NotCommitted(
                        ActiveVaultFailure.SourceChanged,
                        "fixture-source-changed",
                    )
                ActiveVaultCreateCommit.DurableNeedsRecovery(
                    databaseId = lease.databaseId,
                    nativeUuid = committed.first,
                    sourceRevision = committed.second,
                    cause = "injected-recovery",
                )
            }

            Kdx05bCommitBehavior.Normal -> {
                val committed = commit(draft, lease, uuidFor(draft.title))
                    ?: return ActiveVaultCreateCommit.NotCommitted(
                        ActiveVaultFailure.SourceChanged,
                        "fixture-source-changed",
                    )
                ActiveVaultCreateCommit.Committed(
                    databaseId = lease.databaseId,
                    nativeUuid = committed.first,
                    sourceRevision = committed.second,
                )
            }
        }
    }

    private fun commit(
        draft: ActiveVaultCreateDraft,
        lease: ActiveVaultLease,
        uuid: UUID,
    ): Pair<String, String>? {
        val currentBytes = Files.readAllBytes(file.toPath())
        if (Kdx05bFixture.sha256(currentBytes) != lease.sourceRevision) {
            return null
        }
        val database = Kdx05bFixture.decodeBytes(currentBytes)
        val group = database.content.group
        val updated = database.copy(
            content = database.content.copy(
                group = group.copy(entries = group.entries + entry(uuid, draft)),
            ),
        )
        val encoded = Kdx05bFixture.encodeDatabase(updated)
        writeAtomically(encoded)
        commits += 1
        lastCommittedUuid = uuid.toString()
        afterCommit?.invoke()
        return uuid.toString() to Kdx05bFixture.sha256(encoded)
    }

    private fun entry(uuid: UUID, draft: ActiveVaultCreateDraft): Entry {
        val fields = when (draft.kind) {
            ActiveVaultWritableKind.PASSWORD -> arrayOf(
                "Title" to EntryValue.Plain(draft.title),
                "UserName" to EntryValue.Plain(draft.userName),
                "Password" to EntryValue.Encrypted(EncryptedValue.fromString(draft.password)),
                "URL" to EntryValue.Plain(draft.url),
                "Notes" to EntryValue.Plain(draft.notes),
            )
            ActiveVaultWritableKind.NOTE -> arrayOf(
                "Title" to EntryValue.Plain(draft.title),
                "MonicaItemType" to EntryValue.Plain("NOTE"),
                "Notes" to EntryValue.Plain(draft.notes),
            )
            ActiveVaultWritableKind.TOTP ->
                ActiveVaultContentFields.createFields(draft).toTypedArray()
            ActiveVaultWritableKind.BANK_CARD,
            ActiveVaultWritableKind.DOCUMENT,
            ActiveVaultWritableKind.BILLING_ADDRESS,
            ActiveVaultWritableKind.PAYMENT_ACCOUNT ->
                ActiveVaultContentFields.createFields(draft).toTypedArray()
        }
        return Entry(
            uuid = uuid,
            times = entryTime(),
            fields = EntryFields.of(*fields),
        )
    }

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

    private fun entryTime(): TimeData = TimeData(
        creationTime = FIXTURE_TIME,
        lastAccessTime = FIXTURE_TIME,
        lastModificationTime = FIXTURE_TIME,
        locationChanged = FIXTURE_TIME,
        expiryTime = null,
        expires = false,
        usageCount = 0,
    )

    private companion object {
        val FIXTURE_TIME: Instant = Instant.parse("2026-01-01T00:00:00Z")
    }
}

/**
 * Test-only read-only legacy-state source. There is deliberately no mutation
 * method: a failed or successful write must leave the snapshot untouched.
 */
internal class Kdx05bLegacyStateSource(
    var snapshotValue: ActiveVaultLegacyStateSnapshot =
        ActiveVaultLegacyStateSnapshot(Kdx05bFixture.DATABASE_ID),
) : ActiveVaultLegacyStateSource {
    var snapshotCalls: Int = 0
        private set

    override suspend fun snapshot(databaseId: Long): ActiveVaultLegacyStateSnapshot {
        snapshotCalls += 1
        check(databaseId == snapshotValue.databaseId) {
            "Legacy snapshot requested for $databaseId but prepared for ${snapshotValue.databaseId}"
        }
        return snapshotValue
    }
}
