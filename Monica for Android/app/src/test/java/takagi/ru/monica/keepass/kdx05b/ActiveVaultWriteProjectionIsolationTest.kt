package takagi.ru.monica.keepass.kdx05b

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
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLegacyStateSnapshot
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityResult
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityService
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

class ActiveVaultWriteProjectionIsolationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `write path leaves legacy files untouched and never stores plaintext`() = runBlocking {
        val root = temporaryFolder.root.toPath()
        val active = File(temporaryFolder.root, Kdx05bFixture.ACTIVE_FILE).apply {
            writeBytes(Kdx05aFixture.activeBytes())
        }
        val legacyRoom = root.resolve("legacy-room/monica.db").toFile().apply {
            parentFile?.mkdirs()
            writeText(
                """
                CREATE TABLE password_entries (id INTEGER PRIMARY KEY, title TEXT, password TEXT);
                INSERT INTO password_entries VALUES (42, 'KDX05B_LEGACY_ROW', 'KDX05B_LEGACY_ROOM_SENTINEL');
                """.trimIndent()
            )
        }
        val legacyPrefs = root.resolve("shared_prefs/monica_preferences.xml").toFile().apply {
            parentFile?.mkdirs()
            writeText("<map><string name=\"legacy\">KDX05B_LEGACY_PREF_SENTINEL</string></map>")
        }
        val legacyProjection = root.resolve("legacy-room/projection.json").toFile().apply {
            parentFile?.mkdirs()
            writeText("{\"sentinel\":\"KDX05B_LEGACY_PROJECTION_SENTINEL\"}")
        }

        val before = fingerprint(root)
        val authority = ActiveVaultAccessAuthority()
        val lease = Kdx05bFixture.open(authority, active)
        val legacy = Kdx05bLegacyStateSource(
            ActiveVaultLegacyStateSnapshot(
                databaseId = Kdx05aFixture.DATABASE_ID,
                legacyRoomBusinessRows = 1,
                legacyRoomCipherRows = 1,
                legacyLocalEntries = 1,
            )
        )
        val port = Kdx05bWritePort(active)
        val service = ActiveVaultWriteIdentityService(authority, legacy, port)

        assertPublished(service.createRoot(lease, Kdx05bFixture.newPasswordDraft()))

        // A second write needs a fresh lease because the first commit changed the
        // source revision.
        val reopenedAuthority = ActiveVaultAccessAuthority()
        val reopenedLease = Kdx05bFixture.open(reopenedAuthority, active)
        val secondPort = Kdx05bWritePort(active)
        val secondService = ActiveVaultWriteIdentityService(
            authority = reopenedAuthority,
            legacyStateSource = legacy,
            createPort = secondPort,
        )
        assertPublished(secondService.createRoot(reopenedLease, Kdx05bFixture.newNoteDraft()))

        val after = fingerprint(root)
        assertEquals("write path added or removed a legacy file", before.keys, after.keys)
        before.keys.filter { it != Kdx05bFixture.ACTIVE_FILE }.forEach { relative ->
            assertEquals("legacy file $relative changed", before[relative], after[relative])
        }
        assertTrue(active.isFile)
        assertTrue(legacyRoom.isFile)
        assertTrue(legacyPrefs.isFile)
        assertTrue(legacyProjection.isFile)

