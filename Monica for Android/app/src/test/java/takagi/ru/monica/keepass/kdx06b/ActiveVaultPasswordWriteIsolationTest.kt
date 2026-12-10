package takagi.ru.monica.keepass.kdx06b

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultLegacyStateSnapshot
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

class ActiveVaultPasswordWriteIsolationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `legacy files stay unchanged and never receive plaintext`() = runBlocking {
        val root = temporaryFolder.root.toPath()
        val legacyRoom = root.resolve("legacy-room/monica.db").toFile().apply {
            parentFile?.mkdirs()
            writeText(
                """
                CREATE TABLE password_entries (id INTEGER PRIMARY KEY, title TEXT, password TEXT);
                INSERT INTO password_entries VALUES (42, 'KDX06B_LEGACY_ROW', 'KDX06B_LEGACY_ROOM_SENTINEL');
                """.trimIndent()
            )
        }
        val legacyPrefs = root.resolve("shared_prefs/monica_preferences.xml").toFile().apply {
            parentFile?.mkdirs()
            writeText("<map><string name=\"legacy\">KDX06B_LEGACY_PREF_SENTINEL</string></map>")
        }
        val legacyProjection = root.resolve("legacy-room/projection.json").toFile().apply {
            parentFile?.mkdirs()
            writeText("{\"sentinel\":\"KDX06B_LEGACY_PROJECTION_SENTINEL\"}")
        }

        val harness = Kdx06bHarness(temporaryFolder)
        val before = fingerprint(root)
        val legacySnapshot = harness.legacyState.snapshotValue

        harness.create()
        harness.update(
            Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE),
            Kdx06bFixture.updatedDraft(),
        )
        harness.delete(Kdx06bFixture.key(Kdx05aFixture.PASSWORD_TITLE))

        val after = fingerprint(root)
        assertEquals("write path added or removed a file", before.keys, after.keys)
        before.keys
            .filter { relative -> relative != harness.file.name }
            .forEach { relative ->
                assertEquals("legacy file $relative changed", before[relative], after[relative])
            }
        assertTrue(legacyRoom.isFile)
        assertTrue(legacyPrefs.isFile)
        assertTrue(legacyProjection.isFile)

        val diskBytes = filesUnder(root).associateWith { path -> Files.readAllBytes(path) }
        listOf(
            Kdx06bFixture.NEW_TITLE,
            Kdx06bFixture.NEW_USER,
            Kdx06bFixture.NEW_SECRET,
            Kdx06bFixture.NEW_NOTE,
            Kdx06bFixture.UPDATED_TITLE,
            Kdx06bFixture.UPDATED_USER,
            Kdx06bFixture.UPDATED_SECRET,
            Kdx06bFixture.LEGACY_BOUND_NOTE_VALUE,
        ).forEach { marker ->
            diskBytes.forEach { (path, bytes) ->
                assertFalse(
                    "plaintext $marker leaked to $path",
                    containsAscii(bytes, marker),
                )
            }
        }
        assertEquals(
            legacySnapshot,
            harness.legacyState.snapshotValue,
        )
        assertEquals(3, harness.port.commits)
    }

    @Test
    fun `failed writes leave every file unchanged`() = runBlocking {
        val root = temporaryFolder.root.toPath()
        val legacyRoom = root.resolve("legacy-room/monica.db").toFile().apply {
            parentFile?.mkdirs()
            writeText("KDX06B_LEGACY_ROOM_SENTINEL")
        }
        val harness = Kdx06bHarness(temporaryFolder)
        val before = fingerprint(root)
        harness.port.behavior = Kdx06bBehavior.FailWithException

        val result = harness.create(rebase = false)

        assertTrue(result is VaultWriteOutcome.Rejected)
        assertEquals(before, fingerprint(root))
        assertEquals(0, harness.port.commits)
        assertTrue(legacyRoom.isFile)
    }

    @Test
    fun `write service has no Room or persistence dependency`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWrite.kt"
        ).readText()
        val code = source
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            .replace(Regex("//[^\n]*"), "")

        listOf(
            "import takagi.ru.monica.data",
            "import androidx.room",
            "import android.",
            "PasswordEntry",
            "SecureItem",
            "PasswordDatabase",
            "LocalKeePassDatabase",
            "SharedPreferences",
            "DataStore",
            "FileOutputStream",
            "openFileOutput",
            "ContentResolver",
            "writeBytes",
            "writeText",
            "encryptedPassword",
            "keepassDatabaseId",
            "RoomDatabase",
            "@Entity",
            "@Dao",
            "Dao",
            "Repository",
        ).forEach { forbidden ->
            assertFalse(
                "ActiveVaultPasswordWrite.kt must not depend on $forbidden",
                code.contains(forbidden),
            )
        }
        assertTrue(code.contains("ActiveVaultAccessAuthority"))
        assertTrue(code.contains("ActiveVaultLegacyStateSource"))
        assertTrue(code.contains("ActiveVaultWriteIdentityService"))
        assertTrue(code.contains("ActiveVaultKdbxMutationPort"))
    }

    @Test
    fun `production bridge is the only Android-side binding`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWriteBridge.kt"
        ).readText()
        assertTrue(source.contains("KdbxWriteSessionPort"))
        assertTrue(source.contains("writer.commit("))
        assertTrue(source.contains("KdbxWriteOutcome"))
        assertFalse(source.contains("KeePassKdbxService"))
        assertTrue(source.contains("ActiveVaultProductionLegacyStateSource"))
        assertFalse(source.contains("insertPasswordEntry"))
        assertFalse(source.contains("updatePasswordEntry("))
        assertFalse(source.contains("deletePasswordEntry"))
        assertFalse(source.contains("updateBoundNoteId"))
    }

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
