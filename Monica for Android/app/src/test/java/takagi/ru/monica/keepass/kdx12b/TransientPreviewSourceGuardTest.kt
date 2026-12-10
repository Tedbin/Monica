package takagi.ru.monica.keepass.kdx12b

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.testing.readSourceText

class TransientPreviewSourceGuardTest {
    @Test
    fun `file provider exposes only the vault transient preview directory`() {
        val paths = projectFile("app/src/main/res/xml/file_paths.xml").readSourceText()

        assertTrue(paths.contains("name=\"vault_transient_previews\""))
        assertTrue(paths.contains("path=\"vault_transient_previews/\""))
        assertFalse(paths.contains("name=\"attachment_preview\""))
        assertFalse(paths.contains("path=\"attachment_preview/\""))
    }

    @Test
    fun `preview code never grants write access or falls back to file uris`() {
        val preview = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachmentPreview.kt"
        ).readSourceText()
        val gateway = projectFile(
            "app/src/main/java/takagi/ru/monica/attachments/util/TransientPreviewUriGateway.kt"
        ).readSourceText()
        val cache = projectFile(
            "app/src/main/java/takagi/ru/monica/attachments/storage/AttachmentPreviewCache.kt"
        ).readSourceText()

        listOf(preview, gateway, cache).forEach { source ->
            assertFalse(source.contains("FLAG_GRANT_WRITE_URI_PERMISSION"))
            assertFalse(source.contains("Uri.fromFile"))
            assertFalse(source.contains("file://"))
        }
        assertTrue(gateway.contains("TRANSIENT_PREVIEW_GRANT_FLAGS"))
        assertTrue(gateway.contains("revokeUriPermission"))
        assertTrue(preview.contains("EXTERNAL_PREVIEW_BOUNDARY_NOTICE"))
    }

    @Test
    fun `preview lifecycle has no legacy cek room or direct file writer dependency`() {
        val preview = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachmentPreview.kt"
        ).readSourceText()
        val cache = projectFile(
            "app/src/main/java/takagi/ru/monica/attachments/storage/AttachmentPreviewCache.kt"
        ).readSourceText()

        listOf(preview, cache).forEach { source ->
            listOf(
                "AttachmentKeyVault",
                "AttachmentStorage(",
                "AttachmentKeyAccess",
                "AttachmentRepository",
                "AttachmentDao",
                "PasswordDatabase",
                "FileOutputStream",
                "SharedPreferences",
                "DataStore",
            ).forEach { forbidden ->
                assertFalse("Forbidden preview dependency: $forbidden", source.contains(forbidden))
            }
        }
        assertTrue(preview.contains("TransientPreviewStore"))
        assertTrue(cache.contains("TransientPreviewAuthorizationGate"))
    }

    @Test
    fun `authority notifies listeners on lock expiry and source rebase`() {
        val authority = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt"
        ).readSourceText()

        assertTrue(authority.contains("notifyAuthorizationListenersLocked(ActiveVaultFailure.Locked)"))
        assertTrue(authority.contains("notifyAuthorizationListenersLocked(ActiveVaultFailure.Expired)"))
        assertTrue(authority.contains("notifyAuthorizationListenersLocked(ActiveVaultFailure.SourceChanged)"))
        assertTrue(authority.contains("isLeaseLiveWithoutSourceProbe"))
    }

    @Test
    fun `runtime wires startup purge revocation and background deadline cleanup`() {
        val runtime = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt"
        ).readSourceText()

        assertTrue(runtime.contains("purgeTransientPreviewArtifacts"))
        assertTrue(runtime.contains("purgeStaleOnStartup"))
        assertTrue(runtime.contains("previews.revokeAll()"))
        assertTrue(runtime.contains("scheduleSessionRevokeAt"))
        assertTrue(runtime.contains("TransientPreviewAuthorizationGate.install"))
        assertTrue(runtime.contains("legacy"))
    }

    private fun projectFile(relativePath: String): File {
        val candidates = mutableListOf<File>()
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            candidates += File(dir, relativePath)
            dir = dir.parentFile
        }
        return candidates.firstOrNull { it.isFile }
            ?: error("Unable to find project file: $relativePath")
    }
}
