package takagi.ru.monica.keepass.kdx06a

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultPasswordProjection
import takagi.ru.monica.keepass.ActiveVaultPresentationIdentity
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

class ActiveVaultHomeReadIsolationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `list projection is metadata only and uses negative handles`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val session = Kdx06aSupport.session(authority, file)
        val row = Kdx06aSupport.success(session.passwordRows()).single()
        val entry = ActiveVaultPasswordProjection.toListEntry(row)

        assertTrue(entry.id < 0L)
        assertEquals(ActiveVaultPresentationIdentity.handleFor(row.uiKey), entry.id)
        assertEquals(Kdx05aFixture.PASSWORD_TITLE, entry.title)
        assertEquals(Kdx05aFixture.PASSWORD_USER, entry.username)
        assertEquals("", entry.password)
        assertEquals("", entry.notes)
        assertEquals("", entry.authenticatorKey)
        assertEquals("", entry.keepassEntryUuid.orEmpty())
        assertEquals("", entry.customIconValue.orEmpty())
        assertFalse(entry.isFavorite)
    }

    @Test
    fun `binding candidate keeps metadata and durable uuid without a room id`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val session = Kdx06aSupport.session(authority, file)
        val row = Kdx06aSupport.success(session.passwordRows()).single()

        val candidate = ActiveVaultPasswordProjection.toBindingCandidate(row)

        assertTrue(candidate.id < 0L)
        assertEquals(row.id.nativeUuid, candidate.keepassEntryUuid)
        assertEquals(Kdx05aFixture.PASSWORD_TITLE, candidate.title)
        assertEquals(Kdx05aFixture.PASSWORD_USER, candidate.username)
        assertEquals("", candidate.password)
    }

    @Test
    fun `detail custom field projection hides internal markers and OTP fields`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val session = Kdx06aSupport.session(authority, file)
        val handle = ActiveVaultPresentationIdentity.handleFor(
            Kdx06aSupport.key(Kdx05aFixture.PASSWORD_TITLE)
        )
        val detail = Kdx06aSupport.success(session.detailByHandle(handle))
        val fields = ActiveVaultPasswordProjection.visibleCustomFields(detail)

        assertEquals(
            listOf(Kdx05aFixture.PASSWORD_CUSTOM_LABEL to Kdx05aFixture.PASSWORD_CUSTOM_VALUE),
            fields,
        )
        assertFalse(fields.any { (name, _) -> name.startsWith("Monica") })
        assertFalse(fields.any { (name, _) -> name.startsWith("KPEX_") })
        assertFalse(fields.any { (name, _) -> name.startsWith("_etm_") })
    }

    @Test
    fun `reads do not touch legacy Room or preference files`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val legacyRoom = File(temporaryFolder.root, "monica.db").apply {
            writeText("LEGACY_ROOM_SENTINEL")
        }
        val legacyPrefs = File(temporaryFolder.root, "monica_preferences.xml").apply {
            writeText("<map><string name=\"legacy\">LEGACY_PREF_SENTINEL</string></map>")
        }
        val before = snapshot(temporaryFolder.root)

        val session = Kdx06aSupport.session(authority, file)
        val rows = Kdx06aSupport.success(session.passwordRows())
        val handle = ActiveVaultPresentationIdentity.handleFor(
            Kdx06aSupport.key(Kdx05aFixture.PASSWORD_TITLE)
        )
        val detail = Kdx06aSupport.success(session.detailByHandle(handle))

        assertEquals(before, snapshot(temporaryFolder.root))
        assertEquals("LEGACY_ROOM_SENTINEL", legacyRoom.readText())
        assertTrue(legacyPrefs.readText().contains("LEGACY_PREF_SENTINEL"))
        assertFalse(rows.toString().contains("LEGACY_ROOM_SENTINEL"))
        assertFalse(rows.toString().contains("LEGACY_PREF_SENTINEL"))
        assertFalse(detail.toString().contains("LEGACY_ROOM_SENTINEL"))
    }

    @Test
    fun `production read path has no Room DAO preference or write dependency`() {
        val sources = listOf(
            "ActiveVaultHomeRead.kt",
            "ActiveVaultPasswordReadViewModel.kt",
            "ActiveVaultPasswordProjection.kt",
        )
        val code = sources.joinToString(separator = "\n") { name ->
            projectFile("app/src/main/java/takagi/ru/monica/keepass/$name").readText()
        }

        listOf(
            "import androidx.room",
            "import takagi.ru.monica.data.PasswordDatabase",
            "import takagi.ru.monica.repository",
            "import takagi.ru.monica.data.bitwarden",
            "import android.content.SharedPreferences",
            "import android.content.Context",
            "import androidx.datastore",
            "ContentResolver",
            "getSharedPreferences",
            "apply()",
            "commit()",
        ).forEach { banned ->
            assertFalse("production read path must not contain $banned", code.contains(banned))
        }

        listOf(
            ".insertPasswordEntry(",
            ".updatePasswordEntry(",
            ".deletePasswordEntry(",
            ".insertDatabase(",
            ".updateDatabase(",
            ".deleteDatabaseById(",
            "encryptedPassword",
        ).forEach { banned ->
            assertFalse("production read path must not call $banned", code.contains(banned))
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

    private fun snapshot(directory: File): Map<String, String> =
        directory.walkTopDown()
            .filter { it.isFile }
            .associate { file ->
                file.relativeTo(directory).path to MessageDigest.getInstance("SHA-256")
                    .digest(file.readBytes())
                    .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
            }
}
