package takagi.ru.monica.keepass.kdx06b

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCommittedSnapshot
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultContentIndexRow
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultCreateCommit
import takagi.ru.monica.keepass.ActiveVaultCreateDraft
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultEntryMapper
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultKdbxCreatePort
import takagi.ru.monica.keepass.ActiveVaultKdbxMutationPort
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultMutationCommit
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultPasswordWriteService
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.KeePassNativeDeleteMode
import takagi.ru.monica.keepass.KeePassNativeManagement
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bLegacyStateSource

/**
 * KDX-06-B fictional fixtures.
 *
 * All titles, passwords and note bodies are invented. The KDBX is generated at
 * test runtime through the real kotpass codec; no binary sample or real user
 * content is committed.
 */
internal object Kdx06bFixture {
    const val PASSWORD = Kdx05aFixture.PASSWORD
    const val DATABASE_ID = Kdx05aFixture.DATABASE_ID
    const val OTHER_DATABASE_ID = Kdx05aFixture.OTHER_DATABASE_ID

    const val NEW_TITLE = "KDX06B_CREATED_PASSWORD"
    const val NEW_USER = "KDX06B_CREATED_USER"
    const val NEW_SECRET = "kdx06b-created-secret"
    const val NEW_URL = "https://example.invalid/kdx06b"
    const val NEW_NOTE = "KDX06B_CREATED_NOTE"

    const val UPDATED_TITLE = "KDX06B_UPDATED_TITLE"
    const val UPDATED_USER = "KDX06B_UPDATED_USER"
    const val UPDATED_SECRET = "kdx06b-updated-secret"

    const val LEGACY_BOUND_NOTE_FIELD = "LegacyBoundNoteId"
    const val LEGACY_BOUND_NOTE_VALUE = "kdx06b-legacy-bound-note"

    fun newDraft(): ActiveVaultPasswordDraft = ActiveVaultPasswordDraft(
        title = NEW_TITLE,
        userName = NEW_USER,
        password = NEW_SECRET,
        url = NEW_URL,
        notes = NEW_NOTE,
    )

    fun updatedDraft(): ActiveVaultPasswordDraft = ActiveVaultPasswordDraft(
        title = UPDATED_TITLE,
        userName = UPDATED_USER,
        password = UPDATED_SECRET,
        url = NEW_URL,
        notes = NEW_NOTE,
    )

    fun writeActive(folder: TemporaryFolder, name: String = "kdx06b-active.kdbx"): File =
        File(folder.root, name).also { file -> file.writeBytes(Kdx05aFixture.activeBytes()) }

    fun writeWithCustomField(
        folder: TemporaryFolder,
        name: String = "kdx06b-bound-note.kdbx",
    ): File {
        val database = decode(Kdx05aFixture.activeBytes())
        val group = database.content.group
        val updatedEntries = group.entries.map { entry ->
            if (entry.fields["Title"]?.content == Kdx05aFixture.PASSWORD_TITLE) {
                entry.copy(
                    fields = entry.fields +
                        (LEGACY_BOUND_NOTE_FIELD to EntryValue.Plain(LEGACY_BOUND_NOTE_VALUE)),
                )
            } else {
                entry
            }
        }
        return File(folder.root, name).also { file ->
            file.writeBytes(
                encode(
                    database.copy(
                        content = database.content.copy(
                            group = group.copy(entries = updatedEntries),
                        ),
                    )
                )
            )
        }
    }

    /** Imported entries may have no Title; the UI falls back to the URL host. */
    fun writeBlankTitled(
        folder: TemporaryFolder,
        name: String = "kdx06b-blank-title.kdbx",
    ): File {
        val database = decode(Kdx05aFixture.activeBytes())
        val group = database.content.group
        val updatedEntries = group.entries.map { entry ->
            if (entry.fields["Title"]?.content == Kdx05aFixture.PASSWORD_TITLE) {
                entry.copy(fields = entry.fields + ("Title" to EntryValue.Plain("")))
            } else {
                entry
            }
        }
        return File(folder.root, name).also { file ->
            file.writeBytes(
                encode(
                    database.copy(
                        content = database.content.copy(
                            group = group.copy(entries = updatedEntries),
                        ),
                    )
                )
            )
        }
    }

