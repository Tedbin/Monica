package takagi.ru.monica.autofill_ng

import java.net.URI
import java.util.Locale
import takagi.ru.monica.data.BusinessStorageTargetResolution
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.hasOwnershipConflict
import takagi.ru.monica.utils.PasswordWebsiteCodec

/** The origin a save proposal was captured from. */
internal data class AutofillSaveOrigin(
    val packageName: String,
    val scheme: String?,
    val host: String?,
)

/** A parsed save request, before any storage or existing-entry decision. */
internal data class AutofillSaveProposal(
    val username: String,
    val password: String,
    val origin: AutofillSaveOrigin,
    val formPurpose: AutofillFormPurpose,
) {
    val website: String get() = origin.host.orEmpty()
    val packageName: String get() = origin.packageName

    override fun toString(): String =
        "AutofillSaveProposal(username=$username, password=<redacted>, origin=$origin, formPurpose=$formPurpose)"
}

internal sealed interface AutofillSaveSource {
    data object Local : AutofillSaveSource
    data class KeePass(val databaseName: String, val groupPath: String?) : AutofillSaveSource
    data class Mdbx(val databaseName: String) : AutofillSaveSource
    data object Bitwarden : AutofillSaveSource
}

/** An existing password that can be updated by this save request. */
internal data class AutofillSaveExistingEntry(
    val entryId: Long,
    val title: String,
    val account: String,
    val website: String,
    val appPackageName: String,
    val isDeleted: Boolean,
    val isArchived: Boolean,
    val hasOwnershipConflict: Boolean,
    val loginType: String,
    val source: AutofillSaveSource,
)

internal data class AutofillSaveCandidate(
    val entryId: Long,
    val title: String,
    val account: String,
    val source: AutofillSaveSource,
    val duplicateNumber: Int? = null,
)

internal sealed interface AutofillSaveChoice {
    data object NewEntry : AutofillSaveChoice
    data class Existing(val entryId: Long) : AutofillSaveChoice
}

internal enum class AutofillSaveUnavailableReason {
    CANDIDATE_GONE,
    LOOKUP_FAILED,
}

internal sealed interface AutofillSaveDecision {
    data object NoSave : AutofillSaveDecision

    data class Review(
        val proposal: AutofillSaveProposal,
        val candidates: List<AutofillSaveCandidate>,
        val target: BusinessStorageTargetResolution,
    ) : AutofillSaveDecision

    data class Update(
        val proposal: AutofillSaveProposal,
        val candidate: AutofillSaveCandidate,
    ) : AutofillSaveDecision

    data class Create(
        val proposal: AutofillSaveProposal,
        val target: BusinessStorageTargetResolution.Ready,
    ) : AutofillSaveDecision

    data class NeedsTarget(
        val proposal: AutofillSaveProposal,
        val target: BusinessStorageTargetResolution,
    ) : AutofillSaveDecision

    data class Unavailable(
        val proposal: AutofillSaveProposal,
        val reason: AutofillSaveUnavailableReason,
        val cause: Throwable? = null,
    ) : AutofillSaveDecision
}

/**
 * One interface for the autofill save decision.
 *
 * The first call returns [AutofillSaveDecision.Review] when existing entries match.
 * A reviewed choice is passed back through the same interface to produce [AutofillSaveDecision.Update]
 * or [AutofillSaveDecision.Create]. Persistence stays outside this module.
 */
internal object AutofillSaveDecisionModule {
    fun decide(
        proposal: AutofillSaveProposal,
        existing: List<AutofillSaveExistingEntry>,
        target: BusinessStorageTargetResolution,
        choice: AutofillSaveChoice? = null,
    ): AutofillSaveDecision {
        if (proposal.password.isBlank()) return AutofillSaveDecision.NoSave

        val candidates = existing
            .filter { matches(it, proposal) }
            .sortedBy { it.entryId }
            .map { it.toCandidate() }
            .withDuplicateNumbers()

        if (candidates.isNotEmpty() && choice == null) {
            return AutofillSaveDecision.Review(proposal, candidates, target)
        }

        return when (choice) {
            is AutofillSaveChoice.Existing -> {
                val candidate = candidates.firstOrNull { it.entryId == choice.entryId }
                    ?: return AutofillSaveDecision.Unavailable(
                        proposal,
                        AutofillSaveUnavailableReason.CANDIDATE_GONE,
                    )
                AutofillSaveDecision.Update(proposal, candidate)
            }

            AutofillSaveChoice.NewEntry, null -> createOrNeedsTarget(proposal, target)
        }
    }

