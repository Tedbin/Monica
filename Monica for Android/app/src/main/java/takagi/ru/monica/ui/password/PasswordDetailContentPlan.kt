package takagi.ru.monica.ui.password

import takagi.ru.monica.data.CustomField
import takagi.ru.monica.data.CustomFieldDraft
import takagi.ru.monica.data.PasskeyEntry
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.PasswordHistoryEntry
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.model.EmbeddedWalletContent
import takagi.ru.monica.data.model.EntryContentFields
import takagi.ru.monica.data.model.PasswordContentBlocks
import takagi.ru.monica.data.model.SshKeyData
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.domain.provider.PasswordSource
import takagi.ru.monica.viewmodel.BitwardenSyncRawHistoryItem
import takagi.ru.monica.viewmodel.BitwardenSyncSnapshotPreview

/**
 * Availability supplied by the detail read model. The plan does not inspect global state or
 * backend columns itself; callers must derive this from the global feature flags at the input seam.
 */
data class PasswordDetailFeatureAvailability(
    val bitwarden: Boolean,
    val mdbx: Boolean
)

enum class PasswordDetailAttachmentAvailability {
    ABSENT,
    PRESENT
}

/**
 * Facts already loaded or normalized by the detail screen. This is deliberately data-only: no
 * ViewModel, DAO, Context, coroutine, or Compose state crosses this plan.
 */
data class PasswordDetailContentInput(
    val entry: PasswordEntry,
    val groupPasswords: List<PasswordEntry> = emptyList(),
    val displayPasswords: Map<Long, String> = emptyMap(),
    val unavailablePasswordSources: Map<Long, PasswordSource> = emptyMap(),
    val customFields: List<CustomField> = emptyList(),
    val displayCustomFields: List<CustomField> = emptyList(),
    val supplementalFieldSections: Map<String, String> = emptyMap(),
    val savedContentOrder: List<String> = emptyList(),
    val contentBlocks: List<PasswordContentBlocks.Stored> = emptyList(),
    val detailTotp: TotpData? = null,
    val isGpgTemplate: Boolean = false,
    val isApiTemplate: Boolean = false,
    val sshData: SshKeyData? = null,
    val isPurePasskeyEntry: Boolean = false,
    val separateUsernameAccountEnabled: Boolean = false,
    val separatedUsername: String = "",
    val ssoReference: PasswordEntry? = null,
    val passkeys: List<PasskeyEntry> = emptyList(),
    val bindingSummaries: List<String> = emptyList(),
    val passkeyAvailable: Boolean = false,
    val passkeyModuleAvailable: Boolean = false,
    val securityAnalysisEnabled: Boolean = false,
    val websiteTargets: List<String> = emptyList(),
    val paymentTitle: String = "",
    val addressTitle: String = "",
    val embeddedNote: EmbeddedWalletContent.Snapshot? = null,
    val noteModuleAvailable: Boolean = false,
    val boundNotesEnabled: Boolean = false,
    val boundNote: SecureItem? = null,
    val hasBoundNoteReference: Boolean = false,
    val passwordHistory: List<PasswordHistoryEntry> = emptyList(),
    val bitwardenSnapshot: BitwardenSyncSnapshotPreview? = null,
    val bitwardenHistory: List<BitwardenSyncRawHistoryItem> = emptyList(),
    val attachmentAvailability: PasswordDetailAttachmentAvailability = PasswordDetailAttachmentAvailability.ABSENT,
    /** Includes the current location; the detail renderer relies on this fixed section invariant. */
    val storageInfo: List<PasswordStorageInfo>,
    val createdAt: String = "",
    val updatedAt: String = "",
    val featureAvailability: PasswordDetailFeatureAvailability
)

/** Storage facts are already policy-filtered before they cross into the display plan. */
data class PasswordStorageInfo(
    val entryId: Long,
    val containerKey: String,
    val locationKey: String,
    val source: String,
    val database: String,
    val folderPath: String
)

