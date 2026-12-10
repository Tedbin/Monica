package takagi.ru.monica.keepass.kdx12b

import app.keemobile.kotpass.database.modifiers.binaries
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import takagi.ru.monica.keepass.ActiveVaultAttachmentSnapshot
import takagi.ru.monica.keepass.ActiveVaultEntryMapper
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLifecycleCoordinator
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPreviewResult
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx12.Kdx12Fixture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TransientPreviewLifecycleTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `explicit lock shreds the file and revokes the distributed uri`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        val preview = harness.prepareText()

        assertEquals(1, harness.transientFiles().size)
        assertTrue(harness.gateway.issued.isNotEmpty())

        harness.kdx12.authority.lock()

        assertTrue(harness.transientFiles().isEmpty())
        assertTrue(harness.gateway.revoked.contains(preview.uri))
        assertEquals(0, harness.service.activePreviewCount())
    }

    @Test
    fun `screen lock coordinator revokes the preview`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        harness.prepareText()
        val coordinator = ActiveVaultLifecycleCoordinator(
            harness.kdx12.authority,
            harness.kdx12.clock,
        )

        coordinator.onScreenLocked()

        assertTrue(harness.transientFiles().isEmpty())
        assertTrue(harness.gateway.revoked.isNotEmpty())
        assertEquals(0, harness.service.activePreviewCount())
    }

    @Test
    fun `background timeout expiry shreds the preview`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        harness.prepareText()

        harness.kdx12.authority.onApplicationBackgrounded(atMillis = harness.kdx12.clock())
        harness.kdx12.clock.advanceBy(10 * 60 * 1000L + 1L)
        harness.kdx12.authority.onApplicationForegrounded(atMillis = harness.kdx12.clock())

        assertTrue(harness.transientFiles().isEmpty())
        assertTrue(harness.gateway.revoked.isNotEmpty())
    }

    @Test
    fun `vault switch shreds previews from the previous vault`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        harness.prepareText()

        harness.kdx12.open(
            password = Kdx05aFixture.OTHER_PASSWORD,
            sourceFile = Kdx12Fixture.writeOther(temporaryFolder),
            databaseId = Kdx12Fixture.OTHER_DATABASE_ID,
        )

        assertTrue(harness.transientFiles().isEmpty())
        assertTrue(harness.gateway.revoked.isNotEmpty())
    }

    @Test
    fun `committed source rebase shreds stale previews`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        harness.prepareText()
        val lease = harness.kdx12.currentLease()

        val original = Kdx12Fixture.decode(Kdx12Fixture.activeBytes())
        val entries = ActiveVaultEntryMapper.flatten(original, Kdx12Fixture.DATABASE_ID)
        harness.kdx12.file.appendBytes(byteArrayOf(0x00))
        val newRevision = Kdx12Fixture.sha256(harness.kdx12.file)
        val snapshot = ActiveVaultAttachmentSnapshot(
            databaseId = Kdx12Fixture.DATABASE_ID,
            sourceRevision = newRevision,
            entries = entries,
            binaryPool = original.binaries,
        )

        val rebased = harness.kdx12.authority.rebaseAfterCommittedWrite(
            lease = lease,
            committedRevision = newRevision,
            entries = entries,
            attachments = snapshot,
        )

        assertTrue(rebased is ActiveVaultOpenResult.Opened)
        assertTrue(harness.transientFiles().isEmpty())
        assertTrue(harness.gateway.revoked.isNotEmpty())
    }

    @Test
    fun `discard removes only that preview and completes its request`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        val preview = harness.prepareText()

        assertTrue(harness.service.discard(preview.previewId))

        assertTrue(harness.transientFiles().isEmpty())
        assertTrue(harness.gateway.revoked.contains(preview.uri))
        assertEquals(0, harness.service.activePreviewCount())
        assertFalse(harness.service.discard(preview.previewId))
    }

    @Test
    fun `expired lease preview is refused and removed`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        val preview = harness.prepareText()

        harness.kdx12.clock.advanceBy(6 * 60 * 1000L)

        assertNull(harness.service.uriFor(preview.previewId))
        assertNull(harness.service.createViewIntent(preview.previewId))
        assertFalse(harness.service.grantReadOnly(preview.previewId, "com.example.viewer"))
        assertTrue(harness.transientFiles().isEmpty())
    }

    @Test
    fun `grant after lock is rejected without creating a new grant`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        val preview = harness.prepareText()
        harness.kdx12.authority.lock()

        assertFalse(harness.service.grantReadOnly(preview.previewId, "com.example.viewer"))
        assertTrue(harness.gateway.grants.isEmpty())
    }

    @Test
    fun `prepare after lock fails closed without writing a file`() {
        val harness = Kdx12bHarness(temporaryFolder)
        val lease = harness.kdx12.currentLease()
        val entry = harness.entry()
        val attachment = harness.textAttachment(entry)
        harness.kdx12.authority.lock()

        val result = runBlocking {
            harness.service.prepare(lease, entry.uuid, attachment.attachmentId)
        }

        assertTrue(result is ActiveVaultPreviewResult.Failure)
        assertEquals(ActiveVaultFailure.Locked, (result as ActiveVaultPreviewResult.Failure).failure)
        assertTrue(harness.transientFiles().isEmpty())
    }

    @Test
    fun `view intent carries read-only permission only`() = runBlocking {
        val harness = Kdx12bHarness(temporaryFolder)
        val preview = harness.prepareText()

        val intent = harness.service.createViewIntent(preview.previewId)

        assertNotNull(intent)
        assertTrue(intent!!.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, intent.flags and android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals(1, harness.gateway.grants.size)
    }

    private suspend fun Kdx12bHarness.prepareText(): takagi.ru.monica.keepass.ActiveVaultPreview {
        val lease = kdx12.currentLease()
        val entry = entry()
        val attachment = textAttachment(entry)
        val result = service.prepare(lease, entry.uuid, attachment.attachmentId)
        assertTrue("Expected preview success, got $result", result is ActiveVaultPreviewResult.Success)
        return (result as ActiveVaultPreviewResult.Success).preview
    }
}
