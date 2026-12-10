package takagi.ru.monica.keepass

import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Group
import java.security.MessageDigest
import takagi.ru.monica.utils.extractKeePassHistory

/**
 * One explicit credential attempt for a KDBX source.
 *
 * There is deliberately no "current credential", "stored password", "internal
 * key-file copy", "pending transition", "device-compatible key" or
 * "developer bypass" variant: authorization can only be derived from the
 * material supplied for this attempt.
 */
internal sealed interface ActiveVaultCredential {
    data class Password(val password: String) : ActiveVaultCredential

    data class KeyFileOnly(val keyFile: ActiveVaultKeyFile) : ActiveVaultCredential

    data class PasswordAndKeyFile(
        val password: String,
        val keyFile: ActiveVaultKeyFile,
    ) : ActiveVaultCredential

    data object Cancelled : ActiveVaultCredential
}

internal fun interface ActiveVaultKeyFile {
    /** Returns key-file bytes, or null when the key-file source is unavailable. */
    fun readKeyFileBytes(): ByteArray?
}

/**
 * Credential material for the live session, handed to the existing KDBX writer
 * so it can decode the source it is about to replace.
 *
 * It is derived from the credential of the current explicit open attempt, is
 * only readable while the runtime session is live, and is never persisted.
 */
internal data class ActiveVaultCredentialOverride(
    val password: String? = null,
    val keyFileBytes: ByteArray? = null,
)

/**
 * A single KDBX source bound to a registered database id.
 *
 * [revisionProbe] should return a token that changes whenever the source
 * changes. When it is absent the authority falls back to a SHA-256 digest of
 * [readBytes], which is correct but re-reads the source on every validation.
 *
 * [revisionCacheKey] makes the probe cheap to repeat during one request burst:
 * while the key (usually size + last-modified) is unchanged and the cached
 * value is younger than [REVISION_CACHE_TTL_MILLIS], repeated lease checks
 * reuse the digest instead of re-reading the whole KDBX. Production sources
 * always supply a key; sources without one keep the uncached behaviour.
 */
internal class ActiveVaultSource(
    val databaseId: Long,
    val sourceId: String,
    val readOnly: Boolean = false,
    private val bytesReader: () -> ByteArray?,
    private val revisionProbe: (() -> String?)? = null,
    private val revisionCacheKey: (() -> String?)? = null,
) {
    private val revisionLock = Any()
    private var cachedRevisionKey: String? = null
    private var cachedRevisionAtMillis: Long = 0L
    private var cachedRevision: String? = null

    fun readBytes(): ByteArray? = bytesReader()

    fun currentRevision(forceRefresh: Boolean = false): String? {
        val cacheKey = revisionCacheKey?.let { keyProvider ->
            runCatching { keyProvider() }.getOrNull()
        }
        if (!forceRefresh && cacheKey != null) {
            synchronized(revisionLock) {
                val cached = cachedRevision
                if (cached != null &&
                    cachedRevisionKey == cacheKey &&
                    elapsedMillis() - cachedRevisionAtMillis <= REVISION_CACHE_TTL_MILLIS
                ) {
                    return cached
                }
            }
        }
        val revision = revisionProbe?.invoke() ?: readBytes()?.let { bytes ->
            try {
                sha256(bytes)
            } finally {
                // Without an explicit probe this temporary copy is the only
                // handle to the encrypted source; do not leave it for the GC.
                bytes.fill(0)
            }
        }
        if (revision != null && cacheKey != null) {
            synchronized(revisionLock) {
                cachedRevisionKey = cacheKey
                cachedRevisionAtMillis = elapsedMillis()
                cachedRevision = revision
            }
        }
        return revision
    }

    private fun elapsedMillis(): Long = System.nanoTime() / 1_000_000L

    private companion object {
        const val REVISION_CACHE_TTL_MILLIS = 1_000L

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }
}

internal data class ActiveVaultCaller(
    val callerId: String,
    val processName: String,
)

internal enum class ActiveVaultPurpose {
    HOME,
    AUTOFILL,
    IME,
    PASSKEY,
    ATTACHMENT,
    BACKUP_EXPORT,
}

internal enum class ActiveVaultLeaseKind {
    MAIN,
    SCOPED_REQUEST,
}

/** IME panels are leased independently; a lease never spans two panels. */
internal enum class ActiveVaultPanel {
    PASSWORDS,
    AUTHENTICATORS,
    DOCUMENTS,
}

internal data class ActiveVaultOpenRequest(
    val source: ActiveVaultSource,
    val credential: ActiveVaultCredential,
)

/**
 * Handle for an opened source. It is not a bearer token: every lease request
 * revalidates it against the authority's live session.
 */
internal data class ActiveVaultSession(
    val sessionId: String,
    val databaseId: Long,
    val sourceId: String,
    val sourceRevision: String,
    val readOnly: Boolean,
    val lockGeneration: Long,
    val openedAtMillis: Long,
    val expiresAtMillis: Long,
)

