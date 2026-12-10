package takagi.ru.monica.backup

import java.security.MessageDigest

enum class PlaintextExportFileFormat {
    CSV,
    JSON,
    KEEPASS_XML,
}

/**
 * User-selected export range. Category names are the KDBX group paths shown by
 * the active-vault UI; an empty group path is exposed as [UNCATEGORIZED_LABEL].
 */
sealed interface PlaintextExportScope {
    data object FullVault : PlaintextExportScope

    data class Categories(val categories: Set<String>) : PlaintextExportScope

    data class Entries(val entryUuids: Set<String>) : PlaintextExportScope

    companion object {
        const val UNCATEGORIZED_LABEL = "未分类"
    }
}

data class PlaintextExportEntry(
    val uuid: String,
    val title: String,
    val username: String,
    val password: String,
    val url: String,
    val notes: String,
    val customFields: Map<String, String>,
    val groupPath: String,
) {
    val category: String
        get() = groupPath.trim().ifBlank { PlaintextExportScope.UNCATEGORIZED_LABEL }
}

data class PlaintextExportSourceSnapshot(
    val sourceRevision: String,
    val entries: List<PlaintextExportEntry>,
)

/**
 * Read-only projection of the live active KDBX session.
 *
 * Implementations must never fall back to Room or a legacy local database, and
 * must fail when the session is locked, expired or has changed revision.
 */
fun interface PlaintextExportSource {
    fun readEntries(): PlaintextExportSourceSnapshot
}

data class PlaintextExportPlan(
    val format: PlaintextExportFileFormat,
    val scope: PlaintextExportScope,
    val expectedEntryCount: Int,
    val sourceRevision: String,
    val fingerprint: String = fingerprintOf(format, scope, sourceRevision),
) {
    companion object {
        fun fingerprintOf(
            format: PlaintextExportFileFormat,
            scope: PlaintextExportScope,
            sourceRevision: String,
        ): String {
            val scopePart = when (scope) {
                PlaintextExportScope.FullVault -> "all"
                is PlaintextExportScope.Categories ->
                    "categories:" + scope.categories.sorted().joinToString(",")
                is PlaintextExportScope.Entries ->
                    "entries:" + scope.entryUuids.sorted().joinToString(",")
            }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$format\n$scopePart\n$sourceRevision".toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }
    }
}

object PlaintextExportPlanner {
    fun plan(
        source: PlaintextExportSource,
        format: PlaintextExportFileFormat,
        scope: PlaintextExportScope,
    ): PlaintextExportPlan {
        val snapshot = source.readEntries()
        val selected = scope.select(snapshot.entries)
        return PlaintextExportPlan(
            format = format,
            scope = scope,
            expectedEntryCount = selected.size,
            sourceRevision = snapshot.sourceRevision,
        )
    }
}

fun PlaintextExportScope.select(entries: List<PlaintextExportEntry>): List<PlaintextExportEntry> =
    when (this) {
        PlaintextExportScope.FullVault -> entries
        is PlaintextExportScope.Categories -> entries.filter { it.category in categories }
        is PlaintextExportScope.Entries -> entries.filter { it.uuid in entryUuids }
    }

fun List<PlaintextExportEntry>.availableCategories(): List<String> =
    map { it.category }.distinct().sorted()

data class PlaintextExportChallenge(
    val challengeId: String,
    val planFingerprint: String,
    val createdAtMillis: Long,
    val expiresAtMillis: Long,
)

enum class PlaintextExportIdentityMethod {
    BIOMETRIC,
    MASTER_PASSWORD,
}

/**
 * Evidence produced by the platform identity prompt for one challenge.
 *
 * The proof only carries the challenge id and the verification method; the
 * application never stores a password or biometric result here.
 */
data class PlaintextExportIdentityProof(
    val challengeId: String,
    val method: PlaintextExportIdentityMethod,
)

data class PlaintextExportAuthorization(
    val challengeId: String,
    val planFingerprint: String,
    val issuedAtMillis: Long,
    val method: PlaintextExportIdentityMethod,
)

enum class PlaintextExportControlState {
    CONTINUE,
    CANCELLED,
    LOCKED,
}

/** Checked between every exported row; stopping never claims success. */
fun interface PlaintextExportControl {
    fun state(): PlaintextExportControlState

    companion object {
        val Continue = PlaintextExportControl { PlaintextExportControlState.CONTINUE }
    }
}

sealed interface PlaintextExportOutcome {
    data class Success(
        val exportedCount: Int,
        val format: PlaintextExportFileFormat,
        val bytesWritten: Long,
    ) : PlaintextExportOutcome

    data class Aborted(
        val reason: AbortedReason,
        val partialWrittenCount: Int,
        val partialBytesWritten: Long,
    ) : PlaintextExportOutcome

    data class Failed(
        val reason: PlaintextExportFailureReason,
        val partialWrittenCount: Int = 0,
        val safeDetail: String? = null,
    ) : PlaintextExportOutcome
}

enum class AbortedReason {
    USER_CANCELLED,
    SESSION_LOCKED,
    WRITE_FAILED,
}

enum class PlaintextExportFailureReason {
    AUTHORIZATION_REQUIRED,
    AUTHORIZATION_REJECTED,
    SOURCE_UNAVAILABLE,
    SOURCE_CHANGED,
    EMPTY_SCOPE,
    WRITE_FAILED,
}