    fun existingEntry(
        entry: PasswordEntry,
        source: AutofillSaveSource,
        account: String?,
        website: String = entry.website,
        appPackageName: String = entry.appPackageName,
    ): AutofillSaveExistingEntry = AutofillSaveExistingEntry(
        entryId = entry.id,
        title = entry.title,
        account = account.orEmpty(),
        website = website,
        appPackageName = appPackageName,
        isDeleted = entry.isDeleted,
        isArchived = entry.isArchived,
        hasOwnershipConflict = entry.hasOwnershipConflict(),
        loginType = entry.loginType,
        source = source,
    )

    /**
     * Cheap pre-filter used before decrypting an entry's username.
     *
     * It checks every condition that does not require the decrypted account so callers can
     * discard unrelated vault entries without paying a decryption attempt for each one.
     */
    fun matchesTarget(
        entry: PasswordEntry,
        proposal: AutofillSaveProposal,
    ): Boolean {
        if (
            entry.isDeleted ||
            entry.isArchived ||
            entry.hasOwnershipConflict() ||
            !entry.loginType.equals("PASSWORD", ignoreCase = true)
        ) {
            return false
        }
        return matchesOrigin(entry.website, entry.appPackageName, proposal)
    }

    private fun createOrNeedsTarget(
        proposal: AutofillSaveProposal,
        target: BusinessStorageTargetResolution,
    ): AutofillSaveDecision = when (target) {
        is BusinessStorageTargetResolution.Ready -> AutofillSaveDecision.Create(proposal, target)
        else -> AutofillSaveDecision.NeedsTarget(proposal, target)
    }

    private fun matches(
        entry: AutofillSaveExistingEntry,
        proposal: AutofillSaveProposal,
    ): Boolean {
        if (
            entry.isDeleted ||
            entry.isArchived ||
            entry.hasOwnershipConflict ||
            !entry.loginType.equals("PASSWORD", ignoreCase = true) ||
            entry.account.isBlank() ||
            entry.account != proposal.username
        ) {
            return false
        }

        return matchesOrigin(entry.website, entry.appPackageName, proposal)
    }

    private fun matchesOrigin(
        entryWebsite: String,
        entryPackageName: String,
        proposal: AutofillSaveProposal,
    ): Boolean {
        if (proposal.website.isNotBlank()) {
            val host = normalizeHost(proposal.website) ?: return false
            return PasswordWebsiteCodec.parse(entryWebsite).any { normalizeHost(it) == host }
        }
        return proposal.packageName.isNotBlank() && entryPackageName == proposal.packageName
    }

    private fun normalizeHost(value: String): String? = runCatching {
        val uri = URI(if (value.contains("://")) value else "https://$value")
        if (uri.scheme.lowercase(Locale.ROOT) !in setOf("http", "https") || uri.userInfo != null) null
        else uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')
    }.getOrNull()

    private fun AutofillSaveExistingEntry.toCandidate(): AutofillSaveCandidate =
        AutofillSaveCandidate(entryId, title, account, source)

    private fun List<AutofillSaveCandidate>.withDuplicateNumbers(): List<AutofillSaveCandidate> {
        val groups = groupBy { Triple(it.title, it.account, it.source) }
        val numbers = groups.values
            .filter { it.size > 1 }
            .flatMap { group -> group.mapIndexed { index, candidate -> candidate.entryId to index + 1 } }
            .toMap()
        return map { candidate -> candidate.copy(duplicateNumber = numbers[candidate.entryId]) }
    }
}
