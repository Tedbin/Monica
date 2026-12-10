package takagi.ru.monica.keepass.kdx05a

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import app.keemobile.kotpass.models.TimeData
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import okio.ByteString.Companion.toByteString
import org.junit.rules.TemporaryFolder

/**
 * KDX-05-A fictional KDBX fixtures.
 *
 * Every title, password, note body and OTP seed below is invented test data.
 * The fixture is generated at test runtime so the committed tree carries no
 * binary KDBX sample.
 */
internal object Kdx05aFixture {
    const val PASSWORD = "kdx05a-fixture-passphrase"
    const val OTHER_PASSWORD = "kdx05a-other-passphrase"
    const val DATABASE_ID = 7L
    const val OTHER_DATABASE_ID = 8L

    const val PASSWORD_TITLE = "KDX05A_ACTIVE_PASSWORD"
    const val PASSWORD_USER = "KDX05A_ACTIVE_USER"
    const val PASSWORD_SECRET = "kdx05a-password-secret"
    const val PASSWORD_NOTE = "KDX05A_PASSWORD_NOTE"
    const val PASSWORD_CUSTOM_LABEL = "KDX05A_ACTIVE_CUSTOM"
    const val PASSWORD_CUSTOM_VALUE = "kdx05a-custom-value"
    const val HISTORY_OLDEST_SECRET = "kdx05a-history-oldest"
    const val HISTORY_NEWER_SECRET = "kdx05a-history-newer"

    const val NOTE_TITLE = "KDX05A_ACTIVE_NOTE"
    const val NOTE_BODY = "KDX05A_NOTE_BODY_SENTINEL"

    const val TOTP_TITLE = "KDX05A_ACTIVE_TOTP"
    const val TOTP_USER = "KDX05A_TOTP_ACCOUNT"
    const val TOTP_SEED = "JBSWY3DPEHPK3PXP"

    const val OTHER_TITLE = "KDX05A_OTHER_ENTRY"
    const val OTHER_SECRET = "kdx05a-other-secret"

    fun uuid(title: String): String =
        UUID.nameUUIDFromBytes("kdx05a:$title".toByteArray()).toString()

    fun writeActive(folder: TemporaryFolder, name: String = "kdx05a-active.kdbx"): File =
        write(folder, name, activeBytes())

    fun writeActiveWithHistory(
        folder: TemporaryFolder,
        name: String = "kdx05a-active-history.kdbx",
    ): File = write(folder, name, activeBytesWithHistory())

    fun activeBytesWithHistory(): ByteArray = buildDatabase(
        databaseName = "KDX05A history fixture",
        seed = 0x4b4458303543L,
        password = PASSWORD,
        entries = listOf(
            passwordEntry(history = passwordHistory()),
            noteEntry(),
            totpEntry(),
        ),
    )

    fun writeOther(folder: TemporaryFolder, name: String = "kdx05a-other.kdbx"): File =
        write(folder, name, otherBytes())

