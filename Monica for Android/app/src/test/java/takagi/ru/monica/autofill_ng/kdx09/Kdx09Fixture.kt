package takagi.ru.monica.autofill_ng.kdx09

import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import java.io.File
import java.nio.file.Files
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillAccess
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillWritePort
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.ActiveVaultPasswordWriteService
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultRequestEndResult
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultSource
import takagi.ru.monica.keepass.KeePassNativeDeleteMode
import takagi.ru.monica.keepass.KeePassNativeManagement
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bLegacyStateSource
import takagi.ru.monica.keepass.kdx06b.Kdx06bBehavior
import takagi.ru.monica.keepass.kdx06b.Kdx06bFixture
import takagi.ru.monica.keepass.kdx06b.Kdx06bWritePort

internal class Kdx09Clock(start: Long = 1_000L) : () -> Long {
    private var now = start
    override fun invoke(): Long = now
    fun advanceBy(millis: Long) {
        now += millis
    }
}

/**
 * Fictional active-vault harness for KDX-09. Every password, OTP seed and note
 * body comes from the KDX-05-A fixture; the URL is rewritten to one fictional
 * app package and host so matching can be exercised deterministically.
 */
internal class Kdx09Harness(
    folder: TemporaryFolder,
    private val name: String = "kdx09-active.kdbx",
    readOnly: Boolean = false,
    private val additionalUrl: String? = null,
) {
    val file: File = File(folder.root, name).also { target ->
        target.writeBytes(rewriteActiveBytes())
    }
    val clock = Kdx09Clock()
    val authority = ActiveVaultAccessAuthority(
        clock = clock,
        sessionTimeoutMillis = 10 * 60 * 1000L,
        backgroundTimeoutMillis = 10 * 60 * 1000L,
    )
    var session: ActiveVaultSession
        private set
    val writePort = Kdx06bWritePort(file)
    val legacyState = Kdx05bLegacyStateSource()
    val writeService = ActiveVaultPasswordWriteService(
        authority = authority,
        legacyStateSource = legacyState,
        createPort = writePort,
        mutationPort = writePort,
    )
    val access: ActiveVaultAutofillAccess = HarnessAccess()

    init {
        session = open(readOnly = readOnly)
    }

    fun open(readOnly: Boolean = false): ActiveVaultSession {
        val source = ActiveVaultSource(
            databaseId = Kdx05aFixture.DATABASE_ID,
            sourceId = "kdx09:$name",
            readOnly = readOnly,
            bytesReader = { runCatching { Files.readAllBytes(file.toPath()) }.getOrNull() },
        )
        return when (
            val result = authority.open(
                ActiveVaultOpenRequest(
                    source = source,
                    credential = ActiveVaultCredential.Password(Kdx05aFixture.PASSWORD),
                )
            )
        ) {
            is ActiveVaultOpenResult.Opened -> {
                session = result.session
                result.session
            }
            is ActiveVaultOpenResult.Failed ->
                error("KDX-09 fixture failed to open: ${result.failure}")
        }
    }

    fun lock() {
        authority.lock()
    }

    fun appendExternalRevision() {
        file.appendBytes(byteArrayOf(0x00))
    }

    /** Rewrites the fixture source so its password lives in the KDBX recycle bin. */
    fun movePasswordToRecycleBin() {
        val database = Kdx06bFixture.decode(Files.readAllBytes(file.toPath()))
        val updated = KeePassNativeManagement.deleteEntries(
            database = database,
            entryUuids = setOf(
                java.util.UUID.fromString(Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE))
            ),
            mode = KeePassNativeDeleteMode.RECYCLE_BIN,
        )
        file.writeBytes(Kdx06bFixture.encode(updated))
    }

    fun sha256(): String = Kdx06bFixture.sha256(file)

    fun passwordIdentity(): String = identity(Kdx05aFixture.PASSWORD_TITLE)

    fun noteIdentity(): String = identity(Kdx05aFixture.NOTE_TITLE)

    fun identity(title: String): String =
        requireNotNull(
            takagi.ru.monica.keepass.ActiveVaultContentId.of(
                Kdx05aFixture.DATABASE_ID,
                Kdx05aFixture.uuid(title),
            )
        ).uiKey

    fun newLease(): ActiveVaultLease =
        when (
            val result = authority.requestScopedLease(
                session = session,
                requestId = "kdx09-lease-${System.nanoTime()}",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = caller(),
                ttlMillis = 60_000L,
            )
        ) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> error("No fixture lease: ${result.failure}")
        }

    fun caller(): ActiveVaultCaller = ActiveVaultCaller("kdx09-test", "kdx09-main")

    /** The production save path is the real KDX-06-B service over this file. */
    fun writer(
        onDraft: ((ActiveVaultLease, ActiveVaultPasswordDraft) -> Unit)? = null,
    ): ActiveVaultAutofillWritePort =
        ActiveVaultAutofillWritePort { lease, draft ->
            onDraft?.invoke(lease, draft)
            writeService.create(lease, draft) { revision, entries ->
                when (val rebased = authority.rebaseAfterCommittedWrite(lease, revision, entries)) {
                    is ActiveVaultOpenResult.Opened -> {
                        session = rebased.session
                        null
                    }
                    is ActiveVaultOpenResult.Failed -> rebased.failure.toWriteFailure()
                }
            }
        }

    inner class HarnessAccess : ActiveVaultAutofillAccess {
        override fun currentSession(): ActiveVaultSession? =
            session.takeIf { authority.hasLiveSession() }

        override fun requestLease(
            session: ActiveVaultSession,
            requestId: String,
            ttlMillis: Long,
        ): ActiveVaultLeaseResult =
            authority.requestScopedLease(
                session = session,
                requestId = requestId,
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = caller(),
                ttlMillis = ttlMillis,
            )

        override fun list(lease: ActiveVaultLease): ActiveVaultReadResult<List<ActiveVaultEntry>> =
            authority.list(lease)

        override fun detail(
            lease: ActiveVaultLease,
            nativeUuid: String,
        ): ActiveVaultReadResult<ActiveVaultEntry> =
            authority.detail(lease, nativeUuid)

        override fun leaseStatus(lease: ActiveVaultLease): ActiveVaultReadResult<Long> =
            authority.leaseStatus(lease)

        override fun complete(lease: ActiveVaultLease): ActiveVaultRequestEndResult =
            authority.completeRequest(lease)
    }

    private fun rewriteActiveBytes(): ByteArray {
        val database = Kdx05aFixture.let { Kdx06bFixture.decode(it.activeBytes()) }
        val group = database.content.group
        val updated = group.entries.map { entry ->
            if (entry.fields["Title"]?.content == Kdx05aFixture.PASSWORD_TITLE) {
                val fields = mutableListOf<Pair<String, EntryValue>>(
                    "Title" to EntryValue.Plain(Kdx05aFixture.PASSWORD_TITLE),
                    "UserName" to EntryValue.Plain(Kdx05aFixture.PASSWORD_USER),
                    "Password" to EntryValue.Encrypted(
                        app.keemobile.kotpass.cryptography.EncryptedValue.fromString(
                            Kdx05aFixture.PASSWORD_SECRET
                        )
                    ),
                    "URL" to EntryValue.Plain(
                        "androidapp://com.example.app,https://login.example.invalid"
                    ),
                    "Notes" to EntryValue.Plain(Kdx05aFixture.PASSWORD_NOTE),
                    "TOTP Seed" to EntryValue.Encrypted(
                        app.keemobile.kotpass.cryptography.EncryptedValue.fromString(
                            Kdx05aFixture.TOTP_SEED
                        )
                    ),
                    "TOTP Settings" to EntryValue.Plain("30;6"),
                )
                additionalUrl?.takeIf { it.isNotBlank() }?.let {
                    fields += "KP2A_URL" to EntryValue.Plain(it)
                }
                entry.copy(fields = EntryFields.of(*fields.toTypedArray()))
            } else {
                entry
            }
        }
        return Kdx06bFixture.encode(
            database.copy(
                content = database.content.copy(
                    group = group.copy(entries = updated),
                ),
            )
        )
    }

    private fun ActiveVaultFailure.toWriteFailure(): takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure =
        when (this) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled ->
                takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.Locked
            ActiveVaultFailure.SourceChanged ->
                takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.SourceChanged
            ActiveVaultFailure.ReadOnly ->
                takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.ReadOnly
            ActiveVaultFailure.CrossVaultRejected ->
                takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.CrossVaultRejected
            else -> takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure.Denied
        }
}