/** One typed item in the final detail list. */
sealed interface PasswordDetailDisplaySection {
    data object GpgCore : PasswordDetailDisplaySection
    data object ApiCore : PasswordDetailDisplaySection
    data class SshCore(val data: SshKeyData?) : PasswordDetailDisplaySection
    data object WifiCore : PasswordDetailDisplaySection
    data object Header : PasswordDetailDisplaySection
    data object BasicInfo : PasswordDetailDisplaySection
    data class SsoLogin(val reference: PasswordEntry?) : PasswordDetailDisplaySection
    data class Passwords(
        val entries: List<PasswordEntry>,
        val displayPasswords: Map<Long, String>,
        val unavailableSources: Map<Long, PasswordSource>,
        val showSecurityAnalysis: Boolean
    ) : PasswordDetailDisplaySection
    data class Passkeys(
        val entries: List<PasskeyEntry>,
        val bindingSummaries: List<String>,
        val available: Boolean,
        val canAdd: Boolean
    ) : PasswordDetailDisplaySection
    data class SecurityAnalysis(
        val hasTwoFactor: Boolean,
        val hasBoundPasskey: Boolean,
        val passkeyAvailable: Boolean
    ) : PasswordDetailDisplaySection
    data class Websites(val targets: List<String>) : PasswordDetailDisplaySection
    data class ContentBlock(val stored: PasswordContentBlocks.Stored) : PasswordDetailDisplaySection
    data class Authenticator(val data: TotpData) : PasswordDetailDisplaySection
    data class WalletInformation(
        val sectionTokens: List<String>,
        val snapshots: List<EmbeddedWalletContent.Snapshot?>
    ) : PasswordDetailDisplaySection
    data class CustomFields(val fields: List<CustomField>) : PasswordDetailDisplaySection
    data object Attachments : PasswordDetailDisplaySection
    data class EmbeddedNote(val snapshot: EmbeddedWalletContent.Snapshot) : PasswordDetailDisplaySection
    data class BoundNote(val note: SecureItem?, val hasReference: Boolean) : PasswordDetailDisplaySection
    data class Notes(val value: String) : PasswordDetailDisplaySection
    data object PersonalInfo : PasswordDetailDisplaySection
    data object AddressInfo : PasswordDetailDisplaySection
    data object LinkedApps : PasswordDetailDisplaySection
    data class PasswordHistory(val entries: List<PasswordHistoryEntry>) : PasswordDetailDisplaySection
    data class BitwardenSnapshot(
        val current: BitwardenSyncSnapshotPreview?,
        val history: List<BitwardenSyncRawHistoryItem>
    ) : PasswordDetailDisplaySection
    data class StorageInfo(val entries: List<PasswordStorageInfo>) : PasswordDetailDisplaySection
    data class TimeInfo(val createdAt: String, val updatedAt: String) : PasswordDetailDisplaySection
}

/**
 * Pure display policy for the password detail body. The implementation knows ordering and
 * visibility; the renderer only matches typed sections and supplies interaction callbacks.
 */
object PasswordDetailContentPlan {
    private const val AUTHENTICATOR = "AUTHENTICATOR"
    private const val PAYMENT = "PAYMENT"
    private const val DOCUMENT = "DOCUMENT"
    private const val CUSTOM_FIELDS = "CUSTOM_FIELDS"
    private const val ATTACHMENTS = "ATTACHMENTS"
    private const val NOTES = "NOTES"
    private const val CONTACT = "CONTACT"
    private const val ADDRESS = "ADDRESS"