        val diskBytes = filesUnder(root).associateWith { Files.readAllBytes(it) }
        listOf(
            Kdx05bFixture.NEW_PASSWORD_TITLE,
            Kdx05bFixture.NEW_PASSWORD_USER,
            Kdx05bFixture.NEW_PASSWORD_SECRET,
            Kdx05bFixture.NEW_PASSWORD_NOTE,
            Kdx05bFixture.NEW_NOTE_TITLE,
            Kdx05bFixture.NEW_NOTE_BODY,
        ).forEach { marker ->
            diskBytes.forEach { (path, bytes) ->
                assertFalse(
                    "plaintext $marker leaked to $path",
                    containsAscii(bytes, marker),
                )
            }
        }
        assertEquals(
            ActiveVaultLegacyStateSnapshot(
                databaseId = Kdx05aFixture.DATABASE_ID,
                legacyRoomBusinessRows = 1,
                legacyRoomCipherRows = 1,
                legacyLocalEntries = 1,
            ),
            legacy.snapshotValue,
        )
        assertEquals(2, port.commits + secondPort.commits)
    }

    @Test
    fun `failed and unfinished writes leave no local business row`() = runBlocking {
        listOf(
            Kdx05bCommitBehavior.Refuse(ActiveVaultFailure.WriteUnavailable) to false,
            Kdx05bCommitBehavior.DurableNeedsRecovery to true,
        ).forEach { (behavior, sourceChanges) ->
            val folder = temporaryFolder.newFolder()
            val root = folder.toPath()
            val active = File(folder, Kdx05bFixture.ACTIVE_FILE).apply {
                writeBytes(Kdx05aFixture.activeBytes())
            }
            val legacyRoom = root.resolve("legacy-room/monica.db").toFile().apply {
                parentFile?.mkdirs()
                writeText("KDX05B_LEGACY_ROOM_SENTINEL")
            }
            val before = fingerprint(root)
            val authority = ActiveVaultAccessAuthority()
            val lease = Kdx05bFixture.open(authority, active)
            val legacy = Kdx05bLegacyStateSource(
                ActiveVaultLegacyStateSnapshot(
                    databaseId = Kdx05aFixture.DATABASE_ID,
                    legacyRoomBusinessRows = 1,
                )
            )
            val port = Kdx05bWritePort(active).apply { this.behavior = behavior }
            val service = ActiveVaultWriteIdentityService(authority, legacy, port)

            val result = service.createRoot(lease, Kdx05bFixture.newPasswordDraft())
            when (result) {
                is ActiveVaultWriteIdentityResult.Published ->
                    error("A failed or unfinished write published ${result.identity.uiKey}")
                is ActiveVaultWriteIdentityResult.Rejected ->
                    assertEquals(
                        if (sourceChanges) {
                            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery
                        } else {
                            ActiveVaultWriteIdentityFailure.WriteFailed
                        },
                        result.failure,
                    )
            }

            val after = fingerprint(root)
            assertEquals("write path added or removed a file", before.keys, after.keys)
            assertEquals(
                "legacy Room file changed",
                before["legacy-room/monica.db"],
                after["legacy-room/monica.db"],
            )
            assertEquals(
                "legacy row changed",
                ActiveVaultLegacyStateSnapshot(
                    databaseId = Kdx05aFixture.DATABASE_ID,
                    legacyRoomBusinessRows = 1,
                ),
                legacy.snapshotValue,
            )
            if (!sourceChanges) {
                assertEquals("failed write changed the KDBX source", before, after)
            } else {
                assertTrue("durable write did not change the source", before != after)
                // The only change is the active KDBX itself.
                before.keys.filter { it != Kdx05bFixture.ACTIVE_FILE }.forEach { relative ->
                    assertEquals(before[relative], after[relative])
                }
            }
            assertTrue(legacyRoom.isFile)
        }
    }

    @Test
    fun `write identity module has no legacy persistence dependency`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultWriteIdentity.kt"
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
            "roomDatabase",
            "@Entity",
            "@Dao",
            "Dao",
            "Repository",
            "delete",
            "clear(",
        ).forEach { forbidden ->
            assertFalse(
                "ActiveVaultWriteIdentity.kt must not depend on $forbidden",
                code.contains(forbidden),
            )
        }
        assertTrue(code.contains("ActiveVaultAccessAuthority"))
        assertTrue(code.contains("ActiveVaultContentReader"))
        assertTrue(code.contains("ActiveVaultKdbxCreatePort"))
        assertTrue(code.contains("ActiveVaultLegacyStateSource"))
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

    private fun assertPublished(
        result: ActiveVaultWriteIdentityResult,
    ): ActiveVaultWriteIdentityResult.Published = when (result) {
        is ActiveVaultWriteIdentityResult.Published -> result
        is ActiveVaultWriteIdentityResult.Rejected ->
            error("Expected publication, got ${result.failure} (${result.cause})")
    }
}
