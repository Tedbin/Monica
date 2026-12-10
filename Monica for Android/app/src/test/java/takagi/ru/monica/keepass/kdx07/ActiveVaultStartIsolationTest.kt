package takagi.ru.monica.keepass.kdx07

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultStartCoordinator
import takagi.ru.monica.keepass.ActiveVaultStartState

/**
 * KDX-07 isolation probes.
 *
 * The start surface must not write credentials, entries or projections to
 * disk, and it must not depend on Room content, a stored database password or
 * the app master password.
 */
class ActiveVaultStartIsolationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `opening and failing never changes unrelated on-disk state`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val legacyRoom = File(temporaryFolder.root, "legacy-room/monica.db").apply {
            parentFile?.mkdirs()
            writeText("KDX07_LEGACY_ROOM_SENTINEL")
        }
        val legacyPrefs = File(temporaryFolder.root, "shared_prefs/monica_preferences.xml").apply {
            parentFile?.mkdirs()
            writeText("<map><string name=\"encryptedPassword\">KDX07_LEGACY_PREF_SENTINEL</string></map>")
        }
        val before = listOf(legacyRoom, legacyPrefs).associateWith { sha256(it) }
        val start = ActiveVaultStartCoordinator(runtime)
        start.refresh()

        start.open(ActiveVaultCredential.Password(Kdx07Runtime.PASSWORD))
        start.open(ActiveVaultCredential.Password("kdx07-wrong-password"))

        assertEquals(before, listOf(legacyRoom, legacyPrefs).associateWith { sha256(it) })
        assertFalse(legacyRoom.readText().contains(Kdx07Runtime.PASSWORD))
        assertFalse(legacyPrefs.readText().contains(Kdx07Runtime.PASSWORD))
        // No credential or entry file was created next to the KDBX files.
        val names = temporaryFolder.root.walkTopDown().filter { it.isFile }.map { it.name }.toSet()
        assertFalse(names.any { it.contains("credential") || it.endsWith(".tmp") })
    }

    @Test
    fun `start module has no room dao preferences or app master password dependency`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStart.kt"
        ).readText()
        val code = source
            .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            .replace(Regex("//[^\n]*"), "")

        listOf(
            "import androidx.room",
            "import android.",
            "PasswordEntry",
            "SecureItem",
            "PasswordDatabase",
            "LocalKeePassDatabase",
            "SharedPreferences",
            "DataStore",
            "ContentResolver",
            "encryptedPassword",
            "Dao",
            "Repository",
            "SessionManager",
            "SecurityManager",
            "DeveloperVerification",
        ).forEach { forbidden ->
            assertFalse(
                "ActiveVaultStart.kt must not depend on $forbidden",
                code.contains(forbidden),
            )
        }
        assertTrue(code.contains("ActiveVaultStartEnvironment"))
        assertTrue(code.contains("ActiveVaultCredential"))
    }

    @Test
    fun `bridge reuses the single explicit credential open entry`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartBridge.kt"
        ).readText()

        assertTrue(source.contains("ActiveVaultRuntime.openRegisteredDatabase"))
        assertTrue(source.contains("ActiveVaultRegisteredCredentials.forPassword"))
        assertTrue(source.contains("VaultContentReads.active.lock"))
        // A stored database password must never be read by the start surface.
        assertFalse(source.contains("forStoredSecret"))
        assertFalse(source.contains("unlockVaultWithBiometric"))
        assertFalse(source.contains("encryptedPassword"))
        assertFalse(source.contains("unlockVaultForDeveloperBypass"))
        assertFalse(source.contains("setMasterPassword"))
    }

    @Test
    fun `start screen exposes no stored credential path`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartScreen.kt"
        ).readText()

        assertTrue(source.contains("ActivityResultContracts.OpenDocument"))
        assertTrue(source.contains("importExternalDatabase"))
        assertTrue(source.contains("createDatabase"))
        assertTrue(source.contains("reauthorizeExternalSource"))
        assertTrue(source.contains("persistCredential = false"))
        assertTrue(source.contains("requireWritePermission = false"))
        assertFalse(source.contains("forStoredSecret"))
        assertFalse(source.contains("encryptedPassword"))
        assertFalse(source.contains("pm clear"))
        assertFalse(source.contains("rememberSaveable"))
    }

    @Test
    fun `read only active pane hides every write entry point`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordPane.kt"
        ).readText()

        assertTrue(source.contains("onAdd = if (readOnly) null else onAdd"))
        assertTrue(source.contains("if (!readOnly) {"))
        assertTrue(source.contains("kdx06a_read_only"))
    }

    @Test
    fun `single vault start hides multi target entries`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartScreen.kt"
        ).readText()

        listOf(
            "Bitwarden",
            "Mdbx",
            "MDBX",
            "NearbySync",
            "WebDav",
            "OneDrive",
            "GoogleDrive",
            "StorageTarget",
            "vaultOverview",
        ).forEach { forbidden ->
            assertFalse(
                "KDX-07 start surface must not offer $forbidden",
                source.contains(forbidden),
            )
        }
    }

    @Test
    fun `state carries registration metadata only`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = ActiveVaultStartCoordinator(runtime)
        val state = start.refresh() as ActiveVaultStartState.Ready

        state.databases.forEach { database ->
            assertTrue(database.databaseId > 0L)
            assertFalse(database.name.contains(Kdx07Runtime.PASSWORD))
            assertFalse(database.toString().contains("kdx07-entry-secret"))
        }
        assertFalse(state.toString().contains(Kdx07Runtime.PASSWORD))
    }

    @Test
    fun `app gate admits main only for a live kdx session`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/security/lock/MainAppLockPolicy.kt"
        ).readText()
        val sessionCheck = source.indexOf("ActiveVaultRuntime.hasActiveSession()")
        val firstTimeBranch = source.indexOf("if (firstTime) {")
        val bypassBranch = source.indexOf("if (disablePasswordVerification)")

        assertTrue("the KDX session check must exist", sessionCheck >= 0)
        assertTrue(
            "the session check must run before the first-time branch",
            sessionCheck < firstTimeBranch,
        )
        assertTrue(
            "the session check must run before the developer bypass branch",
            sessionCheck < bypassBranch,
        )
        assertTrue(source.contains("active_vault_session"))
        assertTrue(source.contains("first_time_setup_required"))
        // Exactly one session check: no second, broader bypass path.
        assertEquals(1, Regex("ActiveVaultRuntime\\.hasActiveSession\\(\\)").findAll(source).count())
        assertFalse(source.contains("unlockVaultForDeveloperBypass"))
        assertFalse(source.contains("setMasterPassword"))
    }

    private fun sha256(file: File): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes())
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun projectFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Unable to locate $relativePath from ${System.getProperty("user.dir")}")
    }
}