    fun build(input: PasswordDetailContentInput): List<PasswordDetailDisplaySection> {
        require(input.storageInfo.isNotEmpty()) { "Password detail storage info must include the current location" }
        val sections = mutableListOf<PasswordDetailDisplaySection>()
        val entry = input.entry

        if (input.isGpgTemplate) sections += PasswordDetailDisplaySection.GpgCore
        if (input.isApiTemplate) sections += PasswordDetailDisplaySection.ApiCore
        if (entry.loginType == "SSH_KEY") {
            sections += PasswordDetailDisplaySection.SshCore(input.sshData)
        }
        if (entry.loginType == "WIFI") {
            sections += PasswordDetailDisplaySection.WifiCore
        } else {
            sections += PasswordDetailDisplaySection.Header
        }

        val showBasicInfo = if (input.separateUsernameAccountEnabled) {
            entry.username.isNotEmpty() || input.separatedUsername.isNotEmpty()
        } else {
            entry.username.isNotEmpty()
        }
        if (showBasicInfo) sections += PasswordDetailDisplaySection.BasicInfo

        if (entry.isSsoLogin()) {
            sections += PasswordDetailDisplaySection.SsoLogin(input.ssoReference)
        }

        val detailPasswords = input.groupPasswords.ifEmpty { listOf(entry) }
        val shouldShowPasswords = detailPasswords.any { passwordEntry ->
            passwordEntry.password.isNotBlank() || input.unavailablePasswordSources[passwordEntry.id] != null
        } && !input.isGpgTemplate && !input.isApiTemplate
        if (shouldShowPasswords) {
            sections += PasswordDetailDisplaySection.Passwords(
                entries = detailPasswords,
                displayPasswords = input.displayPasswords,
                unavailableSources = input.unavailablePasswordSources,
                showSecurityAnalysis = input.securityAnalysisEnabled
            )
        }

        val hasBoundPasskeys = input.passkeys.isNotEmpty() || input.bindingSummaries.isNotEmpty()
        val showPasskeys = !input.isPurePasskeyEntry &&
            (hasBoundPasskeys || (input.passkeyAvailable && input.passkeyModuleAvailable))
        if (showPasskeys) {
            sections += PasswordDetailDisplaySection.Passkeys(
                entries = input.passkeys,
                bindingSummaries = input.bindingSummaries,
                available = input.passkeyAvailable,
                canAdd = !hasBoundPasskeys && input.passkeyModuleAvailable
            )
        }

        if (input.securityAnalysisEnabled) {
            sections += PasswordDetailDisplaySection.SecurityAnalysis(
                hasTwoFactor = input.detailTotp != null,
                hasBoundPasskey = hasBoundPasskeys || entry.passkeyBindings.isNotBlank(),
                passkeyAvailable = input.passkeyAvailable
            )
        }

        if (input.websiteTargets.isNotEmpty()) {
            sections += PasswordDetailDisplaySection.Websites(input.websiteTargets)
        }

        val orderedContent = orderedContentTokens(input)
        val walletTokens = orderedContent.filter { token ->
            token == PAYMENT || token == DOCUMENT || token == CONTACT || token == ADDRESS
        }
        val walletSections = walletTokens
            .map { if (it == CONTACT) ADDRESS else it }
            .distinct()
            .filter { token -> walletSectionHasContent(input, token) }
        val walletSnapshots = walletSections.map { token ->
            walletSnapshot(input, token)
        }
        var walletAdded = false

        orderedContent.forEach { token ->
            if (token.startsWith("BLOCK:")) {
                input.contentBlocks.firstOrNull { it.token == token }?.let {
                    sections += PasswordDetailDisplaySection.ContentBlock(it)
                }
                return@forEach
            }

            when (token) {
                AUTHENTICATOR -> input.detailTotp?.let {
                    sections += PasswordDetailDisplaySection.Authenticator(it)
                }
                PAYMENT, DOCUMENT, CONTACT, ADDRESS -> if (!walletAdded && walletSections.isNotEmpty()) {
                    sections += PasswordDetailDisplaySection.WalletInformation(walletSections, walletSnapshots)
                    walletAdded = true
                }
                CUSTOM_FIELDS -> {
                    val fields = input.displayCustomFields.filterNot { field ->
                        field.title == EntryContentFields.ORDER || field.title in input.supplementalFieldSections
                    }
                    if (fields.isNotEmpty()) sections += PasswordDetailDisplaySection.CustomFields(fields)
                }
                ATTACHMENTS -> if (
                    input.attachmentAvailability == PasswordDetailAttachmentAvailability.PRESENT
                ) {
                    sections += PasswordDetailDisplaySection.Attachments
                }
                NOTES -> {
                    input.embeddedNote?.let { sections += PasswordDetailDisplaySection.EmbeddedNote(it) }
                    if (input.noteModuleAvailable && input.boundNotesEnabled) {
                        sections += PasswordDetailDisplaySection.BoundNote(
                            note = input.boundNote,
                            hasReference = input.hasBoundNoteReference
                        )
                    }
                    if (entry.notes.isNotEmpty()) sections += PasswordDetailDisplaySection.Notes(entry.notes)
                }
            }
        }

        if (hasPersonalInfo(entry)) sections += PasswordDetailDisplaySection.PersonalInfo
        if (hasAddressInfo(entry)) sections += PasswordDetailDisplaySection.AddressInfo
        if (entry.appPackageName.isNotEmpty() || entry.appName.isNotEmpty()) {
            sections += PasswordDetailDisplaySection.LinkedApps
        }
        sections += PasswordDetailDisplaySection.PasswordHistory(input.passwordHistory)
        if (input.featureAvailability.bitwarden &&
            entry.bitwardenVaultId != null && !entry.bitwardenCipherId.isNullOrBlank()
        ) {
            sections += PasswordDetailDisplaySection.BitwardenSnapshot(
                current = input.bitwardenSnapshot,
                history = input.bitwardenHistory
            )
        }
        sections += PasswordDetailDisplaySection.StorageInfo(input.storageInfo)
        sections += PasswordDetailDisplaySection.TimeInfo(input.createdAt, input.updatedAt)
        return sections
    }