internal data class ActiveVaultLease(
    val leaseId: String,
    val kind: ActiveVaultLeaseKind,
    val requestId: String?,
    val sessionId: String,
    val databaseId: Long,
    val sourceId: String,
    val sourceRevision: String,
    val purpose: ActiveVaultPurpose,
    val caller: ActiveVaultCaller,
    val lockGeneration: Long,
    val expiresAtMillis: Long,
    /** Null for non-IME callers that read one generic entry list. */
    val panel: ActiveVaultPanel? = null,
)

/**
 * One historical password snapshot of an active-vault entry.
 *
 * The value is only held in memory for the live session, like [ActiveVaultEntry];
 * callers must not persist it or copy it into list/index payloads.
 */
internal data class ActiveVaultHistoryEntry(
    val password: String,
    val lastUsedAtMillis: Long,
)

internal data class ActiveVaultEntry(
    val databaseId: Long,
    val uuid: String,
    val title: String,
    val userName: String,
    val password: String,
    val url: String,
    val notes: String,
    val customFields: Map<String, String>,
    /**
     * Names of [customFields] stored as KDBX Protected strings. Editors must
     * keep these values protected instead of downgrading them to plaintext.
     */
    val protectedCustomFields: Set<String> = emptySet(),
    val groupPath: String,
    /**
     * Non-secret attachment metadata (file name, MIME, byte size and the
     * KDBX binary reference) projected from the live session. Bytes are never
     * included; content is only readable through a lease-bound stream.
     */
    val attachments: List<ActiveVaultAttachmentMetadata> = emptyList(),
    val creationTimeMillis: Long = 0L,
    val lastModificationTimeMillis: Long = 0L,
    val customIconUuid: String? = null,
    val groupUuid: String? = null,
    val isInRecycleBin: Boolean = false,
    /**
     * KDBX `<History>` snapshots in display order (newest first). Secrets stay
     * inside the lease-bound detail payload; list cards never read this field.
     */
    val history: List<ActiveVaultHistoryEntry> = emptyList(),
)

/**
 * Metadata-only IME panel row. Values are deliberately absent so a list or
 * search reply can never carry a password, OTP secret, card number or CVV.
 */
internal data class ActiveVaultPanelEntry(
    val panelId: String,
    val title: String,
    val subtitle: String,
    val typeLabel: String,
    val isFavorite: Boolean,
    val groupPath: String,
    val fieldLabels: List<String>,
    val otpAvailable: Boolean = false,
    val otpPeriodSeconds: Int = 0,
)

internal data class ActiveVaultPanelOtp(
    val code: String,
    val remainingSeconds: Int,
    val periodSeconds: Int,
)

internal data class ActiveVaultPanelFieldValue(
    val label: String,
    val value: String,
)

internal sealed interface ActiveVaultMutation {
    data class Add(val title: String) : ActiveVaultMutation
    data class Update(val entryUuid: String) : ActiveVaultMutation
    data class Delete(val entryUuid: String) : ActiveVaultMutation
    data class Import(val sourceLabel: String) : ActiveVaultMutation
    data class Autosave(val entryUuid: String) : ActiveVaultMutation
}

internal sealed interface ActiveVaultOpenResult {
    data class Opened(val session: ActiveVaultSession) : ActiveVaultOpenResult
    data class Failed(val failure: ActiveVaultFailure) : ActiveVaultOpenResult
}

/**
 * Outcome of re-proving the live session's KDBX credential for one request.
 *
 * Verification never replaces the session, mints a grant or extends a lease;
 * it only proves that the supplied composite credential still opens the exact
 * source revision the live session was authorized against.
 */
internal sealed interface ActiveVaultVerificationResult {
    data class Verified(val session: ActiveVaultSession) : ActiveVaultVerificationResult
    data class Failed(val failure: ActiveVaultFailure) : ActiveVaultVerificationResult
}

internal sealed interface ActiveVaultLeaseResult {
    data class Granted(val lease: ActiveVaultLease) : ActiveVaultLeaseResult
    data class Failed(val failure: ActiveVaultFailure) : ActiveVaultLeaseResult
}

internal sealed interface ActiveVaultRequestEndResult {
    data object Ended : ActiveVaultRequestEndResult
    data class Failed(val failure: ActiveVaultFailure) : ActiveVaultRequestEndResult
}

internal sealed interface ActiveVaultReadResult<out T> {
    data class Success<T>(val value: T) : ActiveVaultReadResult<T>
    data class Failure(val failure: ActiveVaultFailure) : ActiveVaultReadResult<Nothing>
}

internal sealed interface ActiveVaultWriteResult {
    data object Committed : ActiveVaultWriteResult
    data class Aborted(val failure: ActiveVaultFailure) : ActiveVaultWriteResult
}

/**
 * Maps one decoded KDBX database to the in-memory entry shape shared by the
 * KDX-04 authority and the KDX-06-B write read-back port.
 *
 * The resulting values are only held in memory for the live session; callers
 * must not project them to Room, preferences, logs or saved state.
 */
