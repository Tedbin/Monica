package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.EntryValue
import java.util.Locale
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import takagi.ru.monica.data.model.BankCardData
import takagi.ru.monica.data.model.BillingAddressData
import takagi.ru.monica.data.model.CardType
import takagi.ru.monica.data.model.CardWalletDataCodec
import takagi.ru.monica.data.model.DocumentData
import takagi.ru.monica.data.model.DocumentType
import takagi.ru.monica.data.model.NoteData
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.data.model.PaymentAccountData
import takagi.ru.monica.data.model.SecureCustomField
import takagi.ru.monica.data.model.SecureCustomFieldType
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.data.model.displayFullName
import takagi.ru.monica.data.model.isEmpty
import takagi.ru.monica.data.parseLinkedAppBindings
import takagi.ru.monica.notes.domain.NoteContentCodec

/**
 * Editor-supplied OTP material for one active-vault TOTP/HOTP/Steam/mOTP entry.
 *
 * All parameters the legacy authenticator editor exposes are retained so an
 * existing entry can be opened and saved without losing its type-specific
 * configuration. [secret] and [pin] stay in memory only.
 */
internal data class ActiveVaultOtpDraft(
    val secret: String,
    val issuer: String = "",
    val accountName: String = "",
    val period: Int = 30,
    val digits: Int = 6,
    val algorithm: String = "SHA1",
    val otpType: OtpType = OtpType.TOTP,
    val counter: Long = 0L,
    val pin: String = "",
    val associatedApp: String = "",
) {
    fun toTotpData(title: String): TotpData? {
        val normalizedSecret = if (otpType == OtpType.MOTP) {
            secret.trim()
        } else {
            KeePassTotpCodec.normalizeSecret(secret)
        }
        val usableSecret = if (otpType == OtpType.MOTP) {
            normalizedSecret.isNotEmpty()
        } else {
            KeePassTotpCodec.isValidSecret(normalizedSecret)
        }
        if (!usableSecret) return null
        val normalizedPin = pin.trim()
        if (otpType == OtpType.MOTP &&
            (normalizedPin.length != 4 || normalizedPin.any { it !in '0'..'9' })
        ) {
            return null
        }
        val normalizedAlgorithm = algorithm
            .trim()
            .uppercase(Locale.ROOT)
            .removePrefix("HMAC")
            .replace("-", "")
            .replace("_", "")
            .ifBlank { "SHA1" }
            .takeIf { it in setOf("SHA1", "SHA256", "SHA512") }
            ?: return null
        val normalizedPeriod = when (otpType) {
            OtpType.STEAM -> 30
            OtpType.MOTP -> 10
            OtpType.HOTP -> period.takeIf { it > 0 } ?: 30
            else -> period.takeIf { it > 0 } ?: 30
        }
        val normalizedDigits = when (otpType) {
            OtpType.STEAM -> 5
            OtpType.MOTP -> 6
            else -> digits.takeIf { it in 4..10 } ?: 6
        }
        return TotpData(
            secret = normalizedSecret,
            issuer = issuer.trim().ifBlank { title.trim() },
            accountName = accountName.trim(),
            period = normalizedPeriod,
            digits = normalizedDigits,
            algorithm = normalizedAlgorithm,
            otpType = otpType,
            counter = counter.coerceAtLeast(0L),
            pin = normalizedPin,
            associatedApp = associatedApp.trim(),
        )
    }

    companion object {
        fun from(data: TotpData): ActiveVaultOtpDraft = ActiveVaultOtpDraft(
            secret = data.secret,
            issuer = data.issuer,
            accountName = data.accountName,
            period = data.period,
            digits = data.digits,
            algorithm = data.algorithm,
            otpType = data.otpType,
            counter = data.counter,
            pin = data.pin,
            associatedApp = data.associatedApp,
        )
    }
}

/**
 * Canonical KDBX field shapes for the content kinds written by KDX-08-A.
 *
 * The same pure builder is used by the production write port and the JVM
 * fixtures, so a committed entry is verified against the fields that were
 * actually written. It has no Room, DAO, Context or file dependency.
 */
internal object ActiveVaultContentFields {
    const val FIELD_ITEM_TYPE = "MonicaItemType"
    const val FIELD_ITEM_DATA = "MonicaItemData"
    const val FIELD_ITEM_NOTES = "MonicaItemNotes"
    const val FIELD_ITEM_ID = "MonicaSecureItemId"
    const val FIELD_IS_FAVORITE = "MonicaIsFavorite"
    const val FIELD_IMAGE_PATHS = "MonicaImagePaths"
    const val FIELD_APP_PACKAGE_NAME = "App Package Name"
    const val FIELD_APP_NAME = "App Name"
    const val FIELD_MANUAL_STACK_GROUP = "__monica_manual_stack_group"
    const val FIELD_NEVER_STACK = "__monica_no_stack"

    const val FIELD_CARD_NUMBER = "Card Number"
    const val FIELD_CARD_HOLDER = "Card Holder"
    const val FIELD_CARD_CVV = "Card CVV"
    const val FIELD_CARD_TYPE = "Card Type"
    const val FIELD_BANK_NAME = "Bank Name"
    const val FIELD_BANK_BRANCH = "Bank Branch"
    const val FIELD_BILLING_ADDRESS = "Billing Address"
    const val FIELD_BRAND = "Brand"
    const val FIELD_NICKNAME = "Nickname"
    const val FIELD_EXPIRY_MONTH = "Expiry Month"
    const val FIELD_EXPIRY_YEAR = "Expiry Year"
    const val FIELD_VALID_FROM_MONTH = "Valid From Month"
    const val FIELD_VALID_FROM_YEAR = "Valid From Year"
    const val FIELD_PIN = "PIN"
    const val FIELD_IBAN = "IBAN"
    const val FIELD_SWIFT_BIC = "SWIFT/BIC"
    const val FIELD_ROUTING_NUMBER = "Routing Number"
    const val FIELD_ACCOUNT_NUMBER = "Account Number"
    const val FIELD_BRANCH_CODE = "Branch Code"
    const val FIELD_CURRENCY = "Currency"
    const val FIELD_CUSTOMER_SERVICE_PHONE = "Customer Service Phone"
    const val FIELD_CARDHOLDER_FIRST_NAME = "Cardholder First Name"
    const val FIELD_CARDHOLDER_MIDDLE_NAME = "Cardholder Middle Name"
    const val FIELD_CARDHOLDER_LAST_NAME = "Cardholder Last Name"

