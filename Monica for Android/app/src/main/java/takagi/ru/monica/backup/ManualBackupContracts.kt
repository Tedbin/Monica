package takagi.ru.monica.backup

import java.io.Closeable
import java.io.InputStream
import java.util.Arrays
import kotlinx.serialization.Serializable

/**
 * Non-secret hint about the external key file that protects a vault.
 *
 * Only a display name and a URI hint may be stored. Key file bytes must never
 * cross this boundary.
 */
@Serializable
data class BackupKeyFileHint(
    val required: Boolean,
    val displayName: String? = null,
    val uriHint: String? = null,
)

/**
 * One consistent, read-only view of the encrypted KDBX source for backup.
 *
 * Implementations must return bytes that belong to a single source revision and
 * must not expose a write port. The stream is the encrypted KDBX file exactly as
 * stored; it is never decoded by the backup service.
 */
interface ReadOnlyKdbxSnapshot : Closeable {
    val displayName: String
    val entryCount: Int
    val keyFileHint: BackupKeyFileHint?

    /** One consistent encrypted KDBX stream. The caller closes the snapshot. */
    val encryptedStream: InputStream
}

fun interface ManualBackupSnapshotSource {
    /** Returns null when the registered database cannot be read right now. */
    fun openReadOnlySnapshot(databaseId: Long): ReadOnlyKdbxSnapshot?
}

fun interface NonSecretSettingsSource {
    /** Callers must not include passwords, tokens, key material or session state. */
    fun readNonSecretSettings(): Map<String, String>

    companion object {
        internal val Empty = NonSecretSettingsSource { emptyMap() }
    }
}

/**
 * Explicit credentials for one restore attempt.
 *
 * There is deliberately no accessor that returns the raw values. Copies are
 * short-lived and owned by the caller of [passwordCopy] / [keyFileBytesCopy].
 * The service never reads credentials from the active vault session or any
 * persisted cache.
 */
class RestoreCredentialMaterial private constructor(
    private val password: CharArray?,
    private val keyFileBytes: ByteArray?,
) : AutoCloseable {
    @Volatile
    private var closed: Boolean = false

    val hasPassword: Boolean get() = !closed && password != null && password.isNotEmpty()
    val hasKeyFile: Boolean get() = !closed && keyFileBytes != null && keyFileBytes.isNotEmpty()
    val hasAnyMaterial: Boolean get() = hasPassword || hasKeyFile

    fun passwordCopy(): CharArray? = if (closed) null else password?.copyOf()

    fun keyFileBytesCopy(): ByteArray? = if (closed) null else keyFileBytes?.copyOf()

    fun hasSameKeyFile(other: ByteArray): Boolean =
        !closed && keyFileBytes != null && Arrays.equals(keyFileBytes, other)

    override fun close() {
        closed = true
        password?.fill('\u0000')
        keyFileBytes?.fill(0)
    }

    override fun toString(): String = "RestoreCredentialMaterial(redacted)"

    companion object {
        fun fromPassword(password: String): RestoreCredentialMaterial =
            RestoreCredentialMaterial(
                password = password.takeIf { it.isNotEmpty() }?.toCharArray(),
                keyFileBytes = null,
            )

        fun fromKeyFile(keyFileBytes: ByteArray): RestoreCredentialMaterial =
            RestoreCredentialMaterial(
                password = null,
                keyFileBytes = keyFileBytes.takeIf { it.isNotEmpty() }?.copyOf(),
            )

        fun fromPasswordAndKeyFile(
            password: String?,
            keyFileBytes: ByteArray?,
        ): RestoreCredentialMaterial =
            RestoreCredentialMaterial(
                password = password?.takeIf { it.isNotEmpty() }?.toCharArray(),
                keyFileBytes = keyFileBytes?.takeIf { it.isNotEmpty() }?.copyOf(),
            )
    }
}

/**
 * Re-opens the candidate KDBX with exactly the supplied credentials.
 *
 * The verifier must not consult the active vault session, a cached password,
 * a remembered key file or any bypass. It must not retain the snapshot or the
 * credential copies after returning.
 */