    fun writeAmbiguous(
        folder: TemporaryFolder,
        name: String = "kdx06b-ambiguous.kdbx",
    ): File {
        val database = decode(Kdx05aFixture.activeBytes())
        val group = database.content.group
        val first = group.entries.first()
        val duplicate = first.copy(
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("KDX06B_AMBIGUOUS_DUPLICATE"),
                "UserName" to EntryValue.Plain("KDX06B_AMBIGUOUS_USER"),
            ),
        )
        return File(folder.root, name).also { file ->
            file.writeBytes(
                encode(
                    database.copy(
                        content = database.content.copy(
                            group = group.copy(entries = group.entries + duplicate),
                        ),
                    )
                )
            )
        }
    }

    fun decode(bytes: ByteArray): KeePassDatabase.Ver4x =
        Kdx05bFixture.decodeBytes(bytes)

    fun encode(database: KeePassDatabase): ByteArray =
        Kdx05bFixture.encodeDatabase(database)

    fun sha256(file: File): String = Kdx05bFixture.sha256(file)

    fun sha256(bytes: ByteArray): String = Kdx05bFixture.sha256(bytes)

    fun key(title: String, databaseId: Long = DATABASE_ID): String = requireNotNull(
        ActiveVaultContentId.of(databaseId, Kdx05aFixture.uuid(title))
    ).uiKey

    fun rows(harness: Kdx06bHarness): List<ActiveVaultContentIndexRow> {
        val reader = ActiveVaultContentReader(harness.authority)
        val snapshot = reader.snapshot(harness.currentLease())
        return when (snapshot) {
            is ActiveVaultReadResult.Success -> snapshot.value.rows
            is ActiveVaultReadResult.Failure -> error("Expected rows, got ${snapshot.failure}")
        }
    }
}

internal class Kdx06bMutableClock(start: Long = 1_000L) : () -> Long {
    private var now = start
    override fun invoke(): Long = now
    fun advanceBy(millis: Long) {
        now += millis
    }
}

internal class Kdx06bHarness(
    folder: TemporaryFolder,
    val file: File = Kdx06bFixture.writeActive(folder),
    readOnly: Boolean = false,
    val clock: Kdx06bMutableClock = Kdx06bMutableClock(),
) {
    val authority = ActiveVaultAccessAuthority(
        clock = clock,
        sessionTimeoutMillis = 10 * 60 * 1000L,
        backgroundTimeoutMillis = 10 * 60 * 1000L,
    )
    val legacyState = Kdx05bLegacyStateSource()
    val port = Kdx06bWritePort(file)
    val service = ActiveVaultPasswordWriteService(
        authority = authority,
        legacyStateSource = legacyState,
        createPort = port,
        mutationPort = port,
    )

    private var lease: ActiveVaultLease? = null

    init {
        open(readOnly = readOnly)
    }

    fun currentLease(): ActiveVaultLease =
        lease ?: error("KDX-06-B harness has no live lease")

    fun open(
        password: String = Kdx06bFixture.PASSWORD,
        readOnly: Boolean? = null,
    ): ActiveVaultLease {
        val source = ActiveVaultSource(
            databaseId = Kdx06bFixture.DATABASE_ID,
            sourceId = "kdx06b:${file.name}",
            readOnly = readOnly ?: false,
            bytesReader = { runCatching { Files.readAllBytes(file.toPath()) }.getOrNull() },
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
        val granted = when (
            val result = authority.requestMainLease(opened, caller())
        ) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${result.failure}")
        }
        lease = granted
        return granted
    }

    suspend fun create(
        draft: ActiveVaultPasswordDraft = Kdx06bFixture.newDraft(),
        rebase: Boolean = true,
    ): VaultWriteOutcome = mutate(rebase) { lease, onCommitted ->
        service.create(lease, draft, onCommitted)
    }

    suspend fun update(
        uiKey: String,
        draft: ActiveVaultPasswordDraft,
        rebase: Boolean = true,
    ): VaultWriteOutcome = mutate(rebase) { lease, onCommitted ->
        service.update(lease, uiKey, draft, onCommitted)
    }

    suspend fun delete(
        uiKey: String,
        rebase: Boolean = true,
    ): VaultWriteOutcome = mutate(rebase) { lease, onCommitted ->
        service.delete(lease, uiKey, onCommitted)
    }

    private suspend fun mutate(
        rebase: Boolean,
        block: suspend (
            ActiveVaultLease,
            suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure?,
        ) -> VaultWriteOutcome,
    ): VaultWriteOutcome {
        val current = currentLease()
        val onCommitted: suspend (String, List<ActiveVaultEntry>) -> ActiveVaultWriteIdentityFailure? =
            { revision, entries ->
                if (!rebase) {
                    null
                } else {
                    when (
                        val rebased = authority.rebaseAfterCommittedWrite(
                            current,
                            revision,
                            entries,
                        )
                    ) {
                        is ActiveVaultOpenResult.Opened -> {
                            lease = when (
                                val granted = authority.requestMainLease(
                                    rebased.session,
                                    caller(),
                                )
                            ) {
                                is ActiveVaultLeaseResult.Granted -> granted.lease
                                is ActiveVaultLeaseResult.Failed ->
                                    error("Expected post-rebase lease, got ${granted.failure}")
                            }
                            null
                        }
                        is ActiveVaultOpenResult.Failed -> rebased.failure.toWriteFailure()
                    }
                }
            }
        return block(current, onCommitted)
    }

    fun caller(): ActiveVaultCaller =
        ActiveVaultCaller(callerId = "kdx06b-home", processName = "takagi.ru.monica")
}

