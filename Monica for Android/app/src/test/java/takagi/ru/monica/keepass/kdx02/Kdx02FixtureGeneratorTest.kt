package takagi.ru.monica.keepass.kdx02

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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One-off generator for the committed KDX-02-A test fixtures.
 *
 * The generated files are fictional test material. This test is intentionally
 * kept in the allowed KDX-02 test package so the fixture provenance remains
 * reproducible without adding a production fixture writer.
 */
class Kdx02FixtureGeneratorTest {
    @Test
    fun generateFixtures() {
        val fixtureDir = projectFile("app/src/test/resources/kdx02")
        fixtureDir.mkdirs()

        val keyBytes = ByteArray(32) { index -> (index + 17).toByte() }
        val wrongKeyBytes = ByteArray(32) { index -> (index + 91).toByte() }
        val keyFileXml = Credentials.createKeyfile(keyBytes).toByteArray()
        val wrongKeyFileXml = Credentials.createKeyfile(wrongKeyBytes).toByteArray()
        File(fixtureDir, "kdx02-keyfile.xml").writeBytes(keyFileXml)
        File(fixtureDir, "kdx02-wrong-keyfile.xml").writeBytes(wrongKeyFileXml)

        writeDatabase(
            target = File(fixtureDir, "password.kdbx"),
            credentials = passwordCredentials("kdx02-password-fixture"),
            databaseName = "KDX02 password fixture",
            fixtureEntries = listOf(
                entry(
                    title = "KDX02_ACTIVE_ALPHA",
                    userName = "KDX02_ACTIVE_USER_ALPHA",
                    password = "kdx02-entry-secret-alpha",
                    notes = "KDX02_ACTIVE_NOTE_ALPHA",
                    custom = "KDX02_ACTIVE_CUSTOM_ALPHA",
                ),
                entry(
                    title = "KDX02_ACTIVE_BETA",
                    userName = "KDX02_ACTIVE_USER_BETA",
                    password = "kdx02-entry-secret-beta",
                    notes = "KDX02_ACTIVE_NOTE_BETA",
                    custom = "KDX02_ACTIVE_CUSTOM_BETA",
                ),
            ),
        )

        writeDatabase(
            target = File(fixtureDir, "keyfile-only.kdbx"),
            credentials = Credentials.from(keyFileXml),
            databaseName = "KDX02 keyfile-only fixture",
            fixtureEntries = listOf(
                entry(
                    title = "KDX02_KEYONLY_ENTRY",
                    userName = "KDX02_KEYONLY_USER",
                    password = "kdx02-entry-secret-keyonly",
                    notes = "KDX02_KEYONLY_NOTE",
                    custom = "KDX02_KEYONLY_CUSTOM",
                ),
            ),
        )

        writeDatabase(
            target = File(fixtureDir, "combined.kdbx"),
            credentials = Credentials.from(
                EncryptedValue.fromString("kdx02-combined-passphrase"),
                keyFileXml,
            ),
            databaseName = "KDX02 combined fixture",
            fixtureEntries = listOf(
                entry(
                    title = "KDX02_COMBINED_ENTRY",
                    userName = "KDX02_COMBINED_USER",
                    password = "kdx02-entry-secret-combined",
                    notes = "KDX02_COMBINED_NOTE",
                    custom = "KDX02_COMBINED_CUSTOM",
                ),
            ),
        )

        writeDatabase(
            target = File(fixtureDir, "other-registered.kdbx"),
            credentials = passwordCredentials("kdx02-other-passphrase"),
            databaseName = "KDX02 other registered fixture",
            fixtureEntries = listOf(
                entry(
                    title = "KDX02_OTHER_DB_ENTRY",
                    userName = "KDX02_OTHER_DB_USER",
                    password = "kdx02-entry-secret-other",
                    notes = "KDX02_OTHER_DB_NOTE",
                    custom = "KDX02_OTHER_DB_CUSTOM",
                ),
            ),
        )

        val passwordBytes = File(fixtureDir, "password.kdbx").readBytes()
        File(fixtureDir, "corrupted.kdbx").writeBytes(
            passwordBytes.copyOf().also { bytes -> bytes[8] = 0x7f },
        )

        assertTrue(File(fixtureDir, "password.kdbx").length() > 0L)
        assertTrue(File(fixtureDir, "keyfile-only.kdbx").length() > 0L)
        assertTrue(File(fixtureDir, "combined.kdbx").length() > 0L)
        assertTrue(File(fixtureDir, "other-registered.kdbx").length() > 0L)
        assertTrue(File(fixtureDir, "corrupted.kdbx").length() > 0L)
    }

