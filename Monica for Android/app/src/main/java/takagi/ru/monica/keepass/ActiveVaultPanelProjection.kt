package takagi.ru.monica.keepass

import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.model.BankCardData
import takagi.ru.monica.data.model.BillingAddressData
import takagi.ru.monica.data.model.CardType
import takagi.ru.monica.data.model.CardWalletDataCodec
import takagi.ru.monica.data.model.DocumentData
import takagi.ru.monica.data.model.EmbeddedWalletContent
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.data.model.PaymentAccountData
import takagi.ru.monica.data.model.SecureCustomField
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.data.model.displayFullName

/**
 * Read-only, secret-minimised projection of KDBX entries for the IME panels.
 *
 * A list reply contains titles, labels and counters only. OTP material and
 * wallet values are produced exclusively by the explicit fetch methods and are
 * never cached in the list projection.
 */
internal object ActiveVaultPanelProjection {
    private const val MAX_ROWS = 50
    private const val MAX_FIELDS = 24
    private const val OTP_PREFIX = "otp:"
    private const val DOC_PREFIX = "doc:"
    private const val DOC_SEPARATOR = "::"

    private val walletTypes = setOf(
        ItemType.BANK_CARD.name,
        ItemType.DOCUMENT.name,
        ItemType.BILLING_ADDRESS.name,
        ItemType.PAYMENT_ACCOUNT.name,
    )

    fun list(
        entries: List<ActiveVaultEntry>,
        panel: ActiveVaultPanel,
        query: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): List<ActiveVaultPanelEntry> {
        val projected = when (panel) {
            ActiveVaultPanel.AUTHENTICATORS -> entries.mapNotNull { projectOtp(it)?.entry }
            ActiveVaultPanel.DOCUMENTS -> entries.flatMap { projectDocuments(it).map(WalletProjection::entry) }
            ActiveVaultPanel.PASSWORDS -> emptyList()
        }
        val needle = query.trim()
        return projected
            .filter { needle.isEmpty() || it.metadataText().contains(needle, ignoreCase = true) }
            .sortedWith(
                compareBy<ActiveVaultPanelEntry> { !it.isFavorite }
                    .thenBy { it.title.lowercase() }
                    .thenBy { it.subtitle.lowercase() }
            )
            .take(MAX_ROWS)
    }

    fun otp(
        entries: List<ActiveVaultEntry>,
        panel: ActiveVaultPanel,
        panelId: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): ActiveVaultPanelOtp? {
        if (panel != ActiveVaultPanel.AUTHENTICATORS) return null
        val projected = entries.asSequence()
            .mapNotNull { projectOtp(it) }
            .firstOrNull { it.entry.panelId == panelId }
            ?: return null
        val data = projected.totp
        if (!ActiveVaultOtpProjection.isUsableOtp(data)) return null
        val available = ActiveVaultOtpProjection.generateTotp(data, nowSeconds) ?: return null
        return ActiveVaultPanelOtp(
            code = available.code,
            remainingSeconds = available.remainingSeconds,
            periodSeconds = available.periodSeconds,
        )
    }

    /** Fills only the labels selected by the user, or every bounded field for quick fill. */
    fun fields(
        entries: List<ActiveVaultEntry>,
        panel: ActiveVaultPanel,
        panelId: String,
        labels: List<String>,
    ): List<ActiveVaultPanelFieldValue>? {
        if (panel != ActiveVaultPanel.DOCUMENTS) return null
        val projected = entries.asSequence()
            .flatMap { projectDocuments(it).asSequence() }
            .firstOrNull { it.entry.panelId == panelId }
            ?: return null
        val selected = if (labels.isEmpty()) {
            projected.fields
        } else {
            labels.mapNotNull { label ->
                projected.fields.firstOrNull { it.label == label }
            }
        }
        return selected
            .filter { it.value.isNotBlank() }
            .distinctBy { it.label }
            .take(MAX_FIELDS)
    }

    fun isKnownPanelId(
        entries: List<ActiveVaultEntry>,
        panel: ActiveVaultPanel,
        panelId: String,
    ): Boolean = when (panel) {
        ActiveVaultPanel.AUTHENTICATORS ->
            entries.any { projectOtp(it)?.entry?.panelId == panelId }
        ActiveVaultPanel.DOCUMENTS ->
            entries.any { entry -> projectDocuments(entry).any { it.entry.panelId == panelId } }
        ActiveVaultPanel.PASSWORDS -> false
    }

