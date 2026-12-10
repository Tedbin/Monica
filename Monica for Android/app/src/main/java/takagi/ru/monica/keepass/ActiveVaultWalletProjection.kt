package takagi.ru.monica.keepass

import takagi.ru.monica.data.model.CardWalletDataCodec
import takagi.ru.monica.data.model.DocumentType
import takagi.ru.monica.data.model.displayFullName

/**
 * One display field of an active-vault wallet entry.
 *
 * The value is produced only for an explicit detail read. [secret] marks a
 * value the UI masks by default; it is a presentation hint, not an access
 * decision.
 */
internal data class ActiveVaultWalletField(
    val label: String,
    val value: String,
    val secret: Boolean = false,
)

/** Detail-only projection of one bank-card/document/address/payment entry. */
internal data class ActiveVaultWalletView(
    val kind: ActiveVaultContentKind,
    val fields: List<ActiveVaultWalletField>,
    val notes: String = "",
)

/**
 * Read-only projection of the KDX-08-B wallet kinds.
 *
 * It decodes only the canonical KDBX shapes. List rows never use this object;
 * values are read after an explicit detail request with a live lease.
 */
internal object ActiveVaultWalletProjection {
    fun view(entry: ActiveVaultEntry): ActiveVaultWalletView? =
        when (kindOf(entry)) {
            ActiveVaultContentKind.BANK_CARD -> ActiveVaultContentFields.bankCardData(entry)
                ?.let { card ->
                    ActiveVaultWalletView(
                        kind = ActiveVaultContentKind.BANK_CARD,
                        fields = listOf(
                            field("Card Number", card.cardNumber, secret = true),
                            field("Card Holder", card.cardholderName),
                            field("Expiry Month", card.expiryMonth),
                            field("Expiry Year", card.expiryYear),
                            field("Card CVV", card.cvv, secret = true),
                            field("Bank Name", card.bankName),
                            field("Bank Branch", card.bankBranch),
                            field("Brand", card.brand),
                            field("Nickname", card.nickname),
                            field("Billing Address", card.billingAddress),
                            field("Card Type", card.cardType.name),
                            field("Valid From Month", card.validFromMonth),
                            field("Valid From Year", card.validFromYear),
                            field("PIN", card.pin, secret = true),
                            field("IBAN", card.iban, secret = true),
                            field("SWIFT/BIC", card.swiftBic, secret = true),
                            field("Routing Number", card.routingNumber, secret = true),
                            field("Account Number", card.accountNumber, secret = true),
                            field("Branch Code", card.branchCode),
                            field("Currency", card.currency),
                            field("Customer Service Phone", card.customerServicePhone),
                        ) + card.customFields.map { field(it.label, it.value) },
                        notes = entry.notes,
                    )
                }

            ActiveVaultContentKind.DOCUMENT -> ActiveVaultContentFields.documentData(entry)
                ?.let { document ->
                    ActiveVaultWalletView(
                        kind = ActiveVaultContentKind.DOCUMENT,
                        fields = listOf(
                            field("Document Type", documentTypeLabel(document.documentType)),
                            field("Document Number", document.documentNumber, secret = true),
                            field("Full Name", document.displayFullName()),
                            field("Issued Date", document.issuedDate),
                            field("Expiry Date", document.expiryDate),
                            field("Issued By", document.issuedBy),
                            field("Nationality", document.nationality),
                            field("Additional Info", document.additionalInfo),
                            field("Passport Number", document.passportNumber, secret = true),
                            field("License Number", document.licenseNumber, secret = true),
                            field("SSN", document.ssn, secret = true),
                            field("Email", document.email),
                            field("Phone", document.phone),
                            field("Company", document.company),
                            field("City", document.city),
                            field("State/Province", document.stateProvince),
                            field("Postal Code", document.postalCode),
                            field("Country", document.country),
                        ) + document.customFields.map { field(it.label, it.value) },
                        notes = entry.notes,
                    )
                }

            ActiveVaultContentKind.BILLING_ADDRESS -> ActiveVaultContentFields
                .billingAddressData(entry)
                ?.let { address ->
                    ActiveVaultWalletView(
                        kind = ActiveVaultContentKind.BILLING_ADDRESS,
                        fields = listOf(
                            field("Full Name", address.fullName),
                            field("Company", address.company),
                            field("Street Address", address.streetAddress),
                            field("Apartment", address.apartment),
                            field("Address 3", address.addressLine3),
                            field("City", address.city),
                            field("State/Province", address.stateProvince),
                            field("Postal Code", address.postalCode),
                            field("District", address.district),
                            field("Country", address.country),
                            field("Phone", address.phone),
                            field("Email", address.email),
                        ) + address.customFields.map { field(it.label, it.value) },
                        notes = entry.notes,
                    )
                }

            ActiveVaultContentKind.PAYMENT_ACCOUNT -> ActiveVaultContentFields
                .paymentAccountData(entry)
                ?.let { account ->
                    ActiveVaultWalletView(
                        kind = ActiveVaultContentKind.PAYMENT_ACCOUNT,
                        fields = listOf(
                            field("Provider", account.provider),
                            field("Account Name", account.accountName),
                            field("Account Holder", account.accountHolderName),
                            field("Email", account.email),
                            field("Phone", account.phone),
                            field("Username", account.username),
                            field("Account ID", account.accountId, secret = true),
                            field(
                                "Account Number",
                                account.maskedAccountNumber,
                                secret = true,
                            ),
                            field("Routing Number", account.routingNumber, secret = true),
                            field("IBAN", account.iban, secret = true),
                            field("SWIFT/BIC", account.swiftBic, secret = true),
                            field("Billing Address", account.billingAddress),
                            field("Website", account.website),
                            field("Currency", account.currency),
                        ) + account.customFields.map { field(it.label, it.value) },
                        notes = entry.notes.ifBlank { account.notes },
                    )
                }

            else -> null
        }