    private fun orderedContentTokens(input: PasswordDetailContentInput): List<String> {
        val blockTokens = input.contentBlocks.map { it.token }
        val fallback = listOf(AUTHENTICATOR, PAYMENT, DOCUMENT, CUSTOM_FIELDS, ATTACHMENTS, NOTES, CONTACT, ADDRESS)
        return (input.savedContentOrder + blockTokens + fallback)
            .map { token -> if (token == CONTACT) ADDRESS else token }
            .distinct()
            .filter { token ->
                token in fallback || token.startsWith("BLOCK:")
            }
    }

    private fun walletSectionHasContent(input: PasswordDetailContentInput, section: String): Boolean {
        val supplemental = input.displayCustomFields.any { field ->
            input.supplementalFieldSections[field.title] == section
        }
        val fields = input.customFields
        return when (section) {
            DOCUMENT -> fields.any {
                it.title == EmbeddedWalletContent.fieldName(EmbeddedWalletContent.Kind.DOCUMENT) &&
                    EmbeddedWalletContent.read(it.value) is EmbeddedWalletContent.ReadResult.Available
            }
            PAYMENT -> hasPaymentInfo(input.entry) || supplemental || fields.any {
                it.title == EmbeddedWalletContent.fieldName(EmbeddedWalletContent.Kind.BANK_CARD) &&
                    EmbeddedWalletContent.read(it.value) is EmbeddedWalletContent.ReadResult.Available
            }
            ADDRESS -> hasAddressInfo(input.entry) || hasPersonalInfo(input.entry) || supplemental || fields.any {
                it.title.startsWith("monica.content.contact.") ||
                    it.title == EmbeddedWalletContent.fieldName(EmbeddedWalletContent.Kind.ADDRESS)
            }
            else -> false
        }
    }

    private fun walletSnapshot(input: PasswordDetailContentInput, section: String): EmbeddedWalletContent.Snapshot? = runCatching {
        val fields = input.customFields.map { field ->
            CustomFieldDraft(
                id = field.id,
                title = field.title,
                value = field.value,
                isProtected = field.isProtected
            )
        }
        when (section) {
            DOCUMENT -> (EmbeddedWalletContent.read(fields.firstOrNull {
                it.title == EmbeddedWalletContent.fieldName(EmbeddedWalletContent.Kind.DOCUMENT)
            }?.value) as? EmbeddedWalletContent.ReadResult.Available)?.snapshot
            PAYMENT -> when (val saved = EmbeddedWalletContent.read(fields.firstOrNull {
                it.title == EmbeddedWalletContent.fieldName(EmbeddedWalletContent.Kind.BANK_CARD)
            }?.value)) {
                is EmbeddedWalletContent.ReadResult.Available -> saved.snapshot
                is EmbeddedWalletContent.ReadResult.Unavailable -> null
                EmbeddedWalletContent.ReadResult.Missing -> takagi.ru.monica.data.model.PasswordWalletProjection.payment(
                    input.entry,
                    fields,
                    input.paymentTitle
                )
            }
            ADDRESS -> takagi.ru.monica.data.model.PasswordWalletProjection.address(
                input.entry,
                fields,
                input.addressTitle
            )
            else -> error("Unsupported wallet section: $section")
        }
    }.getOrNull()

    private fun hasPersonalInfo(entry: PasswordEntry): Boolean =
        entry.email.isNotEmpty() || entry.phone.isNotEmpty()

    private fun hasAddressInfo(entry: PasswordEntry): Boolean =
        entry.addressLine.isNotEmpty() || entry.city.isNotEmpty() || entry.state.isNotEmpty() ||
            entry.zipCode.isNotEmpty() || entry.country.isNotEmpty()

    private fun hasPaymentInfo(entry: PasswordEntry): Boolean =
        entry.creditCardNumber.isNotEmpty() || entry.creditCardHolder.isNotEmpty() ||
            entry.creditCardExpiry.isNotEmpty() || entry.creditCardCVV.isNotEmpty()
}