    private data class WalletProjection(
        val entry: ActiveVaultPanelEntry,
        val fields: List<ActiveVaultPanelFieldValue>,
    )

    private data class OtpProjection(
        val entry: ActiveVaultPanelEntry,
        val totp: TotpData,
    )

    /** True when the entry carries a usable OTP/HOTP secret. */
    internal fun hasOtp(entry: ActiveVaultEntry): Boolean =
        ActiveVaultOtpProjection.totpData(entry) != null

    /**
     * Explicit-fill helper for a password-bound OTP: the code is generated
     * from the freshly read entry and never from the metadata list.
     */
    internal fun otpForEntry(
        entry: ActiveVaultEntry,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): ActiveVaultPanelOtp? =
        otp(
            entries = listOf(entry),
            panel = ActiveVaultPanel.AUTHENTICATORS,
            panelId = OTP_PREFIX + entry.uuid,
            nowSeconds = nowSeconds,
        )

    private fun projectOtp(entry: ActiveVaultEntry): OtpProjection? {
        if (entry.isInRecycleBin) return null
        val data = ActiveVaultOtpProjection.totpData(entry) ?: return null
        val title = entry.title.ifBlank {
            data.issuer.ifBlank { data.accountName }
        }.ifBlank { "TOTP" }
        val subtitle = listOf(data.issuer, data.accountName)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        val available = data.otpType != OtpType.HOTP
        return OtpProjection(
            entry = ActiveVaultPanelEntry(
                panelId = OTP_PREFIX + entry.uuid,
                title = title,
                subtitle = subtitle,
                typeLabel = data.otpType.name,
                isFavorite = isFavorite(entry),
                groupPath = entry.groupPath,
                fieldLabels = emptyList(),
                otpAvailable = available,
                otpPeriodSeconds = if (available) ActiveVaultOtpProjection.periodSeconds(data) else 0,
            ),
            totp = data,
        )
    }

    private fun projectDocuments(entry: ActiveVaultEntry): List<WalletProjection> {
        if (entry.isInRecycleBin) return emptyList()
        val result = mutableListOf<WalletProjection>()
        val itemType = entry.customFields["MonicaItemType"].orEmpty().trim().uppercase()
        if (itemType in walletTypes) {
            projectStandalone(entry, itemType)?.let(result::add)
        }
        entry.customFields.forEach { (name, value) ->
            if (!name.startsWith(EmbeddedWalletContent.PREFIX) || value.isBlank()) return@forEach
            val snapshot = when (val read = EmbeddedWalletContent.read(value)) {
                is EmbeddedWalletContent.ReadResult.Available -> read.snapshot
                else -> return@forEach
            }
            val data = snapshot.itemData.toString()
            val fields = when (snapshot.kind) {
                EmbeddedWalletContent.Kind.BANK_CARD -> bankCardValues(data, emptyMap())
                EmbeddedWalletContent.Kind.DOCUMENT -> documentValues(data)
                EmbeddedWalletContent.Kind.ADDRESS -> billingAddressValues(data)
                EmbeddedWalletContent.Kind.NOTE -> null
            } ?: return@forEach
            if (fields.isEmpty()) return@forEach
            result += WalletProjection(
                entry = ActiveVaultPanelEntry(
                    panelId = DOC_PREFIX + entry.uuid + DOC_SEPARATOR + name,
                    title = snapshot.title.ifBlank { entry.title },
                    subtitle = snapshot.notes.lineSequence().firstOrNull().orEmpty().trim(),
                    typeLabel = snapshot.kind.name,
                    isFavorite = snapshot.displayItem().isFavorite,
                    groupPath = entry.groupPath,
                    fieldLabels = fields.map { it.label }.take(MAX_FIELDS),
                ),
                fields = fields,
            )
        }
        return result
    }

