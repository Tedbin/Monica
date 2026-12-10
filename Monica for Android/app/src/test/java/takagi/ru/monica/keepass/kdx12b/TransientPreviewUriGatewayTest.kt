package takagi.ru.monica.keepass.kdx12b

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import takagi.ru.monica.attachments.util.FileProviderTransientPreviewUriGateway
import takagi.ru.monica.attachments.util.TRANSIENT_PREVIEW_GRANT_FLAGS

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TransientPreviewUriGatewayTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val application: Context = ApplicationProvider.getApplicationContext()

    private fun gateway(context: Context): FileProviderTransientPreviewUriGateway =
        FileProviderTransientPreviewUriGateway(
            context = context,
            authority = "kdx12b.test.fileprovider",
            uriFactory = { file ->
                Uri.Builder()
                    .scheme("content")
                    .authority("kdx12b.test.fileprovider")
                    .appendPath("vault_transient_previews")
                    .appendPath(file.name)
                    .build()
            },
            targetPackageResolver = { "com.example.viewer" },
        )

    @Test
    fun `external view intent grants read-only and never write`() {
        val recording = RecordingContext(application)
        val preview = gateway(recording)
        val file = File(temporaryFolder.root, "preview.txt").apply { writeText("probe") }
        val uri = preview.uriFor(file)

        val intent = preview.createReadOnlyViewIntent(uri, "text/plain", "preview.txt")

        assertNotNull(intent)
        assertTrue(intent!!.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals(1, recording.granted.size)
        assertEquals("com.example.viewer", recording.granted.single().first)
        assertEquals(TRANSIENT_PREVIEW_GRANT_FLAGS, recording.granted.single().third)
        assertEquals(0, recording.granted.single().third and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    @Test
    fun `revokeAll calls Context revokeUriPermission for registered and file uris`() {
        val recording = RecordingContext(application)
        val preview = gateway(recording)
        val file = File(temporaryFolder.root, "preview.txt").apply { writeText("probe") }
        val uri = preview.uriFor(file)
        preview.grantReadOnly(uri, "com.example.viewer")

        preview.revokeAll(listOf(file))

        assertTrue(recording.revoked.isNotEmpty())
        assertTrue(recording.revoked.all { it.second == TRANSIENT_PREVIEW_GRANT_FLAGS })
        assertTrue(recording.revoked.any { it.first == uri })
        assertEquals(0, preview.distributedUriCount())
    }

    @Test
    fun `legacy preview directory grants are revoked with the historical uri shape`() {
        val recording = RecordingContext(application)
        val preview = gateway(recording)
        val legacyFile = File(temporaryFolder.root, "old-preview.png").apply { writeText("probe") }

        preview.revokeLegacyDirectory("attachment_preview", listOf(legacyFile))

        assertEquals(1, recording.revoked.size)
        val uri = recording.revoked.single().first
        assertEquals("content", uri.scheme)
        assertEquals("kdx12b.test.fileprovider", uri.authority)
        assertEquals(listOf("attachment_preview", "old-preview.png"), uri.pathSegments)
    }

    @Test
    fun `unresolved viewer returns null without a write grant or file uri fallback`() {
        val recording = RecordingContext(application)
        val preview = FileProviderTransientPreviewUriGateway(
            context = recording,
            authority = "kdx12b.test.fileprovider",
            uriFactory = { file -> Uri.parse("content://kdx12b.test.fileprovider/vault_transient_previews/${file.name}") },
            targetPackageResolver = { null },
        )
        val file = File(temporaryFolder.root, "preview.txt").apply { writeText("probe") }
        val uri = preview.uriFor(file)

        val intent = preview.createReadOnlyViewIntent(uri, "text/plain", "preview.txt")

        assertEquals(null, intent)
        assertTrue(recording.granted.isEmpty())
        assertFalse(recording.revoked.isNotEmpty())
    }

    @Test
    fun `real FileProvider resolves only the dedicated transient directory`() {
        val authority = "${application.packageName}.fileprovider"
        val previewDir = File(application.cacheDir, "vault_transient_previews").apply { mkdirs() }
        val previewFile = File(previewDir, "kdx12b-path-check.txt").apply { writeText("probe") }
        val gateway = FileProviderTransientPreviewUriGateway(application, authority)

        val uri = gateway.uriFor(previewFile)

        assertEquals("content", uri.scheme)
        assertEquals(authority, uri.authority)
        assertEquals(
            listOf("vault_transient_previews", "kdx12b-path-check.txt"),
            uri.pathSegments,
        )

        val outside = File(application.filesDir, "outside-whitelist.txt").apply { writeText("probe") }
        val rejected = runCatching { gateway.uriFor(outside) }.exceptionOrNull()
        assertTrue(rejected is IllegalArgumentException)
        assertTrue(previewFile.delete())
        assertTrue(outside.delete())
    }
}