    private fun writeDatabase(
        target: File,
        credentials: Credentials,
        databaseName: String,
        fixtureEntries: List<Entry>,
    ) {
        val random = FixtureRandom(seedFor(databaseName))
        val base = KeePassDatabase.Ver4x.create(
            rootName = "KDX02 Root",
            meta = Meta(
                generator = "Monica KDX-02-A fixture",
                name = databaseName,
                settingsChanged = fixtureInstant,
                nameChanged = fixtureInstant,
                descriptionChanged = fixtureInstant,
                defaultUserChanged = fixtureInstant,
            ),
            credentials = credentials,
            random = random,
        )
        val fastDatabase = base.copy(
            header = base.header.copy(
                kdfParameters = KdfParameters.Aes(
                    rounds = 100U,
                    seed = ByteArray(32) { index -> (index + 3).toByte() }.toByteString(),
                ),
            ),
            content = base.content.copy(
                group = base.content.group.copy(
                    uuid = UUID.nameUUIDFromBytes("kdx02-root:$databaseName".toByteArray()),
                    times = fixtureTime(),
                    entries = fixtureEntries,
                ),
            ),
        )

        target.outputStream().use { output ->
            fastDatabase.encode(output, random = random)
        }
    }

    private fun entry(
        title: String,
        userName: String,
        password: String,
        notes: String,
        custom: String,
    ) = Entry(
        uuid = UUID.nameUUIDFromBytes("kdx02:$title".toByteArray()),
        times = fixtureTime(),
        fields = EntryFields.of(
            "Title" to EntryValue.Plain(title),
            "UserName" to EntryValue.Plain(userName),
            "Password" to EntryValue.Encrypted(EncryptedValue.fromString(password)),
            "URL" to EntryValue.Plain("https://example.invalid/kdx02"),
            "Notes" to EntryValue.Plain(notes),
            "KDX02_CUSTOM" to EntryValue.Plain(custom),
        ),
    )

    private fun passwordCredentials(password: String): Credentials =
        Credentials.from(EncryptedValue.fromString(password))

    private fun seedFor(label: String): Long =
        label.fold(0x4b44583032L) { acc, character -> acc * 31L + character.code }

    private fun fixtureTime(): TimeData = TimeData(
        creationTime = fixtureInstant,
        lastAccessTime = fixtureInstant,
        lastModificationTime = fixtureInstant,
        locationChanged = fixtureInstant,
        expiryTime = null,
        expires = false,
        usageCount = 0,
    )

    /**
     * Test-only deterministic byte source. It must never be used for real KDBX
     * material; it exists only to make committed fixture bytes reproducible.
     */
    private class FixtureRandom(seed: Long) : SecureRandom() {
        private var state = seed

        override fun nextBytes(bytes: ByteArray) {
            for (index in bytes.indices) {
                state = state * 6364136223846793005L + 1442695040888963407L
                bytes[index] = (state ushr 56).toByte()
            }
        }
    }

    private fun projectFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        error("Unable to find project directory: $relativePath")
    }

    private companion object {
        val fixtureInstant: Instant = Instant.parse("2026-01-01T00:00:00Z")
    }
}