internal object ActiveVaultEntryMapper {
    fun flatten(database: KeePassDatabase, databaseId: Long): List<ActiveVaultEntry> {
        val meta = database.content.meta
        val recycleBinUuid = meta.recycleBinUuid?.takeIf {
            meta.recycleBinEnabled &&
                (it.mostSignificantBits != 0L || it.leastSignificantBits != 0L)
        }
        return flatten(
            group = database.content.group,
            databaseId = databaseId,
            binaryPool = database.binaries,
            recycleBinUuid = recycleBinUuid,
            parentInRecycleBin = false,
            parentPath = "",
        )
    }

    private fun flatten(
        group: Group,
        databaseId: Long,
        binaryPool: Map<okio.ByteString, BinaryData>,
        recycleBinUuid: java.util.UUID?,
        parentInRecycleBin: Boolean,
        parentPath: String = "",
    ): List<ActiveVaultEntry> {
        val groupPath = if (parentPath.isEmpty()) group.name else "$parentPath/${group.name}"
        val inRecycleBin = parentInRecycleBin || (recycleBinUuid != null && group.uuid == recycleBinUuid)
        val entries = group.entries.map { entry ->
            entry.toEntry(
                databaseId = databaseId,
                groupPath = groupPath,
                binaryPool = binaryPool,
                groupUuid = group.uuid.toString(),
                isInRecycleBin = inRecycleBin,
            )
        }.toMutableList()
        group.groups.forEach { child ->
            entries += flatten(
                group = child,
                databaseId = databaseId,
                binaryPool = binaryPool,
                recycleBinUuid = recycleBinUuid,
                parentInRecycleBin = inRecycleBin,
                parentPath = groupPath,
            )
        }
        return entries
    }

    private fun Entry.toEntry(
        databaseId: Long,
        groupPath: String,
        binaryPool: Map<okio.ByteString, BinaryData>,
        groupUuid: String? = null,
        isInRecycleBin: Boolean = false,
    ): ActiveVaultEntry {
        val standardFields = setOf("Title", "UserName", "Password", "URL", "Notes")
        return ActiveVaultEntry(
            databaseId = databaseId,
            uuid = uuid.toString(),
            title = fields["Title"]?.content.orEmpty(),
            userName = fields["UserName"]?.content.orEmpty(),
            password = fields["Password"]?.content.orEmpty(),
            url = fields["URL"]?.content.orEmpty(),
            notes = fields["Notes"]?.content.orEmpty(),
            customFields = fields.entries
                .filter { (key, _) -> key !in standardFields }
                .associate { (key, value) -> key to value.content },
            protectedCustomFields = fields.entries
                .filter { (key, value) -> key !in standardFields && value is EntryValue.Encrypted }
                .mapTo(linkedSetOf()) { (key, _) -> key },
            groupPath = groupPath,
            attachments = ActiveVaultAttachmentIndex.metadataFor(this, binaryPool),
            creationTimeMillis = times?.creationTime?.toEpochMilli() ?: 0L,
            lastModificationTimeMillis = times?.lastModificationTime?.toEpochMilli() ?: 0L,
            customIconUuid = customIconUuid?.toString(),
            groupUuid = groupUuid,
            isInRecycleBin = isInRecycleBin,
            history = historyOf(this),
        )
    }

    /**
     * KDBX history snapshots in display order (newest first).
     *
     * Mirrors [extractKeePassHistory]: blank passwords are dropped, consecutive
     * duplicates collapse, and a final snapshot equal to the current password is
     * omitted so the detail list never repeats the visible secret.
     */
    fun historyOf(entry: Entry): List<ActiveVaultHistoryEntry> {
        if (entry.history.isEmpty()) return emptyList()
        return extractKeePassHistory(
            entry = entry,
            currentPassword = entry.fields["Password"]?.content.orEmpty(),
            maxLimit = MAX_VISIBLE_HISTORY_ENTRIES,
        ).sortedByDescending { snapshot -> snapshot.timestamp }
            .map { snapshot -> ActiveVaultHistoryEntry(snapshot.password, snapshot.timestamp) }
    }

    private const val MAX_VISIBLE_HISTORY_ENTRIES = 50
}

internal enum class ActiveVaultFailure {
    Locked,
    InvalidCredential,
    CredentialSourceUnavailable,
    SourceUnavailable,
    CorruptedSource,
    Cancelled,
    ReadOnly,
    WriteUnavailable,
    SourceChanged,
    Expired,
    CrossVaultRejected,
    WrongPurpose,
    WrongPanel,
    OtpUnavailable,
    CallerRejected,
    UnknownLease,
    RequestCompleted,
    RequestCancelled,
    RequestIdReused,
    InvalidRequest,
    EntryNotFound,
    LifecycleUnavailable,
    TooManyRequests,
    UnlockDenied,
    UnlockTimeout,
    UnlockCancelled,
}