    private val json = Json { ignoreUnknownKeys = true }

    private val standardFieldNames = setOf("Title", "UserName", "Password", "URL", "Notes")

    /** Names an editor custom field must never create, overwrite or remove. */
    private val reservedCustomFieldNames: Set<String> = buildSet {
        standardFieldNames.forEach { add(it.lowercase(Locale.ROOT)) }
        KeePassTotpCodec.fieldNames.forEach { add(it.lowercase(Locale.ROOT)) }
        add("monicatotpdata")
        add("totp seed")
        add(FIELD_ITEM_TYPE.lowercase(Locale.ROOT))
        add(FIELD_ITEM_DATA.lowercase(Locale.ROOT))
        add(FIELD_ITEM_NOTES.lowercase(Locale.ROOT))
        add(FIELD_ITEM_ID.lowercase(Locale.ROOT))
        add(FIELD_IS_FAVORITE.lowercase(Locale.ROOT))
        add(FIELD_IMAGE_PATHS.lowercase(Locale.ROOT))
        add(FIELD_MANUAL_STACK_GROUP)
        add(FIELD_NEVER_STACK)
        add(FIELD_APP_NAME.lowercase(Locale.ROOT))
        add(FIELD_APP_PACKAGE_NAME.lowercase(Locale.ROOT))
        add("boundnoteid")
    }

