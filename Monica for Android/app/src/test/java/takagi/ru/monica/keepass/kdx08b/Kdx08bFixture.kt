package takagi.ru.monica.keepass.kdx08b

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import java.io.File
import java.util.UUID
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.model.BankCardData
import takagi.ru.monica.data.model.BillingAddressData
import takagi.ru.monica.data.model.CardWalletDataCodec
import takagi.ru.monica.data.model.DocumentData
import takagi.ru.monica.data.model.DocumentType
import takagi.ru.monica.data.model.EmbeddedWalletContent
import takagi.ru.monica.data.model.PaymentAccountData
import takagi.ru.monica.keepass.ActiveVaultContentFields
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultCreateDraft
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultEntryMapper
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.ActiveVaultWalletDraft
import takagi.ru.monica.keepass.ActiveVaultWritableKind
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bFixture

/**
 * KDX-08-B fictional fixtures.
 *
 * Every card number, document number, address, account id and note below is
 * invented. The KDBX is generated at test runtime through the real kotpass
 * codec; the committed tree carries no binary sample and no real content.
 */
internal object Kdx08bFixture {
    const val PASSWORD = Kdx05aFixture.PASSWORD
    const val DATABASE_ID = Kdx05aFixture.DATABASE_ID
    const val OTHER_DATABASE_ID = Kdx05aFixture.OTHER_DATABASE_ID
    const val OTHER_PASSWORD = Kdx05aFixture.OTHER_PASSWORD

    const val BANK_CARD_TITLE = "KDX08B_ACTIVE_BANK_CARD"
    const val BANK_CARD_NUMBER = "4111111111111111"
    const val BANK_CARD_CVV = "737"
    const val BANK_CARD_HOLDER = "KDX08B_CARD_HOLDER"
    const val BANK_CARD_BANK = "KDX08B_BANK"
    const val BANK_CARD_BRAND = "KDX08B_BRAND"
    const val BANK_CARD_NICKNAME = "KDX08B_NICKNAME"
    const val BANK_CARD_NOTE = "KDX08B_CARD_NOTE"

    const val DOCUMENT_TITLE = "KDX08B_ACTIVE_DOCUMENT"
    const val DOCUMENT_NUMBER = "KDX08B_DOC_123456"
    const val DOCUMENT_NAME = "KDX08B_DOC_HOLDER"
    const val DOCUMENT_NOTE = "KDX08B_DOCUMENT_NOTE"

    const val ADDRESS_TITLE = "KDX08B_ACTIVE_ADDRESS"
    const val ADDRESS_NAME = "KDX08B_ADDRESS_HOLDER"
    const val ADDRESS_STREET = "KDX08B_1_SECRET_STREET"
    const val ADDRESS_CITY = "KDX08B_CITY"
    const val ADDRESS_POSTAL = "KDX08B_90210"
    const val ADDRESS_NOTE = "KDX08B_ADDRESS_NOTE"

    const val PAYMENT_TITLE = "KDX08B_ACTIVE_PAYMENT"
    const val PAYMENT_PROVIDER = "KDX08B_PAY_PROVIDER"
    const val PAYMENT_ACCOUNT_ID = "KDX08B_ACCT_9999"
    const val PAYMENT_HOLDER = "KDX08B_PAY_HOLDER"
    const val PAYMENT_NOTE = "KDX08B_PAYMENT_NOTE"

    const val EMBEDDED_BANK_CARD_TITLE = "KDX08B_EMBEDDED_BANK_CARD"
    const val EMBEDDED_DOCUMENT_TITLE = "KDX08B_EMBEDDED_DOCUMENT"
    const val EMBEDDED_ADDRESS_TITLE = "KDX08B_EMBEDDED_ADDRESS"

