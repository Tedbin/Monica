package takagi.ru.monica.keepass.kdx05a

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSource

class ActiveVaultContentProjectionIsolationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `active content reads do not write legacy paths or copy plaintext to disk`() {
        val root = temporaryFolder.root.toPath()
        val activeFile = Kdx05aFixture.writeActive(temporaryFolder)
        val legacyRoom = root.resolve("legacy-room/monica.db").toFile().apply {
            parentFile?.mkdirs()
            writeText(
                """
                CREATE TABLE password_entries (id INTEGER PRIMARY KEY, title TEXT, password TEXT);
                INSERT INTO password_entries VALUES (42, 'KDX05A_LEGACY_ROW', 'KDX05A_LEGACY_ROOM_SENTINEL');
                """.trimIndent()
            )
        }
        val legacyPrefs = root.resolve("shared_prefs/monica_preferences.xml").toFile().apply {
            parentFile?.mkdirs()
            writeText("<map><string name=\"legacy\">KDX05A_LEGACY_PREF_SENTINEL</string></map>")
        }

        val before = fingerprint(root)
        val authority = ActiveVaultAccessAuthority()
        val lease = open(authority, activeFile)
        val reader = ActiveVaultContentReader(authority)
        val index = success(reader.snapshot(lease))
        success(reader.list(index, lease, ActiveVaultContentKind.PASSWORD))
        success(reader.list(index, lease, query = "KDX05A"))
        success(reader.detail(index, lease, key(Kdx05aFixture.PASSWORD_TITLE)))
        success(reader.detail(index, lease, key(Kdx05aFixture.NOTE_TITLE)))
        success(reader.detail(index, lease, key(Kdx05aFixture.TOTP_TITLE)))
        val after = fingerprint(root)

        assertEquals("read path created or modified a legacy file", before, after)
        assertTrue(legacyRoom.isFile)
        assertTrue(legacyPrefs.isFile)

        val diskBytes = filesUnder(root).associateWith { Files.readAllBytes(it) }
        listOf(
            Kdx05aFixture.PASSWORD_SECRET,
            Kdx05aFixture.PASSWORD_USER,
            Kdx05aFixture.PASSWORD_NOTE,
            Kdx05aFixture.NOTE_BODY,
            Kdx05aFixture.TOTP_SEED,
        ).forEach { marker ->
            diskBytes.forEach { (path, bytes) ->
                assertFalse(
                    "plaintext $marker leaked to $path",
                    containsAscii(bytes, marker),
                )
            }
        }

        val metadata = index.rows.toString()
        assertFalse(metadata.contains("KDX05A_LEGACY_ROOM_SENTINEL"))
        assertFalse(metadata.contains("KDX05A_LEGACY_PREF_SENTINEL"))
        assertFalse(metadata.contains(Kdx05aFixture.PASSWORD_SECRET))
        assertFalse(metadata.contains(Kdx05aFixture.NOTE_BODY))
    }

    @Test
    fun `the read model has no legacy projection dependency`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadModel.kt"
        ).readText()
        val code = source
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            .replace(Regex("//[^\n]*"), "")

        listOf(
            "import takagi.ru.monica.data",
            "import androidx.room",
            "import android.",
            "PasswordEntryDao",
            "SecureItemDao",
            "PasswordRepository",
            "SecureItemRepository",
            "LocalKeePassDatabase",
            "encryptedPassword",
            "keepassDatabaseId",
            "keepassEntryUuid",
            "SharedPreferences",
            "DataStore",
            "FileOutputStream",
            "openFileOutput",
            "ContentResolver",
            "writeBytes",
            "writeText",
        ).forEach { forbidden ->
            assertFalse(
                "ActiveVaultContentReadModel.kt must not depend on $forbidden",
                code.contains(forbidden),
            )
        }
        assertTrue(code.contains("ActiveVaultAccessAuthority"))
        assertTrue(code.contains("authority.list"))
    }

    private fun open(authority: ActiveVaultAccessAuthority, file: File): ActiveVaultLease {
        val source = ActiveVaultSource(
            databaseId = Kdx05aFixture.DATABASE_ID,
            sourceId = "kdx05a:${file.name}",
            bytesReader = { runCatching { Files.readAllBytes(file.toPath()) }.getOrNull() },
        )
        val session = when (val opened = authority.open(
            ActiveVaultOpenRequest(
                source = source,
                credential = ActiveVaultCredential.Password(Kdx05aFixture.PASSWORD),
            ),
        )) {
            is ActiveVaultOpenResult.Opened -> opened.session
            is ActiveVaultOpenResult.Failed -> error("Expected open success, got ${opened.failure}")
        }
        return when (val granted = authority.requestMainLease(
            session,
            ActiveVaultCaller("kdx05a-home", "takagi.ru.monica"),
        )) {
            is ActiveVaultLeaseResult.Granted -> granted.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease, got ${granted.failure}")
        }
    }

    private fun key(title: String): String = requireNotNull(
        ActiveVaultContentId.of(Kdx05aFixture.DATABASE_ID, Kdx05aFixture.uuid(title))
    ).uiKey

    private fun fingerprint(root: Path): Map<String, String> =
        filesUnder(root).associate { path ->
            root.relativize(path).toString() to sha256(Files.readAllBytes(path))
        }

    private fun filesUnder(root: Path): List<Path> =
        Files.walk(root).use { stream ->
            stream.filter(Files::isRegularFile).sorted().toList()
        }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun containsAscii(bytes: ByteArray, text: String): Boolean {
        val needle = text.toByteArray()
        if (needle.isEmpty() || bytes.size < needle.size) return false
        return (0..bytes.size - needle.size).any { start ->
            needle.indices.all { offset -> bytes[start + offset] == needle[offset] }
        }
    }

    private fun <T> success(result: ActiveVaultReadResult<T>): T = when (result) {
        is ActiveVaultReadResult.Success -> result.value
        is ActiveVaultReadResult.Failure -> error("Expected success, got ${result.failure}")
    }

    private fun projectFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Unable to find project file: $relativePath")
    }
}