fun interface KdbxCredentialVerifier {
    fun verify(
        encryptedSnapshot: ByteArray,
        credentials: RestoreCredentialMaterial,
    ): KdbxVerificationResult
}

sealed interface KdbxVerificationResult {
    data class Verified(val entryCount: Int) : KdbxVerificationResult

    data object WrongCredentials : KdbxVerificationResult

    data object CorruptOrUnsupported : KdbxVerificationResult

    data class Unavailable(val safeDetail: String? = null) : KdbxVerificationResult
}

/**
 * Final replacement of the single active vault.
 *
 * Implementations must replace atomically and keep the existing database
 * untouched when they return [RestoreCommitResult.Failed]. They must re-verify
 * the supplied credentials before publishing the new source.
 */
interface ActiveVaultRestoreTarget {
    fun replaceWithVerifiedSnapshot(
        encryptedSnapshot: ByteArray,
        credentials: RestoreCredentialMaterial,
    ): RestoreCommitResult
}

sealed interface RestoreCommitResult {
    data class Committed(val databaseId: Long? = null) : RestoreCommitResult

    data class Failed(val reason: RestoreCommitFailure) : RestoreCommitResult
}

enum class RestoreCommitFailure {
    IO,
    READ_ONLY,
    VERIFICATION,
    CONFLICT,
    UNKNOWN,
}

data class ManualRestoreTarget(
    /**
     * True when the selected destination cannot become a writable active vault.
     * Legacy isolation is still allowed because it never writes an active vault.
     */
    val readOnly: Boolean = false,
    val label: String? = null,
)

sealed interface ManualBackupOutcome {
    data class Success(
        val displayName: String,
        val entryCount: Int,
        val snapshotSizeBytes: Long,
        val snapshotSha256: String,
        val keyFileHint: BackupKeyFileHint?,
        val settingsKeys: Set<String>,
        val archiveBytesWritten: Long,
    ) : ManualBackupOutcome

    data class Failed(
        val reason: ManualBackupFailureReason,
        val safeDetail: String? = null,
    ) : ManualBackupOutcome
}

enum class ManualBackupFailureReason {
    INVALID_REQUEST,
    SNAPSHOT_UNAVAILABLE,
    NOT_AN_ENCRYPTED_KDBX,
    SECRET_MATERIAL_REJECTED,
    INVALID_KEY_FILE_HINT,
    ARCHIVE_TOO_LARGE,
    WRITE_FAILED,
}

sealed interface ManualRestoreOutcome {
    data class Restored(
        val displayName: String,
        val verifiedEntryCount: Int,
        val snapshotSha256: String,
        val settings: Map<String, String>,
        val keyFileHint: BackupKeyFileHint?,
        val databaseId: Long?,
    ) : ManualRestoreOutcome

    data class LegacyEntriesIsolated(
        val receipt: LegacyIsolationReceipt,
    ) : ManualRestoreOutcome

    data class Failed(
        val reason: ManualRestoreFailureReason,
        val safeDetail: String? = null,
    ) : ManualRestoreOutcome
}

sealed interface ManualRestoreInspection {
    data class SingleKdbx(
        val displayName: String,
        val entryCount: Int,
        val verifiedEntryCount: Int,
        val snapshotSha256: String,
        val settings: Map<String, String>,
        val keyFileHint: BackupKeyFileHint?,
    ) : ManualRestoreInspection

    data class Legacy(val legacyEntryCount: Int) : ManualRestoreInspection

    data class Failed(val reason: ManualRestoreFailureReason) : ManualRestoreInspection
}

enum class ManualRestoreFailureReason {
    CREDENTIALS_REQUIRED,
    KEY_FILE_REQUIRED,
    CREDENTIAL_REJECTED,
    INTEGRITY_FAILURE,
    READ_ONLY_DESTINATION,
    UNRECOGNIZED_ARCHIVE,
    UNSUPPORTED_ARCHIVE,
    ARCHIVE_TOO_LARGE,
    VERIFIER_UNAVAILABLE,
    COMMIT_FAILED,
    LEGACY_DECRYPTION_REQUIRED,
    LEGACY_DECRYPTION_FAILED,
    LEGACY_ISOLATION_FAILED,
    NOTHING_TO_ISOLATE,
}
