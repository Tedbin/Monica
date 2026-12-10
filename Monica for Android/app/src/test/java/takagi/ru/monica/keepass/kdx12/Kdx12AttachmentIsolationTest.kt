package takagi.ru.monica.keepass.kdx12

import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAttachmentMetadata
import takagi.ru.monica.keepass.ActiveVaultAttachmentWriteResult
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.testing.readSourceText

class Kdx12AttachmentIsolationTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `upload and read leave no new file or plaintext copy`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val cacheDir = File(temporaryFolder.root, "cache").also { it.mkdirs() }
        val marker = "KDX12_PERSISTENT_PROBE_MARKER_778899"
        val bytes = marker.toByteArray(Charsets.UTF_8)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val filesBefore = snapshotFiles(temporaryFolder.root)

        val uploaded = harness.service.upload(
            lease = lease,
            entryUuid = entry.uuid,
            fileName = "probe.txt",
            bytes = bytes,
        ) { snapshot -> harness.rebase(lease, snapshot) }
        assertTrue(uploaded is ActiveVaultAttachmentWriteResult.Saved)

        val newLease = harness.newLease()
        val attachment = (uploaded as ActiveVaultAttachmentWriteResult.Saved).attachment!!
        val output = ByteArrayOutputStream()
        val copied = harness.reader.copyTo(newLease, entry.uuid, attachment.attachmentId, output)
        assertTrue(copied is ActiveVaultReadResult.Success)

        val filesAfter = snapshotFiles(temporaryFolder.root)
        assertEquals(
            "Attachment upload/read must not create a persistent app-side file",
            filesBefore,
            filesAfter,
        )
        assertEquals(0, cacheDir.listFiles()?.size ?: 0)

        // The only writable artifact is the encrypted KDBX. No file may contain
        // the plaintext marker, and the marker must not appear in metadata.
        filesAfter.forEach { relative ->
            val content = File(temporaryFolder.root, relative).readBytes()
                .toString(Charsets.ISO_8859_1)
            assertFalse(
                "Plaintext marker leaked into $relative",
                content.contains(marker),
            )
        }
        assertFalse(attachment.toString().contains(marker))
    }

    @Test
    fun `metadata carries no byte or content field`() {
        val fieldNames = ActiveVaultAttachmentMetadata::class.java.declaredFields
            .filterNot { it.isSynthetic }
            .map { it.name.lowercase() }
        assertFalse(fieldNames.contains("content"))
        assertFalse(fieldNames.contains("bytes"))
        assertFalse(fieldNames.contains("data"))
        assertFalse(fieldNames.contains("payload"))
        assertFalse(fieldNames.any { it.contains("binary") })
        assertTrue(fieldNames.contains("attachmentid"))
        assertTrue(fieldNames.contains("filename"))
        assertTrue(fieldNames.contains("mimetype"))
        assertTrue(fieldNames.contains("sizebytes"))
    }

    @Test
    fun `core attachment contract has no Room cache or plaintext file writer`() {
        val core = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachments.kt"
        ).readSourceText()
        val bridge = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachmentBridge.kt"
        ).readSourceText()

        listOf(core, bridge).forEach { source ->
            listOf(
                "import android.",
                "android.content.Context",
                "AttachmentStorage",
                "AttachmentKeyVault",
                "AttachmentPreviewCache",
                "AttachmentRepository",
                "AttachmentDao",
                "FileOutputStream",
                "Files.write",
                "writeBytes(",
                "cacheDir",
                "filesDir",
                "SharedPreferences",
                "DataStore",
            ).forEach { forbidden ->
                assertFalse(
                    "Forbidden attachment storage dependency: $forbidden",
                    source.contains(forbidden),
                )
            }
        }
    }

    private fun snapshotFiles(root: File): Set<String> =
        root.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .toSet()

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
