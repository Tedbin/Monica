package takagi.ru.monica.backup

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaintextExportIsolationGuardTest {
    @Test
    fun `plaintext export never creates an application side temp file`() {
        listOf(
            "PlaintextExportService.kt",
            "PlaintextExportContracts.kt",
            "PlaintextExportIdentityGate.kt",
        ).forEach { name ->
            val source = backupSource(name)
            assertFalse("$name must not create temp files", source.contains("createTempFile"))
            assertFalse("$name must not open local file outputs", source.contains("FileOutputStream"))
            assertFalse("$name must not touch cacheDir", source.contains("cacheDir"))
            assertFalse("$name must not touch filesDir", source.contains("filesDir"))
            assertFalse("$name must not touch Room", source.contains("PasswordDatabase"))
            assertFalse("$name must not log secrets", source.contains("android.util.Log"))
        }
    }

    @Test
    fun `production adapters read through the live session instead of Room projection`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultBackupAdapters.kt",
        ).readText()

        assertTrue(source.contains("ActiveVaultRuntime.currentSessionSnapshot"))
        assertTrue(source.contains("requestBackupExportLease"))
        assertTrue(source.contains("ActiveVaultRuntime.list"))
        assertFalse(source.contains("PasswordEntryDao"))
        assertFalse(source.contains("LocalKeePassDatabaseDao"))
        assertFalse(source.contains("PasswordDatabase"))
        assertFalse(source.contains("writeBytes("))
    }

    @Test
    fun `export service has no success path after abort or write failure`() {
        val source = backupSource("PlaintextExportService.kt")

        assertTrue(source.contains("PlaintextExportOutcome.Aborted"))
        assertTrue(source.contains("PlaintextExportFailureReason.WRITE_FAILED"))
        assertTrue(source.contains("identityGate.consume(authorization, plan)"))
        assertTrue(source.contains("PlaintextExportFailureReason.AUTHORIZATION_REJECTED"))
    }

    private fun backupSource(name: String): String =
        projectFile("app/src/main/java/takagi/ru/monica/backup/$name").readText()

    private fun projectFile(relativePath: String): File {
        var directory: File? = File(System.getProperty("user.dir") ?: ".")
        while (directory != null) {
            val candidate = File(directory, relativePath)
            if (candidate.isFile) return candidate
            directory = directory.parentFile
        }
        error("Unable to find project file: $relativePath")
    }
}
