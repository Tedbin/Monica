package takagi.ru.monica.keepass.kdx08a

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
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.model.EmbeddedWalletContent
import takagi.ru.monica.data.model.NoteData
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCommittedSnapshot
import takagi.ru.monica.keepass.ActiveVaultContentFields
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultContentIndex
import takagi.ru.monica.keepass.ActiveVaultContentIndexRow
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultCreateCommit
import takagi.ru.monica.keepass.ActiveVaultCreateDraft
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultEntryMapper
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultHomeContentSession
import takagi.ru.monica.keepass.ActiveVaultKdbxCreatePort
import takagi.ru.monica.keepass.ActiveVaultKdbxMutationPort
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultMutationCommit
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultOtpDraft
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultPasswordWriteService
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.ActiveVaultWritableKind
import takagi.ru.monica.keepass.KeePassNativeDeleteMode
import takagi.ru.monica.keepass.KeePassNativeManagement
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bLegacyStateSource
import takagi.ru.monica.notes.domain.NoteContentCodec

/**
 * KDX-08-A fictional fixtures.
 *
 * All titles, OTP seeds, note bodies and account names are invented. The KDBX
 * is generated at test runtime through the real kotpass codec; no binary sample
 * or real user content is committed.
 */
internal object Kdx08aFixture {
    const val PASSWORD = Kdx05aFixture.PASSWORD
    const val DATABASE_ID = Kdx05aFixture.DATABASE_ID
    const val OTHER_DATABASE_ID = Kdx05aFixture.OTHER_DATABASE_ID
    const val OTHER_PASSWORD = Kdx05aFixture.OTHER_PASSWORD

    const val NOTE_TITLE = Kdx05aFixture.NOTE_TITLE
    const val NOTE_BODY = Kdx05aFixture.NOTE_BODY
    const val TOTP_TITLE = Kdx05aFixture.TOTP_TITLE
    const val TOTP_USER = Kdx05aFixture.TOTP_USER
    const val TOTP_SEED = Kdx05aFixture.TOTP_SEED

    const val NEW_NOTE_TITLE = "KDX08A_CREATED_NOTE"
    const val NEW_NOTE_BODY = "KDX08A_CREATED_NOTE_BODY_SENTINEL"
    const val UPDATED_NOTE_TITLE = "KDX08A_UPDATED_NOTE"
    const val UPDATED_NOTE_BODY = "KDX08A_UPDATED_NOTE_BODY_SENTINEL"

    const val NEW_OTP_TITLE = "KDX08A_CREATED_OTP"
    const val NEW_OTP_ACCOUNT = "KDX08A_CREATED_ACCOUNT"
    const val NEW_OTP_ISSUER = "KDX08A_CREATED_ISSUER"
    const val NEW_OTP_SECRET = "JBSWY3DPEHPK3PXQ"
    const val UPDATED_OTP_TITLE = "KDX08A_UPDATED_OTP"
    const val UPDATED_OTP_SECRET = "JBSWY3DPEHPK3PXR"

    const val HOTP_TITLE = "KDX08A_HOTP_ENTRY"
    const val HOTP_SECRET = "JBSWY3DPEHPK3PXS"
    const val EMBEDDED_NOTE_TITLE = "KDX08A_EMBEDDED_NOTE"
    const val EMBEDDED_NOTE_BODY = "KDX08A_EMBEDDED_BODY_SENTINEL"

    const val LEGACY_BOUND_NOTE_FIELD = "LegacyBoundNoteId"
    const val LEGACY_BOUND_NOTE_VALUE = "kdx08a-legacy-bound-note"

    fun writeActive(folder: TemporaryFolder, name: String = "kdx08a-active.kdbx"): File =
        File(folder.root, name).also { it.writeBytes(Kdx05aFixture.activeBytes()) }