    /**
     * Builds a read-only view from one embedded wallet snapshot.
     *
     * The caller has already verified the KDX-05-B parent/child relation; this
     * method only decodes the snapshot's typed payload.
     */
    fun viewFromSnapshot(
        kind: ActiveVaultContentKind,
        itemData: String,
        notes: String,
    ): ActiveVaultWalletView? {
        val synthetic = ActiveVaultEntry(
            databaseId = 0L,
            uuid = "",
            title = "",
            userName = "",
            password = "",
            url = "",
            notes = notes,
            customFields = buildMap {
                put(ActiveVaultContentFields.FIELD_ITEM_TYPE, kind.name)
                put(ActiveVaultContentFields.FIELD_ITEM_DATA, itemData)
            },
            groupPath = "",
        )
        return when (kind) {
            ActiveVaultContentKind.BANK_CARD -> {
                val card = CardWalletDataCodec.parseBankCardData(itemData) ?: return null
                ActiveVaultWalletView(
                    kind = kind,
                    fields = listOf(
                        field("Card Number", card.cardNumber, secret = true),
                        field("Card Holder", card.cardholderName),
                        field("Expiry Month", card.expiryMonth),
                        field("Expiry Year", card.expiryYear),
                        field("Card CVV", card.cvv, secret = true),
                        field("Bank Name", card.bankName),
                        field("Brand", card.brand),
                        field("Nickname", card.nickname),
                    ) + card.customFields.map { field(it.label, it.value) },
                    notes = notes,
                )
            }

            else -> view(synthetic)
        }
    }

    /** Editor rows for a fresh draft; all values start empty. */
    fun editorFields(kind: ActiveVaultWritableKind): List<ActiveVaultWalletField> =
        editorKeys(kind).map { key -> ActiveVaultWalletField(label = key, value = "") }

    /** Editor rows populated from an existing entry, preserving order. */
    fun editorFields(
        kind: ActiveVaultWritableKind,
        values: Map<String, String>,
    ): List<ActiveVaultWalletField> = editorKeys(kind).map { key ->
        ActiveVaultWalletField(label = key, value = values[key].orEmpty())
    }

    fun isSecretEditorField(key: String): Boolean = key in SECRET_KEYS

    fun kindOf(entry: ActiveVaultEntry): ActiveVaultContentKind? =
        ActiveVaultContentKind.fromMarker(
            entry.customFields[ActiveVaultContentFields.FIELD_ITEM_TYPE].orEmpty()
        )?.takeIf { it in WALLET_KINDS }

    private fun editorKeys(kind: ActiveVaultWritableKind): List<String> = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> listOf(
            "cardNumber",
            "cardholderName",
            "expiryMonth",
            "expiryYear",
            "cvv",
            "bankName",
            "brand",
            "nickname",
            "billingAddress",
        )
        ActiveVaultWritableKind.DOCUMENT -> listOf(
            "documentType",
            "documentNumber",
            "fullName",
            "issuedDate",
            "expiryDate",
            "issuedBy",
            "nationality",
            "additionalInfo",
        )
        ActiveVaultWritableKind.BILLING_ADDRESS -> listOf(
            "fullName",
            "company",
            "streetAddress",
            "apartment",
            "city",
            "stateProvince",
            "postalCode",
            "country",
            "phone",
            "email",
        )
        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> listOf(
            "provider",
            "accountName",
            "accountHolderName",
            "email",
            "phone",
            "username",
            "accountId",
            "maskedAccountNumber",
        )
        else -> emptyList()
    }

    private fun field(label: String, value: String, secret: Boolean = false): ActiveVaultWalletField =
        ActiveVaultWalletField(label = label, value = value, secret = secret)

    private fun documentTypeLabel(type: DocumentType): String = type.name

    private val WALLET_KINDS = setOf(
        ActiveVaultContentKind.BANK_CARD,
        ActiveVaultContentKind.DOCUMENT,
        ActiveVaultContentKind.BILLING_ADDRESS,
        ActiveVaultContentKind.PAYMENT_ACCOUNT,
    )

    private val SECRET_KEYS = setOf(
        "cardNumber",
        "cvv",
        "accountNumber",
        "routingNumber",
        "iban",
        "accountId",
        "maskedAccountNumber",
        "documentNumber",
        "passportNumber",
        "licenseNumber",
        "ssn",
    )
}
