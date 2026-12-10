package takagi.ru.monica.keepass.kdx16

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.modifiers.modifyBinaries
import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.BinaryReference
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import java.util.UUID
import takagi.ru.monica.data.KeePassDatabaseSourceType
import takagi.ru.monica.data.KeePassStorageLocation
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.keepass.KdbxLoadedSession
import takagi.ru.monica.keepass.KdbxMutationPlan
import takagi.ru.monica.keepass.KeePassSourceRevision
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx05b.Kdx05bFixture

/**
 * KDX-16-A fictional fixtures.
 *
 * Every title, marker and attachment name below is invented. Databases are
 * generated at test runtime from the existing KDX-05 fictional fixture, so the
 * tree carries no committed KDBX sample and no user content.
 */
internal object Kdx16Fixture {
    const val DATABASE_ID = Kdx05aFixture.DATABASE_ID
    const val PASSWORD_TITLE = Kdx05aFixture.PASSWORD_TITLE
    const val NOTE_TITLE = Kdx05aFixture.NOTE_TITLE
    const val TOTP_TITLE = Kdx05aFixture.TOTP_TITLE

    const val PASSKEY_TITLE = "KDX16_PASSKEY"
    const val PASSKEY_CREDENTIAL_ID = "kdx16-public-credential-id"
    const val STEAM_TITLE = "KDX16_STEAM"
    const val STEAM_ATTACHMENT_NAME = "kdx16-steam.maFile"
    const val CARD_TITLE = "KDX16_CARD"
    const val ATTACHMENT_NAME = "kdx16-receipt.txt"
    const val ATTACHMENT_TEXT = "KDX16_ATTACHMENT_TEXT_MARKER"

    val credentials: Credentials =
        Credentials.from(EncryptedValue.fromString(Kdx05aFixture.PASSWORD))

    fun baseDatabase(): KeePassDatabase.Ver4x =
        Kdx05bFixture.decodeBytes(Kdx05aFixture.activeBytes())

    fun revision(seed: String, size: Long = 100L): KeePassSourceRevision =
        KeePassSourceRevision(seed, size)

    fun session(
        database: KeePassDatabase = baseDatabase(),
        sourceRevision: KeePassSourceRevision = revision("kdx16-base"),
        databaseId: Long = DATABASE_ID,
    ): KdbxLoadedSession = KdbxLoadedSession(
        database = LocalKeePassDatabase(
            id = databaseId,
            name = "KDX-16 fixture",
            filePath = "kdx16-fixture.kdbx",
            storageLocation = KeePassStorageLocation.INTERNAL,
            sourceType = KeePassDatabaseSourceType.LOCAL_INTERNAL,
        ),
        credentials = credentials,
        keePassDatabase = database,
        sourceEtag = null,
        sourceLastModified = null,
        sourceRevision = sourceRevision,
    )

    fun <T> plan(
        updatedDatabase: KeePassDatabase,
        result: T,
    ): KdbxMutationPlan<T> = KdbxMutationPlan(
        updatedDatabase = updatedDatabase,
        result = result,
    )

    fun newEntry(
        database: KeePassDatabase,
        title: String,
        fields: Map<String, EntryValue>,
        uuid: UUID = entryUuid(title),
    ): KeePassDatabase {
        val base = database as KeePassDatabase.Ver4x
        val group = base.content.group
        val entry = Entry(
            uuid = uuid,
            fields = EntryFields.of(
                "Title" to EntryValue.Plain(title),
                "UserName" to EntryValue.Plain(""),
                "Password" to EntryValue.Plain(""),
                "URL" to EntryValue.Plain(""),
                "Notes" to EntryValue.Plain(""),
                *fields.toList().toTypedArray(),
            ),
        )
        return base.copy(
            content = base.content.copy(
                group = group.copy(entries = group.entries + entry),
            ),
        )
    }

    fun updateEntryFields(
        database: KeePassDatabase,
        title: String,
        fields: Map<String, EntryValue>,
        removeFields: Set<String> = emptySet(),
    ): KeePassDatabase {
        val base = database as KeePassDatabase.Ver4x
        val group = base.content.group
        val updated = group.entries.map { entry ->
            if (entry.fields["Title"]?.content == title) {
                val withoutRemoved = removeFields.fold(entry.fields) { current, name ->
                    current - name
                }
                entry.copy(fields = withoutRemoved + fields)
            } else {
                entry
            }
        }
        return base.copy(
            content = base.content.copy(group = group.copy(entries = updated)),
        )
    }

    fun removeEntry(database: KeePassDatabase, title: String): KeePassDatabase {
        val base = database as KeePassDatabase.Ver4x
        val group = base.content.group
        return base.copy(
            content = base.content.copy(
                group = group.copy(
                    entries = group.entries.filterNot {
                        it.fields["Title"]?.content == title
                    },
                ),
            ),
        )
    }

    fun attach(
        database: KeePassDatabase,
        title: String,
        fileName: String = ATTACHMENT_NAME,
        bytes: ByteArray = ATTACHMENT_TEXT.toByteArray(),
    ): KeePassDatabase {
        val base = database as KeePassDatabase.Ver4x
        val binary = BinaryData.Uncompressed(false, bytes).toCompressed()
        val group = base.content.group
        val updated = group.entries.map { entry ->
            if (entry.fields["Title"]?.content == title) {
                entry.copy(
                    binaries = entry.binaries + BinaryReference(binary.hash, fileName),
                )
            } else {
                entry
            }
        }
        return base
            .copy(content = base.content.copy(group = group.copy(entries = updated)))
            .modifyBinaries { pool -> pool + (binary.hash to binary) }
    }

    fun passkeyDatabase(): KeePassDatabase = newEntry(
        database = baseDatabase(),
        title = PASSKEY_TITLE,
        fields = mapOf(
            "KPEX_PASSKEY_CREDENTIAL_ID" to EntryValue.Plain(PASSKEY_CREDENTIAL_ID),
            "KPEX_PASSKEY_USERNAME" to EntryValue.Plain("kdx16-passkey-user"),
            "KPEX_PASSKEY_PRIVATE_KEY_PEM" to EntryValue.Plain("kdx16-fictional-private-key"),
        ),
    )

    fun steamDatabase(): KeePassDatabase = newEntry(
        database = baseDatabase(),
        title = STEAM_TITLE,
        fields = mapOf(
            "Monica.Type" to EntryValue.Plain("steam_mafile_v1"),
            "MonicaSteamId" to EntryValue.Plain("76561190000000000"),
        ),
    ).let { database ->
        attach(
            database = database,
            title = STEAM_TITLE,
            fileName = STEAM_ATTACHMENT_NAME,
            bytes = "{\"fictional\":true}".toByteArray(),
        )
    }

    fun cardDatabase(): KeePassDatabase = newEntry(
        database = baseDatabase(),
        title = CARD_TITLE,
        fields = mapOf(
            "MonicaItemType" to EntryValue.Plain("BANK_CARD"),
            "Card Number" to EntryValue.Plain("4111111111111111"),
        ),
    )

    fun metadataOnlyDatabase(): KeePassDatabase {
        val base = baseDatabase()
        return base.copy(
            content = base.content.copy(
                meta = base.content.meta.copy(name = "KDX16 metadata rename"),
            ),
        )
    }

    fun entryUuid(title: String): UUID =
        UUID.nameUUIDFromBytes("kdx16:$title".toByteArray())

    /** UUIDs of entries shipped by the KDX-05 fictional fixture. */
    fun existingEntryUuid(title: String): UUID = UUID.fromString(Kdx05aFixture.uuid(title))
}