    fun writeWithLegacyBinding(
        folder: TemporaryFolder,
        name: String = "kdx08a-bound-note.kdbx",
    ): File {
        val database = decode(Kdx05aFixture.activeBytes())
        val group = database.content.group
        val entries = group.entries.map { entry ->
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
                            group = group.copy(entries = entries),
                        ),
                    )
                )
            )
        }
    }

    fun writeWithHotpAndEmbeddedNote(
        folder: TemporaryFolder,
        name: String = "kdx08a-hotp-embedded.kdbx",
    ): File {
        val database = decode(Kdx05aFixture.activeBytes())
        val group = database.content.group
        val embedded = EmbeddedWalletContent.create(
            SecureItem(
                itemType = takagi.ru.monica.data.ItemType.NOTE,
                title = EMBEDDED_NOTE_TITLE,
                notes = "",
                itemData = NoteContentCodec.encode(EMBEDDED_NOTE_BODY).first,
            )
        ).encode()
        val entries = group.entries.map { entry ->
            if (entry.fields["Title"]?.content == Kdx05aFixture.PASSWORD_TITLE) {
                entry.copy(
                    fields = entry.fields +
                        ("monica.content.wallet.note" to EntryValue.Encrypted(
                            EncryptedValue.fromString(embedded)
                        )),
                )
            } else {
                entry
            }
        } + hotpEntry()
        return File(folder.root, name).also { file ->
            file.writeBytes(
                encode(
                    database.copy(
                        content = database.content.copy(
                            group = group.copy(entries = entries),
                        ),
                    )
                )
            )
        }
    }

    fun writeWithStaleOtpSidecar(
        folder: TemporaryFolder,
        name: String = "kdx08a-stale-otp.kdbx",
    ): File {
        val database = decode(Kdx05aFixture.activeBytes())
        val group = database.content.group
        val entries = group.entries.map { entry ->
            if (entry.fields["Title"]?.content == Kdx05aFixture.TOTP_TITLE) {
                entry.copy(
                    fields = entry.fields +
                        ("MonicaTotpData" to EntryValue.Encrypted(
                            EncryptedValue.fromString("KDX08A_LEGACY_SIDECAR_SECRET")
                        )),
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
                            group = group.copy(entries = entries),
                        ),
                    )
                )
            )
        }
    }

    fun noteDraft(
        title: String = NEW_NOTE_TITLE,
        body: String = NEW_NOTE_BODY,
    ): ActiveVaultPasswordDraft = ActiveVaultPasswordDraft(
        kind = ActiveVaultWritableKind.NOTE,
        title = title,
        notes = body,
    )

    fun otpDraft(
        title: String = NEW_OTP_TITLE,
        secret: String = NEW_OTP_SECRET,
        account: String = NEW_OTP_ACCOUNT,
        issuer: String = NEW_OTP_ISSUER,
    ): ActiveVaultPasswordDraft = ActiveVaultPasswordDraft(
        kind = ActiveVaultWritableKind.TOTP,
        title = title,
        userName = account,
        otp = ActiveVaultOtpDraft(
            secret = secret,
            issuer = issuer,
            accountName = account,
            otpType = OtpType.TOTP,
        ),
    )

    fun passwordDraft(
        title: String = "KDX08A_UPDATED_PASSWORD",
    ): ActiveVaultPasswordDraft = ActiveVaultPasswordDraft(
        kind = ActiveVaultWritableKind.PASSWORD,
        title = title,
        userName = "KDX08A_PASSWORD_USER",
        password = "kdx08a-password-secret",
        url = "https://example.invalid/kdx08a",
        notes = "KDX08A_PASSWORD_NOTE",
    )

    fun decode(bytes: ByteArray): KeePassDatabase.Ver4x = Kdx05bFixture.decodeBytes(bytes)

    fun encode(database: KeePassDatabase): ByteArray = Kdx05bFixture.encodeDatabase(database)

    fun sha256(file: File): String = Kdx05bFixture.sha256(file)

    fun sha256(bytes: ByteArray): String = Kdx05bFixture.sha256(bytes)

    fun key(title: String, databaseId: Long = DATABASE_ID): String = requireNotNull(
        ActiveVaultContentId.of(databaseId, Kdx05aFixture.uuid(title))
    ).uiKey

    fun rows(
        reader: ActiveVaultContentReader,
        lease: ActiveVaultLease,
        kind: ActiveVaultContentKind,
        query: String = "",
    ): List<ActiveVaultContentIndexRow> = when (
        val snapshot = reader.snapshot(lease)
    ) {
        is ActiveVaultReadResult.Failure -> error("Expected snapshot, got ${snapshot.failure}")
        is ActiveVaultReadResult.Success -> when (
            val result = reader.list(snapshot.value, lease, kind, query)
        ) {
            is ActiveVaultReadResult.Failure -> error("Expected rows, got ${result.failure}")
            is ActiveVaultReadResult.Success -> result.value
        }
    }

    fun session(
        reader: ActiveVaultContentReader,
        lease: ActiveVaultLease,
    ): ActiveVaultHomeContentSession = when (
        val created = ActiveVaultHomeContentSession.create(reader, lease, "KDX08A fixture")
    ) {
        is ActiveVaultReadResult.Failure -> error("Expected session, got ${created.failure}")
        is ActiveVaultReadResult.Success -> created.value
    }

    private fun hotpEntry(): Entry = Entry(
        uuid = UUID.fromString(Kdx05aFixture.uuid(HOTP_TITLE)),
        fields = EntryFields.of(
            "Title" to EntryValue.Plain(HOTP_TITLE),
            "UserName" to EntryValue.Plain("KDX08A_HOTP_ACCOUNT"),
            "OTP Type" to EntryValue.Plain("HOTP"),
            "HmacOtp-Secret-Base32" to EntryValue.Encrypted(
                EncryptedValue.fromString(HOTP_SECRET)
            ),
            "HmacOtp-Counter" to EntryValue.Plain("0"),
        ),
    )

    fun noteDataOf(entry: ActiveVaultEntry): NoteData? =
        ActiveVaultContentFields.decodeNoteData(entry.customFields["MonicaItemData"].orEmpty())
}