    private fun projectStandalone(
        entry: ActiveVaultEntry,
        itemType: String,
    ): WalletProjection? {
        val raw = entry.customFields["MonicaItemData"].orEmpty()
        val fields = when (itemType) {
            ItemType.BANK_CARD.name -> bankCardValues(raw, entry.customFields)
            ItemType.DOCUMENT.name -> documentValues(raw)
            ItemType.BILLING_ADDRESS.name -> billingAddressValues(raw)
            ItemType.PAYMENT_ACCOUNT.name -> paymentAccountValues(raw)
            else -> null
        } ?: return null
        if (fields.isEmpty()) return null
        val typeLabel = when (itemType) {
            ItemType.BANK_CARD.name -> "BANK_CARD"
            ItemType.DOCUMENT.name -> "DOCUMENT"
            ItemType.BILLING_ADDRESS.name -> "BILLING_ADDRESS"
            ItemType.PAYMENT_ACCOUNT.name -> "PAYMENT_ACCOUNT"
            else -> itemType
        }
        return WalletProjection(
            entry = ActiveVaultPanelEntry(
                panelId = DOC_PREFIX + entry.uuid,
                title = entry.title.ifBlank { fields.firstOrNull()?.value.orEmpty() },
                subtitle = listOf(
                    entry.customFields["Bank Name"].orEmpty(),
                    entry.customFields["Company"].orEmpty(),
                ).firstOrNull { it.isNotBlank() }.orEmpty(),
                typeLabel = typeLabel,
                isFavorite = isFavorite(entry),
                groupPath = entry.groupPath,
                fieldLabels = fields.map { it.label }.take(MAX_FIELDS),
            ),
            fields = fields,
        )
    }

    private fun bankCardValues(
        raw: String,
        custom: Map<String, String>,
    ): List<ActiveVaultPanelFieldValue> {
        val card = CardWalletDataCodec.parseBankCardData(raw) ?: BankCardData(
            cardNumber = custom["Card Number"].orEmpty(),
            cardholderName = custom["Card Holder"].orEmpty(),
            expiryMonth = custom["Expiry Month"].orEmpty(),
            expiryYear = custom["Expiry Year"].orEmpty(),
            cvv = custom["Card CVV"].orEmpty(),
            bankName = custom["Bank Name"].orEmpty(),
            cardType = CardType.entries.firstOrNull {
                it.name.equals(custom["Card Type"].orEmpty(), ignoreCase = true)
            } ?: CardType.CREDIT,
            billingAddress = custom["Billing Address"].orEmpty(),
            brand = custom["Brand"].orEmpty(),
            nickname = custom["Nickname"].orEmpty(),
            validFromMonth = custom["Valid From Month"].orEmpty(),
            validFromYear = custom["Valid From Year"].orEmpty(),
            pin = custom["PIN"].orEmpty(),
            iban = custom["IBAN"].orEmpty(),
            swiftBic = custom["SWIFT/BIC"].orEmpty(),
            routingNumber = custom["Routing Number"].orEmpty(),
            accountNumber = custom["Account Number"].orEmpty(),
            branchCode = custom["Branch Code"].orEmpty(),
            currency = custom["Currency"].orEmpty(),
            customerServicePhone = custom["Customer Service Phone"].orEmpty(),
            customFields = emptyList(),
        )
        return buildList {
            add("Card Number" to card.cardNumber)
            add("Card Holder" to card.cardholderName)
            add("Expiry Month" to card.expiryMonth)
            add("Expiry Year" to card.expiryYear)
            add("Card CVV" to card.cvv)
            add("PIN" to card.pin)
            add("Account Number" to card.accountNumber)
            add("Routing Number" to card.routingNumber)
            add("IBAN" to card.iban)
            add("SWIFT/BIC" to card.swiftBic)
            add("Bank Name" to card.bankName)
            add("Branch Code" to card.branchCode)
            add("Card Type" to card.cardType.name)
            add("Billing Address" to card.billingAddress)
            add("Brand" to card.brand)
            add("Nickname" to card.nickname)
            add("Valid From Month" to card.validFromMonth)
            add("Valid From Year" to card.validFromYear)
            add("Currency" to card.currency)
            add("Customer Service Phone" to card.customerServicePhone)
            addAll(customFields(card.customFields))
            addAll(extraKeePassFields(custom, knownBankCardFields))
        }.toPanelFields()
    }

    private fun documentValues(raw: String): List<ActiveVaultPanelFieldValue> {
        val data = runCatching {
            CardWalletDataCodec.parseDocumentData(raw)
        }.getOrNull() ?: return emptyList()
        return buildList {
            add("Document Number" to data.documentNumber)
            add("Full Name" to data.displayFullName())
            add("Expiry Date" to data.expiryDate)
            add("Issued Date" to data.issuedDate)
            add("Issued By" to data.issuedBy)
            add("Nationality" to data.nationality)
            add("Additional Info" to data.additionalInfo)
            add("Passport Number" to data.passportNumber)
            add("License Number" to data.licenseNumber)
            add("SSN" to data.ssn)
            add("Username" to data.username)
            add("Email" to data.email)
            add("Phone" to data.phone)
            add("Company" to data.company)
            add("City" to data.city)
            add("State/Province" to data.stateProvince)
            add("Postal Code" to data.postalCode)
            add("Country" to data.country)
            add("Address 1" to data.address1)
            add("Address 2" to data.address2)
            add("Address 3" to data.address3)
            addAll(customFields(data.customFields))
        }.toPanelFields()
    }

