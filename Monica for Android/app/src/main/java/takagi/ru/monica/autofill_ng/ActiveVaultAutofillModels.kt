package takagi.ru.monica.autofill_ng

import takagi.ru.monica.data.model.PasswordUrlRules
import takagi.ru.monica.data.model.TotpData

/**
 * Metadata-only autofill candidate sourced from the live KDBX.
 *
 * Secret material is deliberately absent: a candidate can be listed, searched,
 * logged or shown in the system UI without exposing a password, OTP secret,
 * card number, CVV or address detail.
 */
internal data class ActiveVaultAutofillCandidate(
    val identity: String,
    val databaseId: Long,
    val nativeUuid: String,
    val title: String,
    val userNameHint: String,
    val website: String,
    val groupPath: String,
    val typeLabel: String = "PASSWORD",
    val availability: String = "READY",
    val urlRules: List<PasswordUrlRules.Rule> = emptyList(),
)

internal data class ActiveVaultAutofillMatchConfig(
    val strictOnly: Boolean = true,
    val allowSubdomainMatch: Boolean = true,
    val allowBaseDomainMatch: Boolean = true,
    val exactDomainOnly: Boolean = false,
    val allowPackageMatch: Boolean = true,
    val maxSuggestions: Int = 8,
)

/** Plaintext credential released only after explicit selection and authentication. */
internal data class ActiveVaultAutofillCredential(
    val title: String,
    val userName: String,
    val password: String,
    val website: String,
    val totpData: TotpData? = null,
    /** Raw stored title, kept verbatim for write-back verification. */
    val entryTitle: String = title,
    val notes: String = "",
    val additionalUrls: List<String> = emptyList(),
    val appPackageName: String = "",
    val appName: String = "",
) {
    override fun toString(): String =
        "ActiveVaultAutofillCredential(title=$title, userName=$userName, secret=<redacted>, otp=<redacted>)"
}

/** One picker action, mirroring the original V2 credential action menu. */
internal enum class ActiveVaultPickerAction {
    Fill,
    FillAndSaveUri,
    CopyUsername,
    CopyPassword,
    SmartCopyUsernameFirst,
    SmartCopyPasswordFirst,
    ViewDetails,
}

internal enum class ActiveVaultAutofillFailure {
    UnknownRequest,
    Expired,
    Superseded,
    Locked,
    SourceChanged,
    CrossVaultRejected,
    NotAuthenticated,
    Consumed,
    InvalidIdentity,
    EntryNotFound,
    Unavailable,
}

internal sealed interface ActiveVaultAutofillStartResult {
    data class Started(
        val token: String,
        val candidates: List<ActiveVaultAutofillCandidate>,
        val matched: List<ActiveVaultAutofillCandidate>,
    ) : ActiveVaultAutofillStartResult

    data class Locked(
        val token: String,
    ) : ActiveVaultAutofillStartResult

    data class Failed(
        val failure: ActiveVaultAutofillFailure,
    ) : ActiveVaultAutofillStartResult
}

internal sealed interface ActiveVaultAutofillCredentialResult {
    data class Resolved(val credential: ActiveVaultAutofillCredential) :
        ActiveVaultAutofillCredentialResult

    data class Rejected(val failure: ActiveVaultAutofillFailure) :
        ActiveVaultAutofillCredentialResult
}

internal sealed interface ActiveVaultAutofillSaveOutcome {
    data class Saved(val revision: String) : ActiveVaultAutofillSaveOutcome

    data class Rejected(
        val failure: takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure,
        val retryable: Boolean,
        val detail: String? = null,
    ) : ActiveVaultAutofillSaveOutcome
}

/** Non-secret view of a pending save request, safe for the confirmation UI. */
internal data class ActiveVaultAutofillSavePreview(
    val title: String,
    val userName: String,
    /** In-process only: prefills the editable save confirmation. */
    val password: String,
    val website: String,
    val packageName: String,
) {
    override fun toString(): String =
        "ActiveVaultAutofillSavePreview(title=$title, userName=$userName, website=$website, packageName=$packageName)"
}