internal class Kdx08aHarness(
    folder: TemporaryFolder,
    val file: File = Kdx08aFixture.writeActive(folder),
    readOnly: Boolean = false,
) {
    val authority = ActiveVaultAccessAuthority()
    val legacyState = Kdx05bLegacyStateSource()
    val port = Kdx08aWritePort(file)
    val service = ActiveVaultPasswordWriteService(
        authority = authority,
        legacyStateSource = legacyState,
        createPort = port,
        mutationPort = port,
    )
    val reader = ActiveVaultContentReader(authority)

    private var lease: ActiveVaultLease? = null
    var session: ActiveVaultSession? = null
        private set

    init {
        open(readOnly = readOnly)
    }

    fun currentLease(): ActiveVaultLease = lease ?: error("KDX-08-A harness has no lease")

    fun requestHomeLease(): ActiveVaultLeaseResult {
        val current = session ?: return ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)
        return authority.requestMainLease(current, caller())
    }

    fun open(
        password: String = Kdx08aFixture.PASSWORD,
        databaseId: Long = Kdx08aFixture.DATABASE_ID,
        readOnly: Boolean? = null,
    ): ActiveVaultLease {
        val source = ActiveVaultSource(
            databaseId = databaseId,
            sourceId = "kdx08a:${file.name}:$databaseId",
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
        session = opened
        return granted
    }

    suspend fun create(
        draft: ActiveVaultPasswordDraft,
        rebase: Boolean = true,
    ): VaultWriteOutcome = mutate(rebase) { current, onCommitted ->
        service.create(current, draft, onCommitted)
    }

    suspend fun update(
        uiKey: String,
        draft: ActiveVaultPasswordDraft,
        rebase: Boolean = true,
    ): VaultWriteOutcome = mutate(rebase) { current, onCommitted ->
        service.update(current, uiKey, draft, onCommitted)
    }

    suspend fun delete(
        uiKey: String,
        kind: ActiveVaultWritableKind,
        rebase: Boolean = true,
    ): VaultWriteOutcome = mutate(rebase) { current, onCommitted ->
        service.delete(current, uiKey, onCommitted, kind)
    }

    suspend fun commitOtpBinding(
        targetUiKey: String?,
        sourceUiKey: String?,
        draft: ActiveVaultPasswordDraft,
        rebase: Boolean = true,
    ): VaultWriteOutcome = mutate(rebase) { current, onCommitted ->
        service.commitOtpBinding(current, targetUiKey, draft, sourceUiKey, onCommitted)
    }

    fun rows(
        kind: ActiveVaultContentKind,
        query: String = "",
    ): List<ActiveVaultContentIndexRow> = Kdx08aFixture.rows(reader, currentLease(), kind, query)

    fun index(): ActiveVaultContentIndex = when (
        val snapshot = reader.snapshot(currentLease())
    ) {
        is ActiveVaultReadResult.Failure -> error("Expected index, got ${snapshot.failure}")
        is ActiveVaultReadResult.Success -> snapshot.value
    }

    fun entry(uiKey: String): ActiveVaultEntry = when (
        val result = reader.detail(index(), currentLease(), uiKey)
    ) {
        is ActiveVaultReadResult.Failure -> error("Expected entry, got ${result.failure}")
        is ActiveVaultReadResult.Success -> result.value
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
                        val rebased = authority.rebaseAfterCommittedWrite(current, revision, entries)
                    ) {
                        is ActiveVaultOpenResult.Opened -> {
                            session = rebased.session
                            lease = when (
                                val granted = authority.requestMainLease(rebased.session, caller())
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
        ActiveVaultCaller(callerId = "kdx08a-home", processName = "takagi.ru.monica")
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

/** Test-only KDBX port using the production field builder and the real codec. */
internal class Kdx08aWritePort(
    private val file: File,
    private val password: String = Kdx08aFixture.PASSWORD,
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
    var failNextWith: Throwable? = null

    /** Simulates a committed artifact that cannot be re-read. */
    var failNextReadBack: Boolean = false

    /** Simulates a port that silently drops a field during an update. */
    var dropTitleOnUpdate: Boolean = false

    override suspend fun createRoot(
        lease: ActiveVaultLease,
        draft: ActiveVaultCreateDraft,
    ): ActiveVaultCreateCommit {
        createAttempts += 1
        failNextWith?.let { error ->
            failNextWith = null
            throw error
        }
        val currentBytes = readBytes()
        if (Kdx08aFixture.sha256(currentBytes) != lease.sourceRevision) {
            return ActiveVaultCreateCommit.NotCommitted(
                ActiveVaultFailure.SourceChanged,
                "fixture-source-changed",
            )
        }
        val database = Kdx08aFixture.decode(currentBytes)
        val uuid = UUID.randomUUID()
        val updated = KeePassNativeManagement.createEntry(
            database = database,
            targetGroupUuid = database.content.group.uuid,
            fields = ActiveVaultContentFields.createFields(draft),
            entryUuid = uuid,
        )
        val encoded = Kdx08aFixture.encode(updated)
        writeAtomically(encoded)
        commits += 1
        lastCreatedUuid = uuid.toString()
        return ActiveVaultCreateCommit.Committed(
            databaseId = lease.databaseId,
            nativeUuid = uuid.toString(),
            sourceRevision = Kdx08aFixture.sha256(encoded),
        )
    }

    override suspend fun updateRoot(
        lease: ActiveVaultLease,
        nativeUuid: String,
        draft: ActiveVaultPasswordDraft,
    ): ActiveVaultMutationCommit {
        updateAttempts += 1
        failNextWith?.let { error ->
            failNextWith = null
            throw error
        }
        val currentBytes = readBytes()
        if (Kdx08aFixture.sha256(currentBytes) != lease.sourceRevision) {
            return ActiveVaultMutationCommit.NotCommitted(
                ActiveVaultFailure.SourceChanged,
                "fixture-source-changed",
            )
        }
        val uuid = UUID.fromString(nativeUuid)
        val database = Kdx08aFixture.decode(currentBytes)
        val before = findEntry(database.content.group, uuid)
            ?: return ActiveVaultMutationCommit.NotCommitted(
                ActiveVaultFailure.EntryNotFound,
                "entry-not-found",
            )
        val fieldsToWrite = ActiveVaultContentFields.updateFields(draft).let { fields ->
            if (dropTitleOnUpdate) fields - "Title" else fields
        }
        val removeFields = ActiveVaultContentFields.removeFieldsFor(draft)
        // A password update may intentionally add/remove stack markers, so the
        // expected custom-field set follows the same remove-then-write plan as
        // the production bridge instead of assuming nothing may change.
        val preservedCustomFields = if (draft.kind == ActiveVaultWritableKind.PASSWORD) {
            val expected = linkedMapOf<String, String>()
            before.customFieldValues().forEach { (name, value) ->
                if (name !in removeFields) expected[name] = value
            }
            fieldsToWrite.forEach { (name, value) ->
                if (name !in setOf("Title", "UserName", "Password", "URL", "Notes")) {
                    expected[name] = value.content
                }
            }
            expected
        } else {
            null
        }
        val updated = KeePassNativeManagement.updateEntryFields(
            database = database,
            entryUuid = uuid,
            fields = fieldsToWrite,
            removeFields = removeFields,
        )
        val encoded = Kdx08aFixture.encode(updated)
        writeAtomically(encoded)
        commits += 1
        val entries = ActiveVaultEntryMapper.flatten(
            Kdx08aFixture.decode(encoded),
            lease.databaseId,
        )
        val entry = entries.singleOrNull { it.uuid.equals(nativeUuid, ignoreCase = true) }
            ?: return ActiveVaultMutationCommit.DurableNeedsRecovery(
                lease.databaseId,
                Kdx08aFixture.sha256(encoded),
                "fixture-read-back-failed",
            )
        if (!ActiveVaultContentFields.verify(entry, draft)) {
            return ActiveVaultMutationCommit.DurableNeedsRecovery(
                lease.databaseId,
                Kdx08aFixture.sha256(encoded),
                "fixture-verification-failed",
            )
        }
        if (preservedCustomFields != null && entry.customFields != preservedCustomFields) {
            return ActiveVaultMutationCommit.DurableNeedsRecovery(
                lease.databaseId,
                Kdx08aFixture.sha256(encoded),
                "fixture-custom-field-changed",
            )
        }
        return ActiveVaultMutationCommit.Committed(
            databaseId = lease.databaseId,
            sourceRevision = Kdx08aFixture.sha256(encoded),
            nativeUuid = nativeUuid,
            entries = entries,
        )
    }

    override suspend fun commitOtpBindingTransition(
        lease: ActiveVaultLease,
        targetUuid: String?,
        targetDraft: ActiveVaultPasswordDraft,
        sourceUuid: String?,
        sourceClearDraft: ActiveVaultPasswordDraft?,
    ): ActiveVaultMutationCommit {
        updateAttempts += 1
        failNextWith?.let { error ->
            failNextWith = null
            throw error
        }
        val currentBytes = readBytes()
        if (Kdx08aFixture.sha256(currentBytes) != lease.sourceRevision) {
            return ActiveVaultMutationCommit.NotCommitted(
                ActiveVaultFailure.SourceChanged,
                "fixture-source-changed",
            )
        }
        var working: KeePassDatabase = Kdx08aFixture.decode(currentBytes)
        val committedTargetUuid = if (targetUuid != null) {
            val uuid = UUID.fromString(targetUuid)
            if (findEntry(working.content.group, uuid) == null) {
                return ActiveVaultMutationCommit.NotCommitted(
                    ActiveVaultFailure.EntryNotFound,
                    "entry-not-found",
                )
            }
            working = KeePassNativeManagement.updateEntryFields(
                database = working,
                entryUuid = uuid,
                fields = ActiveVaultContentFields.updateFields(targetDraft),
                removeFields = ActiveVaultContentFields.removeFieldsFor(targetDraft),
            )
            uuid
        } else {
            val uuid = UUID.randomUUID()
            val createDraft = ActiveVaultCreateDraft(
                kind = targetDraft.kind,
                title = targetDraft.title,
                userName = targetDraft.userName,
                password = targetDraft.password,
                url = targetDraft.url,
                additionalUrls = targetDraft.additionalUrls,
                notes = targetDraft.notes,
                groupPath = targetDraft.groupPath,
                appName = targetDraft.appName,
                appPackageName = targetDraft.appPackageName,
                customIconUuid = targetDraft.customIconUuid,
                customFields = targetDraft.customFields,
                otp = targetDraft.otp,
                secureItem = targetDraft.secureItem,
                favorite = targetDraft.favorite ?: false,
            )
            working = KeePassNativeManagement.createEntry(
                database = working,
                targetGroupUuid = working.content.group.uuid,
                fields = ActiveVaultContentFields.createFields(createDraft),
                entryUuid = uuid,
            )
            uuid
        }
        if (sourceUuid != null) {
            val sUuid = UUID.fromString(sourceUuid)
            working = if (sourceClearDraft != null) {
                KeePassNativeManagement.updateEntryFields(
                    database = working,
                    entryUuid = sUuid,
                    fields = ActiveVaultContentFields.updateFields(sourceClearDraft),
                    removeFields = ActiveVaultContentFields.removeFieldsFor(sourceClearDraft),
                )
            } else {
                KeePassNativeManagement.deleteEntries(
                    database = working,
                    entryUuids = setOf(sUuid),
                    mode = KeePassNativeDeleteMode.PERMANENT,
                )
            }
        }
        val encoded = Kdx08aFixture.encode(working)
        writeAtomically(encoded)
        commits += 1
        val entries = ActiveVaultEntryMapper.flatten(
            Kdx08aFixture.decode(encoded),
            lease.databaseId,
        )
        return ActiveVaultMutationCommit.Committed(
            databaseId = lease.databaseId,
            sourceRevision = Kdx08aFixture.sha256(encoded),
            nativeUuid = committedTargetUuid.toString(),
            entries = entries,
        )
    }

    override suspend fun deleteRoot(
        lease: ActiveVaultLease,
        nativeUuid: String,
    ): ActiveVaultMutationCommit {
        deleteAttempts += 1
        failNextWith?.let { error ->
            failNextWith = null
            throw error
        }
        val currentBytes = readBytes()
        if (Kdx08aFixture.sha256(currentBytes) != lease.sourceRevision) {
            return ActiveVaultMutationCommit.NotCommitted(
                ActiveVaultFailure.SourceChanged,
                "fixture-source-changed",
            )
        }
        val uuid = UUID.fromString(nativeUuid)
        val database = Kdx08aFixture.decode(currentBytes)
        val updated = KeePassNativeManagement.deleteEntries(
            database = database,
            entryUuids = setOf(uuid),
            mode = KeePassNativeDeleteMode.PERMANENT,
        )
        val encoded = Kdx08aFixture.encode(updated)
        writeAtomically(encoded)
        commits += 1
        val entries = ActiveVaultEntryMapper.flatten(
            Kdx08aFixture.decode(encoded),
            lease.databaseId,
        )
        if (entries.any { it.uuid.equals(nativeUuid, ignoreCase = true) }) {
            return ActiveVaultMutationCommit.DurableNeedsRecovery(
                lease.databaseId,
                Kdx08aFixture.sha256(encoded),
                "fixture-delete-not-applied",
            )
        }
        return ActiveVaultMutationCommit.Committed(
            databaseId = lease.databaseId,
            sourceRevision = Kdx08aFixture.sha256(encoded),
            nativeUuid = null,
            entries = entries,
        )
    }

    override suspend fun committedSnapshot(
        databaseId: Long,
        sourceRevision: String,
    ): ActiveVaultCommittedSnapshot? {
        if (failNextReadBack) {
            failNextReadBack = false
            return null
        }
        val bytes = readBytes()
        if (Kdx08aFixture.sha256(bytes) != sourceRevision) return null
        return ActiveVaultCommittedSnapshot(
            databaseId = databaseId,
            sourceRevision = sourceRevision,
            entries = ActiveVaultEntryMapper.flatten(Kdx08aFixture.decode(bytes), databaseId),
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

    private fun Entry.customFieldValues(): Map<String, String> {
        val standard = setOf("Title", "UserName", "Password", "URL", "Notes")
        return fields.entries
            .filter { (name, _) -> name !in standard }
            .associate { (name, value) -> name to value.content }
    }

    private fun findEntry(group: Group, uuid: UUID): Entry? {
        group.entries.firstOrNull { it.uuid == uuid }?.let { return it }
        group.groups.forEach { child -> findEntry(child, uuid)?.let { return it } }
        return null
    }
}