    fun writeActiveWithRecycleBin(
        folder: TemporaryFolder,
        name: String = "kdx05a-recycle.kdbx",
        recycleBinTitle: String = "Deleted Item",
    ): Pair<File, UUID> {
        val recycleBinUuid = UUID.randomUUID()
        val deletedEntry = entry(
            title = recycleBinTitle,
            fields = arrayOf(
                "Title" to EntryValue.Plain(recycleBinTitle),
                "UserName" to EntryValue.Plain("DELETED_USER"),
                "Password" to EntryValue.Encrypted(EncryptedValue.fromString("deleted-secret")),
            ),
        )
        val recycleGroup = app.keemobile.kotpass.models.Group(
            uuid = recycleBinUuid,
            name = "Recycle Bin",
            entries = listOf(deletedEntry),
            times = fixtureTime(),
        )
        val random = FixtureRandom(0x4b4458303541L)
        val base = KeePassDatabase.Ver4x.create(
            rootName = "KDX05A Root",
            meta = Meta(
                generator = "Monica KDX-05-A fixture",
                name = "KDX05A recycle fixture",
                settingsChanged = fixtureInstant,
                nameChanged = fixtureInstant,
                descriptionChanged = fixtureInstant,
                defaultUserChanged = fixtureInstant,
                recycleBinEnabled = true,
                recycleBinUuid = recycleBinUuid,
            ),
            credentials = Credentials.from(EncryptedValue.fromString(PASSWORD)),
            random = random,
        )
        val database = base.copy(
            header = base.header.copy(
                kdfParameters = KdfParameters.Aes(
                    rounds = 100U,
                    seed = ByteArray(32) { index -> (index + 11).toByte() }.toByteString(),
                ),
            ),
            content = base.content.copy(
                group = base.content.group.copy(
                    uuid = UUID.nameUUIDFromBytes("kdx05a-root:KDX05A recycle fixture".toByteArray()),
                    times = fixtureTime(),
                    entries = listOf(passwordEntry(), noteEntry(), totpEntry()),
                    groups = listOf(recycleGroup),
                ),
            ),
        )
        val bytes = java.io.ByteArrayOutputStream().use { output ->
            database.encode(output, random = random)
            output.toByteArray()
        }
        val file = write(folder, name, bytes)
        return file to recycleBinUuid
    }

    fun activeBytes(): ByteArray = buildDatabase(
        databaseName = "KDX05A active fixture",
        seed = 0x4b4458303541L,
        password = PASSWORD,
        entries = listOf(passwordEntry(), noteEntry(), totpEntry()),
    )

    fun otherBytes(): ByteArray = buildDatabase(
        databaseName = "KDX05A other fixture",
        seed = 0x4b4458303542L,
        password = OTHER_PASSWORD,
        entries = listOf(
            entry(
                title = OTHER_TITLE,
                fields = arrayOf(
                    "Title" to EntryValue.Plain(OTHER_TITLE),
                    "UserName" to EntryValue.Plain("KDX05A_OTHER_USER"),
                    "Password" to EntryValue.Encrypted(EncryptedValue.fromString(OTHER_SECRET)),
                ),
            )
        ),
    )

    private fun buildDatabase(
        databaseName: String,
        seed: Long,
        password: String,
        entries: List<Entry>,
    ): ByteArray {
        val random = FixtureRandom(seed)
        val base = KeePassDatabase.Ver4x.create(
            rootName = "KDX05A Root",
            meta = Meta(
                generator = "Monica KDX-05-A fixture",
                name = databaseName,
                settingsChanged = fixtureInstant,
                nameChanged = fixtureInstant,
                descriptionChanged = fixtureInstant,
                defaultUserChanged = fixtureInstant,
            ),
            credentials = Credentials.from(EncryptedValue.fromString(password)),
            random = random,
        )
        val database = base.copy(
            header = base.header.copy(
                kdfParameters = KdfParameters.Aes(
                    rounds = 100U,
                    seed = ByteArray(32) { index -> (index + 11).toByte() }.toByteString(),
                ),
            ),
            content = base.content.copy(
                group = base.content.group.copy(
                    uuid = UUID.nameUUIDFromBytes("kdx05a-root:$databaseName".toByteArray()),
                    times = fixtureTime(),
                    entries = entries,
                ),
            ),
        )
        return java.io.ByteArrayOutputStream().use { output ->
            database.encode(output, random = random)
            output.toByteArray()
        }
    }

    private fun passwordEntry(history: List<Entry> = emptyList()): Entry = entry(
        title = PASSWORD_TITLE,
        fields = arrayOf(
            "Title" to EntryValue.Plain(PASSWORD_TITLE),
            "UserName" to EntryValue.Plain(PASSWORD_USER),
            "Password" to EntryValue.Encrypted(EncryptedValue.fromString(PASSWORD_SECRET)),
            "URL" to EntryValue.Plain("https://example.invalid/kdx05a"),
            "Notes" to EntryValue.Plain(PASSWORD_NOTE),
            PASSWORD_CUSTOM_LABEL to EntryValue.Plain(PASSWORD_CUSTOM_VALUE),
        ),
        history = history,
    )