private fun ActiveVaultFailure.toWriteFailure(): ActiveVaultWriteIdentityFailure = when (this) {
    ActiveVaultFailure.Locked,
    ActiveVaultFailure.Expired,
    ActiveVaultFailure.UnknownLease,
    ActiveVaultFailure.RequestCompleted,
    ActiveVaultFailure.RequestCancelled -> ActiveVaultWriteIdentityFailure.Locked
    ActiveVaultFailure.SourceChanged -> ActiveVaultWriteIdentityFailure.SourceChanged
    ActiveVaultFailure.ReadOnly -> ActiveVaultWriteIdentityFailure.ReadOnly
    ActiveVaultFailure.CrossVaultRejected -> ActiveVaultWriteIdentityFailure.CrossVaultRejected
    ActiveVaultFailure.SourceUnavailable,
    ActiveVaultFailure.CorruptedSource -> ActiveVaultWriteIdentityFailure.VerificationFailed
    else -> ActiveVaultWriteIdentityFailure.Denied
}

/** Test-only KDBX port using the real codec and an atomic replace. */
internal class Kdx06bWritePort(
    private val file: File,
    private val password: String = Kdx06bFixture.PASSWORD,
    var behavior: Kdx06bBehavior = Kdx06bBehavior.Normal,
) : ActiveVaultKdbxCreatePort, ActiveVaultKdbxMutationPort {
    var createAttempts: Int = 0
        private set
    var updateAttempts: Int = 0
        private set
    var deleteAttempts: Int = 0
        private set
    var commits: Int = 0
        private set
    var lastCreatedUuid: String? = null
        private set

    override suspend fun createRoot(
        lease: ActiveVaultLease,
        draft: ActiveVaultCreateDraft,
    ): ActiveVaultCreateCommit {
        createAttempts += 1
        val currentBytes = readBytes()
        if (Kdx06bFixture.sha256(currentBytes) != lease.sourceRevision) {
            return ActiveVaultCreateCommit.NotCommitted(
                ActiveVaultFailure.SourceChanged,
                "fixture-source-changed",
            )
        }
        when (val current = behavior) {
            Kdx06bBehavior.FailWithException ->
                throw IllegalStateException("KDX06B_INJECTED_COMMIT_FAILURE")
            is Kdx06bBehavior.Refuse ->
                return ActiveVaultCreateCommit.NotCommitted(current.failure, "injected")
            Kdx06bBehavior.StaleRevision ->
                return ActiveVaultCreateCommit.Committed(
                    databaseId = lease.databaseId,
                    nativeUuid = UUID.randomUUID().toString(),
                    sourceRevision = lease.sourceRevision,
                )
            Kdx06bBehavior.DuplicateUuid -> {
                val existing = Kdx06bFixture.decode(currentBytes)
                    .content.group.entries.first().uuid.toString()
                // Report a committed identity that already existed. The service
                // must reject it before publishing, so no second entry is written.
                return ActiveVaultCreateCommit.Committed(
                    databaseId = lease.databaseId,
                    nativeUuid = existing,
                    sourceRevision = lease.sourceRevision + "-duplicate",
                )
            }
            Kdx06bBehavior.WrongFields ->
                return ActiveVaultCreateCommit.Committed(
                    databaseId = lease.databaseId,
                    nativeUuid = UUID.randomUUID().toString(),
                    sourceRevision = lease.sourceRevision + "-mismatch",
                )
            Kdx06bBehavior.DeleteNoop,
            Kdx06bBehavior.MoveToRecycleBin,
            Kdx06bBehavior.FailUpdateWithException,
            Kdx06bBehavior.Normal -> Unit
        }

        val uuid = UUID.randomUUID()
        val encoded = commitCreate(currentBytes, draft, uuid, write = true)
        lastCreatedUuid = uuid.toString()
        return ActiveVaultCreateCommit.Committed(
            databaseId = lease.databaseId,
            nativeUuid = uuid.toString(),
            sourceRevision = Kdx06bFixture.sha256(encoded),
        )
    }

    override suspend fun updateRoot(
        lease: ActiveVaultLease,
        nativeUuid: String,
        draft: ActiveVaultPasswordDraft,
    ): ActiveVaultMutationCommit {
        updateAttempts += 1
        val currentBytes = readBytes()
        if (Kdx06bFixture.sha256(currentBytes) != lease.sourceRevision) {
            return ActiveVaultMutationCommit.NotCommitted(
                ActiveVaultFailure.SourceChanged,
                "fixture-source-changed",
            )
        }
        when (val current = behavior) {
            Kdx06bBehavior.FailWithException ->
                throw IllegalStateException("KDX06B_INJECTED_COMMIT_FAILURE")
            Kdx06bBehavior.FailUpdateWithException ->
                throw IllegalStateException("KDX06B_INJECTED_UPDATE_FAILURE")
            is Kdx06bBehavior.Refuse ->
                return ActiveVaultMutationCommit.NotCommitted(current.failure, "injected")
            Kdx06bBehavior.DeleteNoop,
            Kdx06bBehavior.Normal -> Unit
            else -> Unit
        }
        val uuid = UUID.fromString(nativeUuid)
        val database = Kdx06bFixture.decode(currentBytes)
        val fields = draft.toFields().toMap()
        val updated = KeePassNativeManagement.updateEntryFields(database, uuid, fields)
        val encoded = Kdx06bFixture.encode(updated)
        writeAtomically(encoded)
        commits += 1
        val entries = ActiveVaultEntryMapper.flatten(
            Kdx06bFixture.decode(encoded),
            lease.databaseId,
        )
        val entry = entries.filter { it.uuid.equals(nativeUuid, ignoreCase = true) }
        if (entry.size != 1) {
            return ActiveVaultMutationCommit.DurableNeedsRecovery(
                lease.databaseId,
                Kdx06bFixture.sha256(encoded),
                "fixture-read-back-failed",
            )
        }
        return ActiveVaultMutationCommit.Committed(
            databaseId = lease.databaseId,
            sourceRevision = Kdx06bFixture.sha256(encoded),
            nativeUuid = nativeUuid,
            entries = entries,
        )
    }

    override suspend fun deleteRoot(
        lease: ActiveVaultLease,
        nativeUuid: String,
    ): ActiveVaultMutationCommit {
        deleteAttempts += 1
        val currentBytes = readBytes()
        if (Kdx06bFixture.sha256(currentBytes) != lease.sourceRevision) {
            return ActiveVaultMutationCommit.NotCommitted(
                ActiveVaultFailure.SourceChanged,
                "fixture-source-changed",
            )
        }
        when (val current = behavior) {
            Kdx06bBehavior.FailWithException,
            Kdx06bBehavior.FailUpdateWithException ->
                throw IllegalStateException("KDX06B_INJECTED_DELETE_FAILURE")
            is Kdx06bBehavior.Refuse ->
                return ActiveVaultMutationCommit.NotCommitted(current.failure, "injected")
            Kdx06bBehavior.Normal,
            Kdx06bBehavior.DeleteNoop -> Unit
            else -> Unit
        }
        val uuid = UUID.fromString(nativeUuid)
        val database = Kdx06bFixture.decode(currentBytes)
        val updated = when (behavior) {
            Kdx06bBehavior.DeleteNoop -> database
            Kdx06bBehavior.MoveToRecycleBin -> KeePassNativeManagement.deleteEntries(
                database = database,
                entryUuids = setOf(uuid),
                mode = KeePassNativeDeleteMode.RECYCLE_BIN,
            )
            else -> KeePassNativeManagement.deleteEntries(
                database = database,
                entryUuids = setOf(uuid),
                mode = KeePassNativeDeleteMode.PERMANENT,
            )
        }
        val encoded = Kdx06bFixture.encode(updated)
        writeAtomically(encoded)
        commits += 1
        val entries = ActiveVaultEntryMapper.flatten(
            Kdx06bFixture.decode(encoded),
            lease.databaseId,
        )
        return ActiveVaultMutationCommit.Committed(
            databaseId = lease.databaseId,
            sourceRevision = Kdx06bFixture.sha256(encoded),
            nativeUuid = null,
            entries = entries,
        )
    }

    override suspend fun committedSnapshot(
        databaseId: Long,
        sourceRevision: String,
    ): ActiveVaultCommittedSnapshot? {
        val bytes = readBytes()
        if (Kdx06bFixture.sha256(bytes) != sourceRevision) return null
        return ActiveVaultCommittedSnapshot(
            databaseId = databaseId,
            sourceRevision = sourceRevision,
            entries = ActiveVaultEntryMapper.flatten(
                Kdx06bFixture.decode(bytes),
                databaseId,
            ),
        )
    }

    private fun commitCreate(
        currentBytes: ByteArray,
        draft: ActiveVaultCreateDraft,
        uuid: UUID,
        write: Boolean,
    ): ByteArray {
        val database = Kdx06bFixture.decode(currentBytes)
        val updated = KeePassNativeManagement.createEntry(
            database = database,
            targetGroupUuid = database.content.group.uuid,
            fields = listOf(
                "Title" to EntryValue.Plain(draft.title),
                "UserName" to EntryValue.Plain(draft.userName),
                "Password" to EntryValue.Encrypted(EncryptedValue.fromString(draft.password)),
                "URL" to EntryValue.Plain(draft.url),
                "Notes" to EntryValue.Plain(draft.notes),
            ),
            entryUuid = uuid,
        )
        val encoded = Kdx06bFixture.encode(updated)
        if (write) {
            writeAtomically(encoded)
            commits += 1
        }
        return encoded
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

    private fun ActiveVaultPasswordDraft.toFields(): List<Pair<String, EntryValue>> {
        val fields = mutableListOf(
            "Title" to EntryValue.Plain(title),
            "UserName" to EntryValue.Plain(userName),
            "Password" to EntryValue.Encrypted(EncryptedValue.fromString(password)),
            "URL" to EntryValue.Plain(url),
            "Notes" to EntryValue.Plain(notes),
        )
        customFields
            .filter { field -> field.title.isNotBlank() }
            .forEach { field ->
                val value = if (field.isProtected) {
                    EntryValue.Encrypted(EncryptedValue.fromString(field.value))
                } else {
                    EntryValue.Plain(field.value)
                }
                fields += field.title to value
            }
        favorite?.let { value ->
            fields += "MonicaIsFavorite" to EntryValue.Plain(value.toString())
        }
        return fields
    }
}

internal sealed interface Kdx06bBehavior {
    data object Normal : Kdx06bBehavior
    data object FailWithException : Kdx06bBehavior
    data object FailUpdateWithException : Kdx06bBehavior
    data object StaleRevision : Kdx06bBehavior
    data object DuplicateUuid : Kdx06bBehavior
    data object WrongFields : Kdx06bBehavior
    data object DeleteNoop : Kdx06bBehavior
    data object MoveToRecycleBin : Kdx06bBehavior
    data class Refuse(val failure: ActiveVaultFailure) : Kdx06bBehavior
}

internal fun Kdx06bFixture.entryTitle(
    file: File,
    title: String,
): Entry? = Kdx06bFixture.decode(Files.readAllBytes(file.toPath()))
    .content.group
    .findEntry(title)

private fun Group.findEntry(title: String): Entry? {
    entries.firstOrNull { entry -> entry.fields["Title"]?.content == title }?.let { return it }
    groups.forEach { child -> child.findEntry(title)?.let { return it } }
    return null
}
