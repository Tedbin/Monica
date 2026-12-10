package takagi.ru.monica.backup

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCoreIsolationGuardTest {
    @Test
    fun `backup core has no credential session room or logging dependency`() {
        val forbidden = listOf(
            "ActiveVaultRuntime",
            "SecurityManager",
            "PasswordDatabase",
            "LocalKeePassDatabaseDao",
            "PasswordEntryDao",
            "android.util.Log",
            "println(",
            "printStackTrace",
        )
        backupSourceFiles().forEach { file ->
            val source = file.readText()
            forbidden.forEach { marker ->
                assertFalse("${file.name} must not reference $marker", source.contains(marker))
            }
        }
    }

    @Test
    fun `backup service never receives credential material`() {
        val source = backupSourceFile("ManualBackupService.kt").readText()

        assertFalse(source.contains("RestoreCredentialMaterial"))
        assertFalse(source.contains("password", ignoreCase = true))
        assertTrue(source.contains("ManualBackupSnapshotSource"))
    }

    @Test
    fun `backup and restore cores create no local plaintext files`() {
        listOf(
            "ManualBackupArchive.kt",
            "ManualRestoreService.kt",
            "LegacyArchiveDecryptor.kt",
        ).forEach { name ->
            val source = backupSourceFile(name).readText()
            assertFalse("$name must not create temp files", source.contains("createTempFile"))
            assertFalse("$name must not open file outputs", source.contains("FileOutputStream"))
            assertFalse("$name must not use java.io.File", source.contains("java.io.File"))
        }
    }

    @Test
    fun `legacy isolation exposes no apply path`() {
        val source = backupSourceFile("LegacyMigrationIsolation.kt").readText()

        assertFalse(source.contains("PasswordDatabase"))
        assertFalse(source.contains("Dao"))
        assertFalse(source.contains("fun apply"))
        assertTrue(source.contains("transientOnly"))
    }

    @Test
    fun `disabled backends remain disabled`() {
        val flags = projectFile("app/src/main/java/takagi/ru/monica/data/FeatureFlags.kt").readText()

        assertTrue(flags.contains("const val ENABLE_BITWARDEN: Boolean = false"))
        assertTrue(flags.contains("const val ENABLE_MDBX: Boolean = false"))
        assertTrue(flags.contains("const val ENABLE_PASSWORD_BOUND_NOTES: Boolean = false"))
        assertTrue(flags.contains("const val ENABLE_KEEPASS_REMOTE_SYNC: Boolean = false"))
        assertTrue(flags.contains("const val ENABLE_NEARBY_SYNC: Boolean = false"))
    }

    private fun backupSourceFiles(): List<File> =
        backupSourceDirectory().listFiles()
            ?.filter { it.isFile && it.extension == "kt" }
            ?.sortedBy { it.name }
            ?: error("Backup source directory is missing")

    private fun backupSourceFile(name: String): File =
        backupSourceDirectory().resolve(name).also {
            check(it.isFile) { "Missing backup source file: $name" }
        }

    private fun backupSourceDirectory(): File =
        projectFile("app/src/main/java/takagi/ru/monica/backup")

    private fun projectFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("Unable to find project file: $relativePath")
    }
}