    /**
     * True when the name belongs to a canonical field, Monica/KeePass metadata
     * or a URL carrier. Those fields are managed by the writer, never by the
     * free-form custom-field editor.
     */
    fun isReservedCustomFieldName(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.lowercase(Locale.ROOT) in reservedCustomFieldNames) return true
        return trimmed.startsWith("Monica", ignoreCase = true) ||
            trimmed.startsWith("KPEX_", ignoreCase = true) ||
            trimmed.startsWith("_etm_", ignoreCase = true) ||
            trimmed.startsWith("__monica_", ignoreCase = true) ||
            KeePassUrlCodec.isAdditionalUrlField(trimmed)
    }

    fun isFavorite(entry: ActiveVaultEntry): Boolean =
        entry.customFields[FIELD_IS_FAVORITE]?.trim()?.equals("true", ignoreCase = true) == true

    /** Legacy app-binding fields are shared by the password and OTP editors. */
    fun appName(fields: Map<String, String>): String =
        fieldValue(fields, FIELD_APP_NAME)

    fun appPackageName(fields: Map<String, String>): String =
        fieldValue(fields, FIELD_APP_PACKAGE_NAME)

    private fun fieldValue(fields: Map<String, String>, name: String): String =
        fields.entries
            .firstOrNull { (key, value) ->
                value.isNotBlank() && key.equals(name, ignoreCase = true)
            }
            ?.value
            .orEmpty()
            .trim()

    private fun editableCustomFields(
        fields: List<takagi.ru.monica.utils.KeePassCustomFieldData>,
    ): List<takagi.ru.monica.utils.KeePassCustomFieldData> =
        fields.filter {
            it.title.isNotBlank() &&
                (it.title in stackMarkerFields || !isReservedCustomFieldName(it.title))
        }

    /**
     * Manual-stack markers are internal state, but the list's stack action must
     * be able to set and clear them through the same verified write path.
     */
    private val stackMarkerFields = setOf(FIELD_MANUAL_STACK_GROUP, FIELD_NEVER_STACK)

    /** Fixed card fields written by the canonical secure-item shape. */
    private val bankCardManagedFields = linkedSetOf(
        FIELD_CARD_NUMBER,
        FIELD_CARD_HOLDER,
        FIELD_EXPIRY_MONTH,
        FIELD_EXPIRY_YEAR,
        FIELD_CARD_CVV,
        FIELD_BANK_NAME,
        FIELD_BANK_BRANCH,
        FIELD_CARD_TYPE,
        FIELD_BILLING_ADDRESS,
        FIELD_BRAND,
        FIELD_NICKNAME,
        FIELD_VALID_FROM_MONTH,
        FIELD_VALID_FROM_YEAR,
        FIELD_PIN,
        FIELD_IBAN,
        FIELD_SWIFT_BIC,
        FIELD_ROUTING_NUMBER,
        FIELD_ACCOUNT_NUMBER,
        FIELD_BRANCH_CODE,
        FIELD_CURRENCY,
        FIELD_CUSTOMER_SERVICE_PHONE,
        FIELD_CARDHOLDER_FIRST_NAME,
        FIELD_CARDHOLDER_MIDDLE_NAME,
        FIELD_CARDHOLDER_LAST_NAME,
    )

    fun createFields(draft: ActiveVaultCreateDraft): List<Pair<String, EntryValue>> {
        val title = draft.title.trim()
        return when (draft.kind) {
            ActiveVaultWritableKind.PASSWORD -> {
                val base = passwordFields(
                    title = title,
                    userName = draft.userName,
                    password = draft.password,
                    url = draft.url,
                    notes = draft.notes,
                )
                val allUrls = if (draft.url.isNotBlank() || draft.additionalUrls.isNotEmpty()) {
                    listOf(draft.url) + draft.additionalUrls
                } else {
                    emptyList()
                }
                val urlFields = if (allUrls.isNotEmpty()) {
                    KeePassUrlCodec.toKeePassFields(allUrls)
                } else {
                    listOf("URL" to EntryValue.Plain(""))
                }
                val custom = editableCustomFields(draft.customFields)
                    .map { field ->
                        field.title to if (field.isProtected) encrypted(field.value) else EntryValue.Plain(field.value)
                    }
                val otpData = draft.otp?.toTotpData(title)
                val otpFieldList = if (otpData != null) {
                    otpFields(otpData, title) +
                        (FIELD_ITEM_DATA to encrypted(json.encodeToString(TotpData.serializer(), otpData)))
                } else {
                    emptyList()
                }
                buildList {
                    addAll(base.filterNot { it.first == "URL" })
                    addAll(urlFields)
                    addAll(custom)
                    addAll(otpFieldList)
                    addAll(appBindingFields(draft.appName, draft.appPackageName))
                    add(FIELD_IS_FAVORITE to EntryValue.Plain(draft.favorite.toString()))
                }
            }

            ActiveVaultWritableKind.TOTP -> {
                val data = requireNotNull(draft.otp?.toTotpData(title)) {
                    "invalid-otp-draft"
                }
                buildList {
                    add("Title" to EntryValue.Plain(title))
                    add("UserName" to EntryValue.Plain(data.accountName))
                    add("Password" to encrypted(""))
                    add("URL" to EntryValue.Plain(""))
                    add("Notes" to EntryValue.Plain(draft.notes))
                    add(FIELD_ITEM_TYPE to EntryValue.Plain(ActiveVaultWritableKind.TOTP.name))
                    add(FIELD_IMAGE_PATHS to EntryValue.Plain(""))
                    add(FIELD_IS_FAVORITE to EntryValue.Plain(draft.favorite.toString()))
                    add(FIELD_ITEM_DATA to encrypted(json.encodeToString(TotpData.serializer(), data)))
                    addAll(otpFields(data, title))
                    addAll(otpAssociatedAppFields(data))
                }
            }

            ActiveVaultWritableKind.NOTE -> {
                val (itemData, external) = NoteContentCodec.encode(draft.notes)
                buildList {
                    add("Title" to EntryValue.Plain(title))
                    add("UserName" to EntryValue.Plain(""))
                    add("Password" to encrypted(""))
                    add("URL" to EntryValue.Plain(""))
                    add("Notes" to EntryValue.Plain(external))
                    add(FIELD_ITEM_TYPE to EntryValue.Plain(ActiveVaultWritableKind.NOTE.name))
                    add(FIELD_IMAGE_PATHS to EntryValue.Plain(""))
                    add(FIELD_IS_FAVORITE to EntryValue.Plain(draft.favorite.toString()))
                    add(FIELD_ITEM_NOTES to encrypted(draft.notes))
                    add(FIELD_ITEM_DATA to encrypted(itemData))
                }
            }

            ActiveVaultWritableKind.BANK_CARD -> {
                val data = requireNotNull(walletBankCard(draft)) { "invalid-bank-card-draft" }
                buildList {
                    addAll(secureItemStandardFields(title, draft.notes, ActiveVaultWritableKind.BANK_CARD, draft.favorite))
                    addAll(bankCardEntryFields(data))
                }
            }

            ActiveVaultWritableKind.DOCUMENT,
            ActiveVaultWritableKind.BILLING_ADDRESS,
            ActiveVaultWritableKind.PAYMENT_ACCOUNT -> {
                val secureItem = requireNotNull(draft.secureItem) { "invalid-secure-item-draft" }
                require(secureItem.kind == draft.kind) { "secure-item-kind-mismatch" }
                require(isValidWalletData(draft.kind, secureItem.data)) {
                    "invalid-secure-item-draft"
                }
                buildList {
                    addAll(secureItemStandardFields(title, draft.notes, draft.kind, draft.favorite))
                    add(FIELD_ITEM_DATA to encrypted(secureItem.data))
                }
            }
        }
    }

    /** Fields replaced by an update. Unlisted fields are preserved verbatim. */
    fun updateFields(draft: ActiveVaultPasswordDraft): Map<String, EntryValue> {
        val title = draft.title.trim()
        return when (draft.kind) {
            ActiveVaultWritableKind.PASSWORD -> {
                val base = passwordFields(
                    title = title,
                    userName = draft.userName,
                    password = draft.password,
                    url = draft.url,
                    notes = draft.notes,
                ).toMap()
                val allUrls = if (draft.url.isNotBlank() || draft.additionalUrls.isNotEmpty()) {
                    listOf(draft.url) + draft.additionalUrls
                } else {
                    emptyList()
                }
                val urlFields = if (allUrls.isNotEmpty()) {
                    KeePassUrlCodec.toKeePassFields(allUrls).toMap()
                } else {
                    mapOf("URL" to EntryValue.Plain(""))
                }
                val custom = editableCustomFields(draft.customFields)
                    .associate { field ->
                        field.title to if (field.isProtected) encrypted(field.value) else EntryValue.Plain(field.value)
                    }
                val otpData = draft.otp?.toTotpData(title)
                val otpFieldMap = if (otpData != null) {
                    otpFields(otpData, title).toMap() +
                        (FIELD_ITEM_DATA to encrypted(json.encodeToString(TotpData.serializer(), otpData)))
                } else {
                    emptyMap()
                }
                val favoriteFields = draft.favorite?.let {
                    mapOf(FIELD_IS_FAVORITE to EntryValue.Plain(it.toString()))
                } ?: emptyMap()
                base + urlFields + custom + otpFieldMap +
                    appBindingFields(draft.appName, draft.appPackageName).toMap() +
                    favoriteFields
            }

            ActiveVaultWritableKind.TOTP -> {
                val data = requireNotNull(draft.otp?.toTotpData(title)) {
                    "invalid-otp-draft"
                }
                buildMap {
                    put("Title", EntryValue.Plain(title))
                    put("UserName", EntryValue.Plain(data.accountName))
                    put("Notes", EntryValue.Plain(draft.notes))
                    put(FIELD_ITEM_TYPE, EntryValue.Plain(ActiveVaultWritableKind.TOTP.name))
                    put(
                        FIELD_ITEM_DATA,
                        encrypted(json.encodeToString(TotpData.serializer(), data)),
                    )
                    putAll(otpFields(data, title))
                    otpAssociatedAppFields(data).forEach { (name, value) -> put(name, value) }
                    draft.favorite?.let { favorite ->
                        put(FIELD_IS_FAVORITE, EntryValue.Plain(favorite.toString()))
                    }
                }
            }

            ActiveVaultWritableKind.NOTE -> {
                val (itemData, external) = NoteContentCodec.encode(draft.notes)
                buildMap {
                    put("Title", EntryValue.Plain(title))
                    put("Notes", EntryValue.Plain(external))
                    put(FIELD_ITEM_TYPE, EntryValue.Plain(ActiveVaultWritableKind.NOTE.name))
                    put(FIELD_ITEM_NOTES, encrypted(draft.notes))
                    put(FIELD_ITEM_DATA, encrypted(itemData))
                    draft.favorite?.let { favorite ->
                        put(FIELD_IS_FAVORITE, EntryValue.Plain(favorite.toString()))
                    }
                }
            }

            ActiveVaultWritableKind.BANK_CARD -> {
                val data = requireNotNull(walletBankCard(draft)) { "invalid-bank-card-draft" }
                buildMap {
                    put("Title", EntryValue.Plain(title))
                    put("Notes", EntryValue.Plain(draft.notes))
                    put(FIELD_ITEM_TYPE, EntryValue.Plain(ActiveVaultWritableKind.BANK_CARD.name))
                    putAll(bankCardEntryFields(data).toMap())
                    draft.favorite?.let { favorite ->
                        put(FIELD_IS_FAVORITE, EntryValue.Plain(favorite.toString()))
                    }
                }
            }

            ActiveVaultWritableKind.DOCUMENT,
            ActiveVaultWritableKind.BILLING_ADDRESS,
            ActiveVaultWritableKind.PAYMENT_ACCOUNT -> {
                val secureItem = requireNotNull(draft.secureItem) { "invalid-secure-item-draft" }
                require(secureItem.kind == draft.kind) { "secure-item-kind-mismatch" }
                require(isValidWalletData(draft.kind, secureItem.data)) {
                    "invalid-secure-item-draft"
                }
                buildMap {
                    put("Title", EntryValue.Plain(title))
                    put("Notes", EntryValue.Plain(draft.notes))
                    put(FIELD_ITEM_TYPE, EntryValue.Plain(draft.kind.name))
                    put(FIELD_ITEM_DATA, encrypted(secureItem.data))
                    draft.favorite?.let { favorite ->
                        put(FIELD_IS_FAVORITE, EntryValue.Plain(favorite.toString()))
                    }
                }
            }
        }
    }

    /**
     * Stale OTP fields must not survive an edit: otherwise an old seed or a
     * legacy generator could remain readable next to the new one.
     *
     * Bank card edits replace the fixed card fields; fields cleared in the
     * editor are removed instead of keeping their previous value. Custom
     * fields and attachments outside the fixed set are preserved.
     */
    fun removeFieldsFor(draft: ActiveVaultPasswordDraft): Set<String> =
        when (draft.kind) {
            ActiveVaultWritableKind.TOTP ->
                KeePassTotpCodec.fieldNames + setOf(
                    "MonicaTotpData",
                    "TOTP Seed",
                    // Association belongs to this OTP entry; clearing it in the
                    // editor must not leave a stale app grouping behind.
                    FIELD_APP_PACKAGE_NAME,
                )
            ActiveVaultWritableKind.BANK_CARD -> {
                val data = draft.secureItem?.let { walletBankCardOrNull(it) }
                if (data == null) {
                    emptySet()
                } else {
                    bankCardManagedFields - bankCardEntryFields(data).mapTo(linkedSetOf()) { it.first }
                }
            }
            ActiveVaultWritableKind.PASSWORD -> {
                buildSet {
                    if (draft.otp != null || draft.clearOtp) {
                        addAll(KeePassTotpCodec.fieldNames)
                        add("MonicaTotpData")
                        add("TOTP Seed")
                    }
                    if (draft.clearOtp) {
                        // The payload sidecar stores the seed next to the
                        // canonical OTP fields; deleting only the latter would
                        // leave a readable seed behind.
                        add(FIELD_ITEM_DATA)
                    }
                    // App bindings are editor-managed; the draft always carries
                    // the final list, so rewriting them is safe and clearing the
                    // last chip removes the legacy fields.
                    add(FIELD_APP_NAME)
                    add(FIELD_APP_PACKAGE_NAME)
                    draft.removedCustomFields
                        .filter { it in stackMarkerFields || !isReservedCustomFieldName(it) }
                        .forEach { add(it) }
                }
            }
            ActiveVaultWritableKind.NOTE,
            ActiveVaultWritableKind.DOCUMENT,
            ActiveVaultWritableKind.BILLING_ADDRESS,
            ActiveVaultWritableKind.PAYMENT_ACCOUNT -> emptySet()
        }

    fun verify(entry: ActiveVaultEntry, draft: ActiveVaultPasswordDraft): Boolean {
        val title = draft.title.trim()
        return when (draft.kind) {
            ActiveVaultWritableKind.PASSWORD -> {
                val basicMatch = entry.title == title &&
                    entry.userName == draft.userName &&
                    entry.password == draft.password &&
                    entry.notes == draft.notes
                val urlMatch = entry.url == draft.url &&
                    KeePassUrlCodec.extractUrls(entry.url, entry.customFields) ==
                    (listOf(draft.url) + draft.additionalUrls).filter { it.isNotBlank() }
                val customMatch = draft.customFields
                    .filter { it.title.isNotBlank() }
                    .all { field ->
                        entry.customFields[field.title] == field.value &&
                            (field.title in entry.protectedCustomFields) == field.isProtected
                    } &&
                    draft.removedCustomFields.none { removed ->
                        entry.customFields.containsKey(removed)
                    }
                val otpMatch = (draft.otp == null || verifyOtp(entry, draft, title)) &&
                    (!draft.clearOtp || entry.customFields.keys.none {
                        it in KeePassTotpCodec.fieldNames ||
                            it == "MonicaTotpData" ||
                            it == FIELD_ITEM_DATA
                    })
                val favoriteMatch = draft.favorite == null || isFavorite(entry) == draft.favorite
                val appBindingMatch = appBindingsMatch(entry, draft)

                basicMatch && urlMatch && customMatch && otpMatch && favoriteMatch && appBindingMatch
            }

            ActiveVaultWritableKind.NOTE ->
                entry.title == title &&
                    noteBody(entry) == draft.notes &&
                    (draft.favorite == null || isFavorite(entry) == draft.favorite)

            ActiveVaultWritableKind.TOTP ->
                verifyOtp(entry, draft, title) &&
                    (draft.favorite == null || isFavorite(entry) == draft.favorite)

            ActiveVaultWritableKind.BANK_CARD ->
                verifyBankCard(entry, draft, title) &&
                    (draft.favorite == null || isFavorite(entry) == draft.favorite)

            ActiveVaultWritableKind.DOCUMENT,
            ActiveVaultWritableKind.BILLING_ADDRESS,
            ActiveVaultWritableKind.PAYMENT_ACCOUNT -> {
                val expected = draft.secureItem ?: return false
                entry.title == title &&
                    entry.notes == draft.notes &&
                    entry.customFields[FIELD_ITEM_TYPE]
                        ?.equals(draft.kind.name, ignoreCase = true) == true &&
                    entry.customFields[FIELD_ITEM_DATA] == expected.data &&
                    (draft.favorite == null || isFavorite(entry) == draft.favorite)
            }
        }
    }

    fun noteBody(entry: ActiveVaultEntry): String {
        val itemData = entry.customFields[FIELD_ITEM_DATA].orEmpty()
        val storedNotes = entry.customFields[FIELD_ITEM_NOTES].orEmpty()
        val fallback = storedNotes.ifBlank { entry.notes }
        return NoteContentCodec.decode(itemData, fallback).content
    }

    fun isValidDraft(draft: ActiveVaultPasswordDraft): Boolean {
        if (draft.title.trim().isEmpty()) return false
        return hasValidContent(draft)
    }

    /**
     * Update validation for entries that already exist in the KDBX.
     *
     * Imported KeePass entries can carry a blank Title (the list and detail
     * surfaces fall back to the website host), so a title must not be required
     * to change the favourite flag or another field of such an entry.
     */
    fun isValidUpdateDraft(draft: ActiveVaultPasswordDraft): Boolean = hasValidContent(draft)

    private fun hasValidContent(draft: ActiveVaultPasswordDraft): Boolean {
        return when (draft.kind) {
            ActiveVaultWritableKind.PASSWORD -> {
                if (hasInvalidCustomFields(draft)) return false
                if (draft.otp != null && draft.clearOtp) return false
                draft.otp == null || draft.otp.toTotpData(draft.title.trim()) != null
            }
            ActiveVaultWritableKind.NOTE -> true
            ActiveVaultWritableKind.TOTP -> draft.otp?.toTotpData(draft.title.trim()) != null
            ActiveVaultWritableKind.BANK_CARD,
            ActiveVaultWritableKind.DOCUMENT,
            ActiveVaultWritableKind.BILLING_ADDRESS,
            ActiveVaultWritableKind.PAYMENT_ACCOUNT -> {
                val secureItem = draft.secureItem ?: return false
                secureItem.kind == draft.kind && isValidWalletData(draft.kind, secureItem.data)
            }
        }
    }

    /**
     * Rejects reserved or duplicate names before the KDBX writer runs. A
     * post-commit mismatch would otherwise turn a bad edit into a durable
     * recovery state.
     */
    private fun hasInvalidCustomFields(draft: ActiveVaultPasswordDraft): Boolean {
        val names = draft.customFields
            .map { it.title.trim() }
            .filter { it.isNotEmpty() }
        if (names.size != names.toSet().size) return true
        if (names.any { it !in stackMarkerFields && isReservedCustomFieldName(it) }) return true
        return draft.removedCustomFields.any {
            it !in stackMarkerFields && isReservedCustomFieldName(it)
        }
    }

    fun isValidOtpDraft(draft: ActiveVaultOtpDraft): Boolean =
        draft.toTotpData("validation") != null

    private fun verifyOtp(
        entry: ActiveVaultEntry,
        draft: ActiveVaultPasswordDraft,
        title: String,
    ): Boolean {
        val expected = draft.otp?.toTotpData(title) ?: return false
        val actual = ActiveVaultOtpProjection.totpData(entry) ?: return false
        // An otpauth label without an account part is read back as the account,
        // so a blank account name commits as the issuer/title and is equivalent.
        val accountMatches = actual.accountName == expected.accountName ||
            (expected.accountName.isBlank() && actual.accountName == expected.issuer)
        return entry.title == title &&
            accountMatches &&
            actual.secret == expected.secret &&
            actual.issuer == expected.issuer &&
            actual.period == expected.period &&
            actual.digits == expected.digits &&
            actual.algorithm == expected.algorithm &&
            actual.otpType == expected.otpType
    }

    // --- KDX-08-B wallet kinds -------------------------------------------

    private fun verifyBankCard(
        entry: ActiveVaultEntry,
        draft: ActiveVaultPasswordDraft,
        title: String,
    ): Boolean {
        val expected = draft.secureItem?.let(::walletBankCardOrNull) ?: return false
        val actual = bankCardData(entry) ?: return false
        val normalizedActual = actual.copy(
            customFields = emptyList(),
            cardFace = null,
            editorSectionOrder = emptyList(),
        )
        val normalizedExpected = expected.copy(
            customFields = emptyList(),
            cardFace = null,
            editorSectionOrder = emptyList(),
        )
        return entry.title == title &&
            entry.notes == draft.notes &&
            normalizedActual == normalizedExpected
    }

    private fun secureItemStandardFields(
        title: String,
        notes: String,
        kind: ActiveVaultWritableKind,
        favorite: Boolean = false,
    ): List<Pair<String, EntryValue>> = listOf(
        "Title" to EntryValue.Plain(title),
        "UserName" to EntryValue.Plain(""),
        "Password" to encrypted(""),
        "URL" to EntryValue.Plain(""),
        "Notes" to EntryValue.Plain(notes),
        FIELD_ITEM_TYPE to EntryValue.Plain(kind.name),
        FIELD_IMAGE_PATHS to EntryValue.Plain(""),
        FIELD_IS_FAVORITE to EntryValue.Plain(favorite.toString()),
    )

    /**
     * Canonical bank-card fields, matching the existing KeePass secure-item
     * writer. The card number and CVV are encrypted; descriptive values stay
     * plain so other KeePass clients can render them. Custom fields are
     * appended as individual KDBX fields.
     */
    private fun bankCardEntryFields(data: BankCardData): List<Pair<String, EntryValue>> =
        buildList {
            fun addPlain(name: String, value: String) {
                if (value.isNotBlank()) add(name to EntryValue.Plain(value))
            }

            fun addProtected(name: String, value: String) {
                if (value.isNotBlank()) add(name to encrypted(value))
            }

            addProtected(FIELD_CARD_NUMBER, data.cardNumber)
            addPlain(FIELD_CARD_HOLDER, data.cardholderName)
            addPlain(FIELD_CARDHOLDER_FIRST_NAME, data.cardholderFirstName)
            addPlain(FIELD_CARDHOLDER_MIDDLE_NAME, data.cardholderMiddleName)
            addPlain(FIELD_CARDHOLDER_LAST_NAME, data.cardholderLastName)
            addPlain(FIELD_EXPIRY_MONTH, data.expiryMonth)
            addPlain(FIELD_EXPIRY_YEAR, data.expiryYear)
            addProtected(FIELD_CARD_CVV, data.cvv)
            addPlain(FIELD_BANK_NAME, data.bankName)
            addPlain(FIELD_BANK_BRANCH, data.bankBranch)
            addPlain(FIELD_CARD_TYPE, data.cardType.name)
            addPlain(FIELD_BILLING_ADDRESS, data.billingAddress)
            addPlain(FIELD_BRAND, data.brand)
            addPlain(FIELD_NICKNAME, data.nickname)
            addPlain(FIELD_VALID_FROM_MONTH, data.validFromMonth)
            addPlain(FIELD_VALID_FROM_YEAR, data.validFromYear)
            addProtected(FIELD_PIN, data.pin)
            addProtected(FIELD_IBAN, data.iban)
            addProtected(FIELD_SWIFT_BIC, data.swiftBic)
            addProtected(FIELD_ROUTING_NUMBER, data.routingNumber)
            addProtected(FIELD_ACCOUNT_NUMBER, data.accountNumber)
            addPlain(FIELD_BRANCH_CODE, data.branchCode)
            addPlain(FIELD_CURRENCY, data.currency)
            addPlain(FIELD_CUSTOMER_SERVICE_PHONE, data.customerServicePhone)

            val used = bankCardManagedFields.mapTo(mutableSetOf()) { it.lowercase(Locale.ROOT) }
            data.customFields.forEach { field ->
                val label = field.label.trim()
                if (!field.isValid() || label.isEmpty()) return@forEach
                if (label.startsWith("Monica") ||
                    label.startsWith("monica.content.wallet.") ||
                    label.startsWith("_etm_")
                ) {
                    return@forEach
                }
                if (!used.add(label.lowercase(Locale.ROOT))) return@forEach
                val value = if (field.type == SecureCustomFieldType.HIDDEN) {
                    encrypted(field.value)
                } else {
                    EntryValue.Plain(field.value)
                }
                add(label to value)
            }
        }

    private fun walletBankCard(draft: ActiveVaultCreateDraft): BankCardData? =
        draft.secureItem?.let(::walletBankCardOrNull)

    private fun walletBankCard(draft: ActiveVaultPasswordDraft): BankCardData? {
        val secureItem = draft.secureItem
        if (secureItem != null && secureItem.kind != ActiveVaultWritableKind.BANK_CARD) return null
        return secureItem?.let(::walletBankCardOrNull)
    }

    private fun walletBankCardOrNull(
        secureItem: ActiveVaultWalletDraft,
    ): BankCardData? {
        if (secureItem.kind != ActiveVaultWritableKind.BANK_CARD) return null
        return CardWalletDataCodec.parseBankCardData(secureItem.data)
    }

    fun isValidWalletData(kind: ActiveVaultWritableKind, data: String): Boolean = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> {
            val card = CardWalletDataCodec.parseBankCardData(data) ?: return false
            listOf(
                card.cardNumber,
                card.cardholderName,
                card.bankName,
                card.nickname,
                card.brand,
                card.iban,
                card.accountNumber,
            ).any { it.isNotBlank() } || card.customFields.any { it.isValid() }
        }

        ActiveVaultWritableKind.DOCUMENT -> {
            val document = CardWalletDataCodec.parseDocumentData(data) ?: return false
            document.documentNumber.isNotBlank() ||
                document.displayFullName().isNotBlank() ||
                document.title.isNotBlank()
        }

        ActiveVaultWritableKind.BILLING_ADDRESS -> {
            val address = CardWalletDataCodec.parseBillingAddressData(data) ?: return false
            !address.isEmpty()
        }

        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> {
            val account = CardWalletDataCodec.parsePaymentAccountData(data) ?: return false
            !account.isEmpty()
        }

        else -> false
    }

    /**
     * Decodes the canonical bank-card shape from one active-vault entry.
     *
     * It never reads Room or a legacy row and never guesses a field from a
     * different type. Extra KDBX fields become display-only custom fields.
     */
    fun bankCardData(entry: ActiveVaultEntry): BankCardData? {
        fun field(name: String): String =
            entry.customFields.entries
                .firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }
                ?.value
                .orEmpty()

        fun hasAny(vararg names: String): Boolean = names.any { field(it).isNotBlank() }

        val card = BankCardData(
            cardNumber = field(FIELD_CARD_NUMBER),
            cardholderName = field(FIELD_CARD_HOLDER),
            expiryMonth = field(FIELD_EXPIRY_MONTH),
            expiryYear = field(FIELD_EXPIRY_YEAR),
            cvv = field(FIELD_CARD_CVV),
            bankName = field(FIELD_BANK_NAME),
            bankBranch = field(FIELD_BANK_BRANCH),
            cardholderFirstName = field(FIELD_CARDHOLDER_FIRST_NAME),
            cardholderMiddleName = field(FIELD_CARDHOLDER_MIDDLE_NAME),
            cardholderLastName = field(FIELD_CARDHOLDER_LAST_NAME),
            cardType = CardType.entries.firstOrNull {
                it.name.equals(field(FIELD_CARD_TYPE).trim(), ignoreCase = true)
            } ?: CardType.CREDIT,
            billingAddress = field(FIELD_BILLING_ADDRESS),
            brand = field(FIELD_BRAND),
            nickname = field(FIELD_NICKNAME),
            validFromMonth = field(FIELD_VALID_FROM_MONTH),
            validFromYear = field(FIELD_VALID_FROM_YEAR),
            pin = field(FIELD_PIN),
            iban = field(FIELD_IBAN),
            swiftBic = field(FIELD_SWIFT_BIC),
            routingNumber = field(FIELD_ROUTING_NUMBER),
            accountNumber = field(FIELD_ACCOUNT_NUMBER),
            branchCode = field(FIELD_BRANCH_CODE),
            currency = field(FIELD_CURRENCY),
            customerServicePhone = field(FIELD_CUSTOMER_SERVICE_PHONE),
            customFields = bankCardExtraFields(entry),
        )
        val structuredNonBlank = hasAny(
            FIELD_CARD_NUMBER,
            FIELD_CARD_HOLDER,
            FIELD_CARDHOLDER_FIRST_NAME,
            FIELD_CARDHOLDER_MIDDLE_NAME,
            FIELD_CARDHOLDER_LAST_NAME,
            FIELD_EXPIRY_MONTH,
            FIELD_EXPIRY_YEAR,
            FIELD_CARD_CVV,
            FIELD_BANK_NAME,
            FIELD_BANK_BRANCH,
            FIELD_BILLING_ADDRESS,
            FIELD_BRAND,
            FIELD_NICKNAME,
            FIELD_PIN,
            FIELD_IBAN,
            FIELD_SWIFT_BIC,
            FIELD_ROUTING_NUMBER,
            FIELD_ACCOUNT_NUMBER,
            FIELD_BRANCH_CODE,
            FIELD_CURRENCY,
            FIELD_CUSTOMER_SERVICE_PHONE,
        )
        return card.takeIf { structuredNonBlank || it.customFields.isNotEmpty() }
    }

    private fun bankCardExtraFields(entry: ActiveVaultEntry): List<SecureCustomField> {
        val reserved = buildSet {
            addAll(listOf("Title", "UserName", "Password", "URL", "Notes"))
            addAll(bankCardManagedFields)
            add(FIELD_ITEM_TYPE)
            add(FIELD_ITEM_DATA)
            add(FIELD_ITEM_NOTES)
            add(FIELD_ITEM_ID)
            add(FIELD_IMAGE_PATHS)
            add(FIELD_IS_FAVORITE)
        }.mapTo(mutableSetOf()) { it.lowercase(Locale.ROOT) }
        return entry.customFields.entries.mapNotNull { (name, value) ->
            val label = name.trim()
            if (label.isEmpty() || label.lowercase(Locale.ROOT) in reserved) return@mapNotNull null
            if (label.startsWith("Monica") ||
                label.startsWith("monica.content.wallet.") ||
                label.startsWith("_etm_") ||
                KeePassTotpCodec.isOtpField(label)
            ) {
                return@mapNotNull null
            }
            if (value.isBlank()) return@mapNotNull null
            SecureCustomField(label = label, value = value, type = SecureCustomFieldType.TEXT)
        }
    }

    /**
     * Builds the canonical typed JSON used by the wallet editor.
     *
     * [baseJson] preserves members the editor does not expose. Editor values
     * overwrite the known keys. An invalid enum value returns an empty string,
     * which the service rejects before the write port.
     */
    fun buildWalletJson(
        kind: ActiveVaultWritableKind,
        baseJson: String?,
        values: Map<String, String>,
    ): String {
        val encoded = runCatching {
            when (kind) {
                ActiveVaultWritableKind.BANK_CARD -> {
                    val base = baseJson?.let { CardWalletDataCodec.parseBankCardData(it) }
                        ?: BankCardData(
                            cardNumber = "",
                            cardholderName = "",
                            expiryMonth = "",
                            expiryYear = "",
                        )
                    CardWalletDataCodec.encodeBankCardData(applyBankCardValues(base, values))
                }
                ActiveVaultWritableKind.DOCUMENT -> {
                    val base = baseJson?.let { CardWalletDataCodec.parseDocumentData(it) }
                        ?: DocumentData(
                            documentType = DocumentType.ID_CARD,
                            documentNumber = "",
                            fullName = "",
                        )
                    CardWalletDataCodec.encodeDocumentData(applyDocumentValues(base, values))
                }
                ActiveVaultWritableKind.BILLING_ADDRESS -> {
                    val base = baseJson?.let { CardWalletDataCodec.parseBillingAddressData(it) }
                        ?: BillingAddressData()
                    CardWalletDataCodec.encodeBillingAddressData(applyAddressValues(base, values))
                }
                ActiveVaultWritableKind.PAYMENT_ACCOUNT -> {
                    val base = baseJson?.let { CardWalletDataCodec.parsePaymentAccountData(it) }
                        ?: PaymentAccountData()
                    CardWalletDataCodec.encodePaymentAccountData(
                        applyPaymentValues(base, values)
                    )
                }
                else -> return ""
            }
        }.getOrElse { return "" }
        val typed = runCatching { json.parseToJsonElement(encoded).jsonObject }
            .getOrElse { return "" }
        val base = baseJson
            ?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
            ?: return typed.toString()
        return JsonObject(base + typed).toString()
    }

    /** Editor values for one wallet entry; secrets stay in memory only. */
    fun walletFieldValues(
        kind: ActiveVaultWritableKind,
        entry: ActiveVaultEntry,
    ): Map<String, String> = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> bankCardData(entry)?.let { card ->
            mapOf(
                "cardNumber" to card.cardNumber,
                "cardholderName" to card.cardholderName,
                "expiryMonth" to card.expiryMonth,
                "expiryYear" to card.expiryYear,
                "cvv" to card.cvv,
                "bankName" to card.bankName,
                "brand" to card.brand,
                "nickname" to card.nickname,
                "billingAddress" to card.billingAddress,
            )
        }.orEmpty()

        ActiveVaultWritableKind.DOCUMENT -> documentData(entry)?.let { document ->
            mapOf(
                "documentType" to document.documentType.name,
                "documentNumber" to document.documentNumber,
                "fullName" to document.fullName,
                "issuedDate" to document.issuedDate,
                "expiryDate" to document.expiryDate,
                "issuedBy" to document.issuedBy,
                "nationality" to document.nationality,
                "additionalInfo" to document.additionalInfo,
            )
        }.orEmpty()

        ActiveVaultWritableKind.BILLING_ADDRESS -> billingAddressData(entry)?.let { address ->
            mapOf(
                "fullName" to address.fullName,
                "company" to address.company,
                "streetAddress" to address.streetAddress,
                "apartment" to address.apartment,
                "city" to address.city,
                "stateProvince" to address.stateProvince,
                "postalCode" to address.postalCode,
                "country" to address.country,
                "phone" to address.phone,
                "email" to address.email,
            )
        }.orEmpty()

        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> paymentAccountData(entry)?.let { account ->
            mapOf(
                "provider" to account.provider,
                "accountName" to account.accountName,
                "accountHolderName" to account.accountHolderName,
                "email" to account.email,
                "phone" to account.phone,
                "username" to account.username,
                "accountId" to account.accountId,
                "maskedAccountNumber" to account.maskedAccountNumber,
            )
        }.orEmpty()

        else -> emptyMap()
    }

    fun walletBaseJson(
        kind: ActiveVaultWritableKind,
        entry: ActiveVaultEntry,
    ): String? = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> null
        ActiveVaultWritableKind.DOCUMENT,
        ActiveVaultWritableKind.BILLING_ADDRESS,
        ActiveVaultWritableKind.PAYMENT_ACCOUNT ->
            entry.customFields[FIELD_ITEM_DATA]?.takeIf { it.isNotBlank() }
        else -> null
    }

    fun documentData(entry: ActiveVaultEntry): DocumentData? =
        entry.customFields[FIELD_ITEM_DATA]
            ?.takeIf { it.isNotBlank() }
            ?.let { CardWalletDataCodec.parseDocumentData(it) }

    fun billingAddressData(entry: ActiveVaultEntry): BillingAddressData? =
        entry.customFields[FIELD_ITEM_DATA]
            ?.takeIf { it.isNotBlank() }
            ?.let { CardWalletDataCodec.parseBillingAddressData(it) }

    fun paymentAccountData(entry: ActiveVaultEntry): PaymentAccountData? =
        entry.customFields[FIELD_ITEM_DATA]
            ?.takeIf { it.isNotBlank() }
            ?.let { CardWalletDataCodec.parsePaymentAccountData(it) }

    private fun applyBankCardValues(
        base: BankCardData,
        values: Map<String, String>,
    ): BankCardData = base.copy(
        cardNumber = values["cardNumber"] ?: base.cardNumber,
        cardholderName = values["cardholderName"] ?: base.cardholderName,
        expiryMonth = values["expiryMonth"] ?: base.expiryMonth,
        expiryYear = values["expiryYear"] ?: base.expiryYear,
        cvv = values["cvv"] ?: base.cvv,
        bankName = values["bankName"] ?: base.bankName,
        brand = values["brand"] ?: base.brand,
        nickname = values["nickname"] ?: base.nickname,
        billingAddress = values["billingAddress"] ?: base.billingAddress,
    )

    private fun applyDocumentValues(
        base: DocumentData,
        values: Map<String, String>,
    ): DocumentData = base.copy(
        documentType = values["documentType"]
            ?.let { raw -> DocumentType.valueOf(raw.trim().uppercase(Locale.ROOT)) }
            ?: base.documentType,
        documentNumber = values["documentNumber"] ?: base.documentNumber,
        fullName = values["fullName"] ?: base.fullName,
        issuedDate = values["issuedDate"] ?: base.issuedDate,
        expiryDate = values["expiryDate"] ?: base.expiryDate,
        issuedBy = values["issuedBy"] ?: base.issuedBy,
        nationality = values["nationality"] ?: base.nationality,
        additionalInfo = values["additionalInfo"] ?: base.additionalInfo,
    )

    private fun applyAddressValues(
        base: BillingAddressData,
        values: Map<String, String>,
    ): BillingAddressData = base.copy(
        fullName = values["fullName"] ?: base.fullName,
        company = values["company"] ?: base.company,
        streetAddress = values["streetAddress"] ?: base.streetAddress,
        apartment = values["apartment"] ?: base.apartment,
        city = values["city"] ?: base.city,
        stateProvince = values["stateProvince"] ?: base.stateProvince,
        postalCode = values["postalCode"] ?: base.postalCode,
        country = values["country"] ?: base.country,
        phone = values["phone"] ?: base.phone,
        email = values["email"] ?: base.email,
    )

    private fun applyPaymentValues(
        base: PaymentAccountData,
        values: Map<String, String>,
    ): PaymentAccountData = base.copy(
        provider = values["provider"] ?: base.provider,
        accountName = values["accountName"] ?: base.accountName,
        accountHolderName = values["accountHolderName"] ?: base.accountHolderName,
        email = values["email"] ?: base.email,
        phone = values["phone"] ?: base.phone,
        username = values["username"] ?: base.username,
        accountId = values["accountId"] ?: base.accountId,
        maskedAccountNumber = values["maskedAccountNumber"]
            ?: base.maskedAccountNumber,
    )

    private fun passwordFields(
        title: String,
        userName: String,
        password: String,
        url: String,
        notes: String,
    ): List<Pair<String, EntryValue>> = listOf(
        "Title" to EntryValue.Plain(title),
        "UserName" to EntryValue.Plain(userName),
        "Password" to encrypted(password),
        "URL" to EntryValue.Plain(url),
        "Notes" to EntryValue.Plain(notes),
    )

    private fun otpFields(
        data: TotpData,
        title: String,
    ): List<Pair<String, EntryValue>> = KeePassTotpCodec.toKeePassFields(data, title)
        .map { (name, value) ->
            name to if (KeePassTotpCodec.isSecretField(name)) {
                encrypted(value)
            } else {
                EntryValue.Plain(value)
            }
        }

    private fun otpAssociatedAppFields(
        data: TotpData,
    ): List<Pair<String, EntryValue>> = data.associatedApp.trim()
        .takeIf { it.isNotEmpty() }
        ?.let { listOf(FIELD_APP_PACKAGE_NAME to EntryValue.Plain(it)) }
        .orEmpty()

    private fun appBindingFields(
        appName: String,
        appPackageName: String,
    ): List<Pair<String, EntryValue>> = buildList {
        val packages = appPackageName.trim()
        val names = appName.trim()
        if (packages.isNotEmpty()) add(FIELD_APP_PACKAGE_NAME to EntryValue.Plain(packages))
        if (names.isNotEmpty()) add(FIELD_APP_NAME to EntryValue.Plain(names))
    }

    private fun appBindingsMatch(
        entry: ActiveVaultEntry,
        draft: ActiveVaultPasswordDraft,
    ): Boolean {
        fun normalized(packages: String, names: String) =
            parseLinkedAppBindings(packages, names).associate {
                it.packageName.trim().lowercase(Locale.ROOT) to it.appName.trim()
            }
        val expected = normalized(draft.appPackageName, draft.appName)
        val actual = normalized(
            fieldValue(entry.customFields, FIELD_APP_PACKAGE_NAME),
            fieldValue(entry.customFields, FIELD_APP_NAME),
        )
        return expected == actual
    }

    private fun encrypted(value: String): EntryValue =
        EntryValue.Encrypted(EncryptedValue.fromString(value))

    /** Decodes the stored NoteData envelope without touching legacy Room rows. */
    fun decodeNoteData(itemData: String): NoteData? = runCatching {
        json.decodeFromString(NoteData.serializer(), itemData)
    }.getOrNull()
}