    const val NEW_BANK_CARD_TITLE = "KDX08B_CREATED_BANK_CARD"
    const val NEW_BANK_CARD_NUMBER = "5555444433332222"
    const val NEW_BANK_CARD_CVV = "911"
    const val NEW_DOCUMENT_TITLE = "KDX08B_CREATED_DOCUMENT"
    const val NEW_DOCUMENT_NUMBER = "KDX08B_NEW_DOC_777"
    const val NEW_ADDRESS_TITLE = "KDX08B_CREATED_ADDRESS"
    const val NEW_ADDRESS_STREET = "KDX08B_NEW_STREET_42"
    const val NEW_PAYMENT_TITLE = "KDX08B_CREATED_PAYMENT"
    const val NEW_PAYMENT_PROVIDER = "KDX08B_NEW_PROVIDER"

    const val LEGACY_BOUND_NOTE_FIELD = "LegacyBoundNoteId"
    const val LEGACY_BOUND_NOTE_VALUE = "kdx08b-legacy-bound-note"

    fun uuid(title: String): String = Kdx05aFixture.uuid(title)

    fun sha256(file: File): String = Kdx05bFixture.sha256(file)

    fun contentKind(kind: ActiveVaultWritableKind): ActiveVaultContentKind = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> ActiveVaultContentKind.BANK_CARD
        ActiveVaultWritableKind.DOCUMENT -> ActiveVaultContentKind.DOCUMENT
        ActiveVaultWritableKind.BILLING_ADDRESS -> ActiveVaultContentKind.BILLING_ADDRESS
        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> ActiveVaultContentKind.PAYMENT_ACCOUNT
        else -> error("Not a wallet kind: $kind")
    }

    fun bankCardJson(
        cardNumber: String = BANK_CARD_NUMBER,
        cardholderName: String = BANK_CARD_HOLDER,
        expiryMonth: String = "12",
        expiryYear: String = "2030",
        cvv: String = BANK_CARD_CVV,
        bankName: String = BANK_CARD_BANK,
        brand: String = BANK_CARD_BRAND,
        nickname: String = BANK_CARD_NICKNAME,
    ): String = CardWalletDataCodec.encodeBankCardData(
        BankCardData(
            cardNumber = cardNumber,
            cardholderName = cardholderName,
            expiryMonth = expiryMonth,
            expiryYear = expiryYear,
            cvv = cvv,
            bankName = bankName,
            brand = brand,
            nickname = nickname,
        )
    )

    fun documentJson(
        documentNumber: String = DOCUMENT_NUMBER,
        fullName: String = DOCUMENT_NAME,
        documentType: DocumentType = DocumentType.PASSPORT,
    ): String = CardWalletDataCodec.encodeDocumentData(
        DocumentData(
            documentType = documentType,
            documentNumber = documentNumber,
            fullName = fullName,
        )
    )

    fun addressJson(
        streetAddress: String = ADDRESS_STREET,
        city: String = ADDRESS_CITY,
        postalCode: String = ADDRESS_POSTAL,
    ): String = CardWalletDataCodec.encodeBillingAddressData(
        BillingAddressData(
            fullName = ADDRESS_NAME,
            streetAddress = streetAddress,
            city = city,
            postalCode = postalCode,
            country = "KDX08B_COUNTRY",
        )
    )

    fun paymentJson(
        provider: String = PAYMENT_PROVIDER,
        accountId: String = PAYMENT_ACCOUNT_ID,
    ): String = CardWalletDataCodec.encodePaymentAccountData(
        PaymentAccountData(
            provider = provider,
            accountName = "KDX08B_ACCOUNT_NAME",
            accountHolderName = PAYMENT_HOLDER,
            accountId = accountId,
        )
    )

    fun draft(
        kind: ActiveVaultWritableKind,
        title: String,
        notes: String,
        json: String,
    ): ActiveVaultPasswordDraft = ActiveVaultPasswordDraft(
        kind = kind,
        title = title,
        notes = notes,
        secureItem = ActiveVaultWalletDraft(kind = kind, data = json, notes = notes),
    )

    fun bankCardDraft(
        title: String = NEW_BANK_CARD_TITLE,
        cardNumber: String = NEW_BANK_CARD_NUMBER,
        cvv: String = NEW_BANK_CARD_CVV,
    ): ActiveVaultPasswordDraft = draft(
        kind = ActiveVaultWritableKind.BANK_CARD,
        title = title,
        notes = BANK_CARD_NOTE,
        json = bankCardJson(cardNumber = cardNumber, cvv = cvv),
    )

    fun documentDraft(
        title: String = NEW_DOCUMENT_TITLE,
        documentNumber: String = NEW_DOCUMENT_NUMBER,
    ): ActiveVaultPasswordDraft = draft(
        kind = ActiveVaultWritableKind.DOCUMENT,
        title = title,
        notes = DOCUMENT_NOTE,
        json = documentJson(documentNumber = documentNumber),
    )

    fun addressDraft(
        title: String = NEW_ADDRESS_TITLE,
        street: String = NEW_ADDRESS_STREET,
    ): ActiveVaultPasswordDraft = draft(
        kind = ActiveVaultWritableKind.BILLING_ADDRESS,
        title = title,
        notes = ADDRESS_NOTE,
        json = addressJson(streetAddress = street),
    )

    fun paymentDraft(
        title: String = NEW_PAYMENT_TITLE,
        provider: String = NEW_PAYMENT_PROVIDER,
    ): ActiveVaultPasswordDraft = draft(
        kind = ActiveVaultWritableKind.PAYMENT_ACCOUNT,
        title = title,
        notes = PAYMENT_NOTE,
        json = paymentJson(provider = provider),
    )

    fun draftFor(kind: ActiveVaultWritableKind): ActiveVaultPasswordDraft = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> bankCardDraft()
        ActiveVaultWritableKind.DOCUMENT -> documentDraft()
        ActiveVaultWritableKind.BILLING_ADDRESS -> addressDraft()
        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> paymentDraft()
        else -> error("Not a wallet kind: $kind")
    }

    fun activeTitleFor(kind: ActiveVaultWritableKind): String = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> BANK_CARD_TITLE
        ActiveVaultWritableKind.DOCUMENT -> DOCUMENT_TITLE
        ActiveVaultWritableKind.BILLING_ADDRESS -> ADDRESS_TITLE
        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> PAYMENT_TITLE
        else -> error("Not a wallet kind: $kind")
    }

    fun activeJsonFor(kind: ActiveVaultWritableKind): String = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> bankCardJson()
        ActiveVaultWritableKind.DOCUMENT -> documentJson()
        ActiveVaultWritableKind.BILLING_ADDRESS -> addressJson()
        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> paymentJson()
        else -> error("Not a wallet kind: $kind")
    }

    fun secretSentinels(kind: ActiveVaultWritableKind): List<String> = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> listOf(BANK_CARD_NUMBER, BANK_CARD_CVV)
        ActiveVaultWritableKind.DOCUMENT -> listOf(DOCUMENT_NUMBER)
        ActiveVaultWritableKind.BILLING_ADDRESS -> listOf(ADDRESS_STREET, ADDRESS_POSTAL)
        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> listOf(PAYMENT_ACCOUNT_ID)
        else -> emptyList()
    }

    fun writeActive(folder: TemporaryFolder, name: String = "kdx08b-active.kdbx"): File =
        File(folder.root, name).also { it.writeBytes(activeBytes()) }

    /**
     * Reproduces the production post-commit read-back: the fields written by
     * [ActiveVaultContentFields.createFields] are mapped back into the entry
     * model exactly like the KDBX writer does.
     */
    fun createdEntry(
        createDraft: ActiveVaultCreateDraft,
        databaseId: Long = DATABASE_ID,
    ): ActiveVaultEntry {
        val base = Kdx05bFixture.decodeBytes(Kdx05aFixture.activeBytes())
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of(
                *ActiveVaultContentFields.createFields(createDraft).toTypedArray()
            ),
        )
        val database = base.copy(
            content = base.content.copy(
                group = base.content.group.copy(entries = listOf(entry)),
            ),
        )
        return ActiveVaultEntryMapper.flatten(database, databaseId).single()
    }

    fun activeBytes(): ByteArray {
        val database = Kdx05bFixture.decodeBytes(Kdx05aFixture.activeBytes())
        val group = database.content.group
        val entries = group.entries.map { entry ->
            if (entry.fields["Title"]?.content == Kdx05aFixture.PASSWORD_TITLE) {
                entry.copy(fields = entry.fields + embeddedWalletFields())
            } else {
                entry
            }
        } + listOf(
            standaloneEntry(
                kind = ActiveVaultWritableKind.BANK_CARD,
                title = BANK_CARD_TITLE,
                notes = BANK_CARD_NOTE,
                json = bankCardJson(),
            ),
            standaloneEntry(
                kind = ActiveVaultWritableKind.DOCUMENT,
                title = DOCUMENT_TITLE,
                notes = DOCUMENT_NOTE,
                json = documentJson(),
            ),
            standaloneEntry(
                kind = ActiveVaultWritableKind.BILLING_ADDRESS,
                title = ADDRESS_TITLE,
                notes = ADDRESS_NOTE,
                json = addressJson(),
            ),
            standaloneEntry(
                kind = ActiveVaultWritableKind.PAYMENT_ACCOUNT,
                title = PAYMENT_TITLE,
                notes = PAYMENT_NOTE,
                json = paymentJson(),
            ),
        )
        return Kdx05bFixture.encodeDatabase(
            database.copy(
                content = database.content.copy(
                    group = group.copy(entries = entries),
                ),
            )
        )
    }

    fun writeWithLegacyBinding(
        folder: TemporaryFolder,
        name: String = "kdx08b-bound-note.kdbx",
    ): File {
        val database = Kdx05bFixture.decodeBytes(activeBytes())
        val group = database.content.group
        val entries = group.entries.map { entry ->
            if (entry.fields["Title"]?.content == Kdx05aFixture.PASSWORD_TITLE) {
                entry.copy(
                    fields = entry.fields +
                        (LEGACY_BOUND_NOTE_FIELD to EntryValue.Plain(LEGACY_BOUND_NOTE_VALUE)),
                )
            } else {
                entry
            }
        }
        return File(folder.root, name).also { file ->
            file.writeBytes(
                Kdx05bFixture.encodeDatabase(
                    database.copy(
                        content = database.content.copy(
                            group = group.copy(entries = entries),
                        ),
                    )
                )
            )
        }
    }

    private fun embeddedWalletFields(): List<Pair<String, EntryValue>> = listOf(
        embeddedField(
            field = "monica.content.wallet.bank_card",
            itemType = ItemType.BANK_CARD,
            title = EMBEDDED_BANK_CARD_TITLE,
            data = bankCardJson(cardNumber = "4000000000000002", cvv = "321"),
        ),
        embeddedField(
            field = "monica.content.wallet.document",
            itemType = ItemType.DOCUMENT,
            title = EMBEDDED_DOCUMENT_TITLE,
            data = documentJson(documentNumber = "KDX08B_EMBEDDED_DOC_555"),
        ),
        embeddedField(
            field = "monica.content.wallet.address",
            itemType = ItemType.BILLING_ADDRESS,
            title = EMBEDDED_ADDRESS_TITLE,
            data = addressJson(streetAddress = "KDX08B_EMBEDDED_STREET_9"),
        ),
    )

    private fun embeddedField(
        field: String,
        itemType: ItemType,
        title: String,
        data: String,
    ): Pair<String, EntryValue> {
        val encoded = EmbeddedWalletContent.create(
            SecureItem(
                itemType = itemType,
                title = title,
                notes = "KDX08B_EMBEDDED_NOTE",
                itemData = data,
            )
        ).encode()
        return field to EntryValue.Encrypted(EncryptedValue.fromString(encoded))
    }

    private fun standaloneEntry(
        kind: ActiveVaultWritableKind,
        title: String,
        notes: String,
        json: String,
    ): Entry {
        val draft = ActiveVaultCreateDraft(
            kind = kind,
            title = title,
            notes = notes,
            secureItem = ActiveVaultWalletDraft(kind, json, notes),
        )
        return Entry(
            uuid = UUID.fromString(uuid(title)),
            fields = EntryFields.of(*ActiveVaultContentFields.createFields(draft).toTypedArray()),
        )
    }
}