    private fun passwordHistory(): List<Entry> = listOf(
        historyEntry(HISTORY_OLDEST_SECRET, fixtureInstant.minusSeconds(4 * 24 * 60 * 60)),
        historyEntry(HISTORY_OLDEST_SECRET, fixtureInstant.minusSeconds(3 * 24 * 60 * 60)),
        historyEntry("", fixtureInstant.minusSeconds(2 * 24 * 60 * 60), plain = true),
        historyEntry(HISTORY_NEWER_SECRET, fixtureInstant.minusSeconds(24 * 60 * 60)),
        historyEntry(PASSWORD_SECRET, fixtureInstant),
    )

    private fun historyEntry(
        password: String,
        modifiedAt: Instant,
        plain: Boolean = false,
    ): Entry = Entry(
        uuid = UUID.nameUUIDFromBytes("kdx05a:history:$password:$modifiedAt".toByteArray()),
        times = TimeData(
            creationTime = modifiedAt,
            lastAccessTime = modifiedAt,
            lastModificationTime = modifiedAt,
            locationChanged = modifiedAt,
            expiryTime = null,
            expires = false,
            usageCount = 0,
        ),
        fields = EntryFields.of(
            "Title" to EntryValue.Plain(PASSWORD_TITLE),
            "UserName" to EntryValue.Plain(PASSWORD_USER),
            "Password" to if (plain) EntryValue.Plain(password)
            else EntryValue.Encrypted(EncryptedValue.fromString(password)),
        ),
    )

    private fun noteEntry(): Entry = entry(
        title = NOTE_TITLE,
        fields = arrayOf(
            "Title" to EntryValue.Plain(NOTE_TITLE),
            "MonicaItemType" to EntryValue.Plain("NOTE"),
            "Notes" to EntryValue.Plain(NOTE_BODY),
            "MonicaIsFavorite" to EntryValue.Plain("false"),
        ),
    )

    private fun totpEntry(): Entry = entry(
        title = TOTP_TITLE,
        fields = arrayOf(
            "Title" to EntryValue.Plain(TOTP_TITLE),
            "UserName" to EntryValue.Plain(TOTP_USER),
            "TOTP Seed" to EntryValue.Encrypted(EncryptedValue.fromString(TOTP_SEED)),
            "TOTP Settings" to EntryValue.Plain("30;6"),
            "MonicaIsFavorite" to EntryValue.Plain("true"),
        ),
    )

    private fun entry(
        title: String,
        fields: Array<Pair<String, EntryValue>>,
        history: List<Entry> = emptyList(),
    ): Entry = Entry(
        uuid = UUID.nameUUIDFromBytes("kdx05a:$title".toByteArray()),
        times = fixtureTime(),
        fields = EntryFields.of(*fields),
        history = history,
    )

    private fun write(folder: TemporaryFolder, name: String, bytes: ByteArray): File =
        File(folder.root, name).also { file -> file.writeBytes(bytes) }

    private fun fixtureTime(): TimeData = TimeData(
        creationTime = fixtureInstant,
        lastAccessTime = fixtureInstant,
        lastModificationTime = fixtureInstant,
        locationChanged = fixtureInstant,
        expiryTime = null,
        expires = false,
        usageCount = 0,
    )

    private class FixtureRandom(seed: Long) : SecureRandom() {
        private var state = seed

        override fun nextBytes(bytes: ByteArray) {
            for (index in bytes.indices) {
                state = state * 6364136223846793005L + 1442695040888963407L
                bytes[index] = (state ushr 56).toByte()
            }
        }
    }

    private val fixtureInstant: Instant = Instant.parse("2026-01-01T00:00:00Z")
}