    private fun billingAddressValues(raw: String): List<ActiveVaultPanelFieldValue> {
        val data = runCatching {
            CardWalletDataCodec.parseBillingAddressData(raw)
        }.getOrNull() ?: return emptyList()
        return buildList {
            add("Full Name" to data.fullName)
            add("Company" to data.company)
            add("Street Address" to data.streetAddress)
            add("Apartment" to data.apartment)
            add("Address 3" to data.addressLine3)
            add("City" to data.city)
            add("State/Province" to data.stateProvince)
            add("Postal Code" to data.postalCode)
            add("District" to data.district)
            add("Country" to data.country)
            add("Phone" to data.phone)
            add("Email" to data.email)
            add("Home Phone" to data.homePhone)
            add("Home Email" to data.homeEmail)
            add("Work Phone" to data.workPhone)
            add("Work Email" to data.workEmail)
            addAll(customFields(data.customFields))
        }.toPanelFields()
    }

    private fun paymentAccountValues(raw: String): List<ActiveVaultPanelFieldValue> {
        val data = runCatching {
            CardWalletDataCodec.parsePaymentAccountData(raw)
        }.getOrNull() ?: return emptyList()
        return buildList {
            add("Provider" to data.provider)
            add("Account Name" to data.accountName)
            add("Account Holder" to data.accountHolderName)
            add("Email" to data.email)
            add("Phone" to data.phone)
            add("Username" to data.username)
            add("Account ID" to data.accountId)
            add("Account Number" to data.maskedAccountNumber)
            add("Routing Number" to data.routingNumber)
            add("IBAN" to data.iban)
            add("SWIFT/BIC" to data.swiftBic)
            add("Billing Address" to data.billingAddress)
            add("Website" to data.website)
            add("Currency" to data.currency)
            addAll(customFields(data.customFields))
        }.toPanelFields()
    }

    private fun customFields(fields: List<SecureCustomField>): List<Pair<String, String>> =
        fields.filter { it.isValid() }.map { it.label to it.value }

    private fun extraKeePassFields(
        custom: Map<String, String>,
        known: Set<String>,
    ): List<Pair<String, String>> = custom.entries
        .filter { (name, _) ->
            name !in known &&
                !name.startsWith("Monica") &&
                !name.startsWith("monica.content.wallet.") &&
                !KeePassTotpCodec.isOtpField(name)
        }
        .map { it.key to it.value }

    private fun List<Pair<String, String>>.toPanelFields(): List<ActiveVaultPanelFieldValue> =
        mapNotNull { (label, value) ->
            val cleanLabel = label.trim()
            if (cleanLabel.isBlank() || value.isBlank()) return@mapNotNull null
            ActiveVaultPanelFieldValue(cleanLabel, value)
        }

    private fun isFavorite(entry: ActiveVaultEntry): Boolean =
        entry.customFields["MonicaIsFavorite"]?.trim()?.equals("true", ignoreCase = true) == true

    private fun ActiveVaultPanelEntry.metadataText(): String = buildString {
        append(title)
        append('\n')
        append(subtitle)
        append('\n')
        append(typeLabel)
        append('\n')
        append(groupPath)
        fieldLabels.forEach { label ->
            append('\n')
            append(label)
        }
    }

    private val knownBankCardFields = setOf(
        "Card Number",
        "Card Holder",
        "Expiry Month",
        "Expiry Year",
        "Card CVV",
        "Bank Name",
        "Card Type",
        "Billing Address",
        "Brand",
        "Nickname",
        "Valid From Month",
        "Valid From Year",
        "PIN",
        "IBAN",
        "SWIFT/BIC",
        "Routing Number",
        "Account Number",
        "Branch Code",
        "Currency",
        "Customer Service Phone",
        "Cardholder First Name",
        "Cardholder Middle Name",
        "Cardholder Last Name",
        "Bank Branch",
    )
}
