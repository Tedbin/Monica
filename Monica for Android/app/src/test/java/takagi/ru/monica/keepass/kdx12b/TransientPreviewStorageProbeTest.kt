package takagi.ru.monica.keepass.kdx12b

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import takagi.ru.monica.attachments.storage.AttachmentPreviewCache
import takagi.ru.monica.attachments.storage.TransientPreviewAuthorization
import takagi.ru.monica.attachments.storage.TransientPreviewAuthorizationGate
import takagi.ru.monica.attachments.storage.TransientPreviewRevokedException
import takagi.ru.monica.keepass.ActiveVaultPreviewResult
import takagi.ru.monica.keepass.kdx12.Kdx12Fixture

/**
 * T13/T14 storage probes.
 *
 * Every artifact is scanned for the fictional KDBX attachment marker. A
 * negative search is combined with exact file-set equality so an empty result
 * cannot hide a renamed or moved plaintext copy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TransientPreviewStorageProbeTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val application: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `preview writes plaintext only to the transient cache while unlocked`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        val before = scan(harness.cacheRoot) + scan(harness.filesRoot)
        assertTrue(before.isEmpty())

        val preview = harness.prepareTextForProbe()

        val transient = scan(harness.storeRoot)
        assertEquals(1, transient.size)
        assertTrue(transient.single().readBytes().contentEquals(markerBytes()))
        assertEquals(1, scan(harness.cacheRoot).size)
        assertTrue(scan(harness.filesRoot).isEmpty())
        assertFalse(markerFiles(harness.cacheRoot).isEmpty())
        assertTrue(preview.fileName == Kdx12Fixture.TEXT_NAME)
    }

    @Test
    fun `lock leaves zero attachment plaintext in cache and files directories`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        harness.prepareTextForProbe()

        harness.kdx12.authority.lock()

        assertTrue("Transient cache must be empty after lock", scan(harness.storeRoot).isEmpty())
        assertTrue("cacheDir must contain no file after lock", scan(harness.cacheRoot).isEmpty())
        assertTrue("filesDir must contain no file after lock", scan(harness.filesRoot).isEmpty())
        assertTrue(markerFiles(harness.cacheRoot).isEmpty())
        assertTrue(markerFiles(harness.filesRoot).isEmpty())
        assertTrue(harness.gateway.revoked.isNotEmpty())
    }

    @Test
    fun `background expiry and process restart purge leave no plaintext residue`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        harness.prepareTextForProbe()

        harness.kdx12.authority.onApplicationBackgrounded(atMillis = harness.kdx12.clock())
        harness.kdx12.clock.advanceBy(10 * 60 * 1000L + 1L)
        harness.kdx12.authority.onApplicationForegrounded(atMillis = harness.kdx12.clock())

        assertTrue(scan(harness.cacheRoot).isEmpty())
        assertTrue(scan(harness.filesRoot).isEmpty())

        // Simulate a file left by a killed process, then the startup purge.
        File(harness.storeRoot, "killed-process-preview.txt").writeBytes(markerBytes())
        harness.store.purgeStaleOnStartup()

        assertTrue(scan(harness.storeRoot).isEmpty())
        assertTrue(markerFiles(harness.cacheRoot).isEmpty())
        assertTrue(markerFiles(harness.filesRoot).isEmpty())
    }

    @Test
    fun `external consumer copy is outside Monica and is not used to justify local retention`() =
        runBlocking {
            val harness = Kdx12bHarness(temporaryFolder)
            val preview = harness.prepareTextForProbe()
            val externalRoot = File(temporaryFolder.root, "external_viewer").also { it.mkdirs() }
            val externalCopy = File(externalRoot, "viewer-copy.txt")

            // Third-party app pulls the URI stream into its own process storage.
            harness.transientFiles().single().copyTo(externalCopy)

            harness.kdx12.authority.lock()

            assertTrue("External copy is outside Monica's withdrawal boundary", externalCopy.isFile)
            assertTrue(externalCopy.readBytes().contentEquals(markerBytes()))
            assertTrue(scan(harness.cacheRoot).isEmpty())
            assertTrue(scan(harness.filesRoot).isEmpty())
            assertTrue(harness.gateway.revoked.any { it == preview.uri })
        }

    @Test
    fun `legacy preview facade fails closed without a live authorization`() = runBlocking {
        TransientPreviewAuthorizationGate.resetForTesting()
        val harness = Kdx12bHarness(temporaryFolder)
        val cache = AttachmentPreviewCache(
            context = application,
            store = harness.store,
            uriGateway = harness.gateway,
        )

        val rejected = runCatching {
            cache.materialize("legacy.txt", markerBytes().inputStream())
        }.exceptionOrNull()

        assertTrue(rejected is TransientPreviewRevokedException)
        assertTrue(scan(harness.storeRoot).isEmpty())
    }

    @Test
    fun `legacy preview facade follows the live session generation and is revoked on lock`() =
        runBlocking {
            val harness = Kdx12bHarness(temporaryFolder)
            val session = harness.kdx12.currentSession()
            TransientPreviewAuthorizationGate.install {
                TransientPreviewAuthorization(
                    sessionId = session.sessionId,
                    lockGeneration = session.lockGeneration,
                    sourceRevision = session.sourceRevision,
                    expiresAtMillis = session.expiresAtMillis,
                )
            }
            try {
                val cache = AttachmentPreviewCache(
                    context = application,
                    store = harness.store,
                    uriGateway = harness.gateway,
                )
                val file = cache.materialize("legacy.txt", markerBytes().inputStream())
                assertTrue(file.isFile)

                harness.kdx12.authority.lock()
                cache.revokeAll()

                assertTrue(scan(harness.storeRoot).isEmpty())
            } finally {
                TransientPreviewAuthorizationGate.resetForTesting()
            }
        }

    private suspend fun Kdx12bHarness.prepareTextForProbe(): takagi.ru.monica.keepass.ActiveVaultPreview {
        val entry = entry()
        val attachment = textAttachment(entry)
        val result = service.prepare(kdx12.currentLease(), entry.uuid, attachment.attachmentId)
        assertTrue("Expected preview success, got $result", result is ActiveVaultPreviewResult.Success)
        return (result as ActiveVaultPreviewResult.Success).preview
    }

    private fun scan(root: File): List<File> =
        if (!root.exists()) emptyList()
        else root.walkTopDown().filter { it.isFile }.toList()

    private fun markerFiles(root: File): List<File> =
        scan(root).filter { it.readBytes().contentEquals(markerBytes()) }

    private fun markerBytes(): ByteArray = Kdx12Fixture.textBytes
}
