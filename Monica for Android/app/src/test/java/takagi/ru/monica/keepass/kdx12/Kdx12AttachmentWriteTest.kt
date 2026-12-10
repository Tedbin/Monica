package takagi.ru.monica.keepass.kdx12

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAttachmentWriteFailure
import takagi.ru.monica.keepass.ActiveVaultAttachmentWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultAttachmentWriteResult
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultReadResult

class Kdx12AttachmentWriteTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `upload commits to KDBX and reads back under a fresh lease`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val bytes = "KDX12_UPLOADED_PAYLOAD_MARKER_ABC123".toByteArray(Charsets.UTF_8)

        val result = harness.service.upload(
            lease = lease,
            entryUuid = entry.uuid,
            fileName = "uploaded.txt",
            bytes = bytes,
        ) { snapshot -> harness.rebase(lease, snapshot) }

        assertTrue("Expected saved, got $result", result is ActiveVaultAttachmentWriteResult.Saved)
        result as ActiveVaultAttachmentWriteResult.Saved
        assertEquals(ActiveVaultAttachmentWriteOutcome.UPLOADED, result.outcome)
        assertEquals(1, harness.port.addCalls)
        assertEquals(1, harness.port.commits)
        assertNotNull(result.attachment)
        assertEquals(
            Kdx12Fixture.expectedId(bytes, "uploaded.txt"),
            result.attachment!!.attachmentId,
        )
        assertEquals(bytes.size.toLong(), result.attachment!!.sizeBytes)

        val newLease = harness.newLease()
        val after = harness.detail(newLease)
        val metadata = after.attachments.first { it.fileName == "uploaded.txt" }
        assertEquals(result.attachment!!.attachmentId, metadata.attachmentId)

        val output = ByteArrayOutputStream()
        val copied = harness.reader.copyTo(newLease, entry.uuid, metadata.attachmentId, output)
        assertTrue(copied is ActiveVaultReadResult.Success)
        assertArrayEquals(bytes, output.toByteArray())
    }

    @Test
    fun `replace removes the previous binary and commits the new content`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val old = entry.attachments.first { it.fileName == Kdx12Fixture.TEXT_NAME }
        val newBytes = "KDX12_REPLACED_PAYLOAD_MARKER_XYZ".toByteArray(Charsets.UTF_8)

        val result = harness.service.replace(
            lease = lease,
            entryUuid = entry.uuid,
            attachmentId = old.attachmentId,
            fileName = "replaced.txt",
            bytes = newBytes,
        ) { snapshot -> harness.rebase(lease, snapshot) }

        assertTrue("Expected saved, got $result", result is ActiveVaultAttachmentWriteResult.Saved)
        result as ActiveVaultAttachmentWriteResult.Saved
        assertEquals(ActiveVaultAttachmentWriteOutcome.REPLACED, result.outcome)
        assertEquals(1, harness.port.replaceCalls)

        val newLease = harness.newLease()
        val after = harness.detail(newLease)
        assertFalse(after.attachments.any { it.attachmentId == old.attachmentId })
        assertTrue(after.attachments.any { it.fileName == "replaced.txt" })
        assertEquals(
            Kdx12Fixture.expectedId(newBytes, "replaced.txt"),
            result.attachment!!.attachmentId,
        )

        val output = ByteArrayOutputStream()
        harness.reader.copyTo(newLease, entry.uuid, result.attachment!!.attachmentId, output)
        assertArrayEquals(newBytes, output.toByteArray())
    }

    @Test
    fun `delete removes the attachment from the committed KDBX`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val image = entry.attachments.first { it.fileName == Kdx12Fixture.IMAGE_NAME }

        val result = harness.service.delete(
            lease = lease,
            entryUuid = entry.uuid,
            attachmentId = image.attachmentId,
        ) { snapshot -> harness.rebase(lease, snapshot) }

        assertTrue("Expected saved, got $result", result is ActiveVaultAttachmentWriteResult.Saved)
        result as ActiveVaultAttachmentWriteResult.Saved
        assertEquals(ActiveVaultAttachmentWriteOutcome.DELETED, result.outcome)
        assertNull(result.attachment)
        assertEquals(1, harness.port.removeCalls)

        val newLease = harness.newLease()
        val after = harness.detail(newLease)
        assertFalse(after.attachments.any { it.attachmentId == image.attachmentId })
        assertTrue(after.attachments.any { it.fileName == Kdx12Fixture.TEXT_NAME })
    }

    @Test
    fun `read-only source rejects every attachment mutation before the port`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder, readOnly = true)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val text = entry.attachments.first { it.fileName == Kdx12Fixture.TEXT_NAME }
        val revisionBefore = Kdx12Fixture.sha256(harness.file)

        val upload = harness.service.upload(
            lease, entry.uuid, "blocked.txt", "blocked".toByteArray(),
        ) { snapshot -> harness.rebase(lease, snapshot) }
        val replace = harness.service.replace(
            lease, entry.uuid, text.attachmentId, "blocked.txt", "blocked".toByteArray(),
        ) { snapshot -> harness.rebase(lease, snapshot) }
        val delete = harness.service.delete(lease, entry.uuid, text.attachmentId) { snapshot ->
            harness.rebase(lease, snapshot)
        }

        assertRejected(ActiveVaultAttachmentWriteFailure.ReadOnly, upload)
        assertRejected(ActiveVaultAttachmentWriteFailure.ReadOnly, replace)
        assertRejected(ActiveVaultAttachmentWriteFailure.ReadOnly, delete)
        assertEquals(0, harness.port.addCalls)
        assertEquals(0, harness.port.replaceCalls)
        assertEquals(0, harness.port.removeCalls)
        assertEquals(revisionBefore, Kdx12Fixture.sha256(harness.file))
    }

    @Test
    fun `lock rejects attachment mutation before the port`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        harness.authority.lock()

        val result = harness.service.upload(
            lease, entry.uuid, "locked.txt", "locked".toByteArray(),
        ) { snapshot -> harness.rebase(lease, snapshot) }

        assertRejected(ActiveVaultAttachmentWriteFailure.Locked, result)
        assertEquals(0, harness.port.addCalls)
    }

    @Test
    fun `source revision change rejects attachment mutation before the port`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        harness.file.appendBytes(byteArrayOf(0x00))

        val result = harness.service.upload(
            lease, entry.uuid, "stale.txt", "stale".toByteArray(),
        ) { snapshot -> harness.rebase(lease, snapshot) }

        assertRejected(ActiveVaultAttachmentWriteFailure.SourceChanged, result)
        assertEquals(0, harness.port.addCalls)
    }

    @Test
    fun `vault switch rejects the previous lease before the port`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)

        val otherFile = Kdx12Fixture.writeOther(temporaryFolder)
        harness.open(
            password = takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.OTHER_PASSWORD,
            sourceFile = otherFile,
            databaseId = Kdx12Fixture.OTHER_DATABASE_ID,
        )

        val result = harness.service.upload(
            lease, entry.uuid, "cross-vault.txt", "cross".toByteArray(),
        ) { snapshot -> harness.rebase(lease, snapshot) }

        assertRejected(ActiveVaultAttachmentWriteFailure.Locked, result)
        assertEquals(0, harness.port.addCalls)
    }

    @Test
    fun `a port that reports a commit without writing is not reported as success`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        harness.port.behavior = Kdx12PortBehavior.CommitWithoutWriting
        val revisionBefore = Kdx12Fixture.sha256(harness.file)

        val result = harness.service.upload(
            lease, entry.uuid, "phantom.txt", "phantom".toByteArray(),
        ) { snapshot -> harness.rebase(lease, snapshot) }

        assertRejected(ActiveVaultAttachmentWriteFailure.VerificationFailed, result)
        assertEquals(revisionBefore, Kdx12Fixture.sha256(harness.file))
    }

    @Test
    fun `a stale committed revision is not reported as success`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        harness.port.behavior = Kdx12PortBehavior.StaleRevision
        val revisionBefore = Kdx12Fixture.sha256(harness.file)

        val result = harness.service.upload(
            lease, entry.uuid, "stale-revision.txt", "stale".toByteArray(),
        ) { snapshot -> harness.rebase(lease, snapshot) }

        assertRejected(ActiveVaultAttachmentWriteFailure.VerificationFailed, result)
        // The test port did write; no success may be published for it.
        assertFalse(revisionBefore == Kdx12Fixture.sha256(harness.file))
    }

    @Test
    fun `port refusal keeps the source unchanged and is classified`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        harness.port.behavior = Kdx12PortBehavior.Refuse(ActiveVaultFailure.SourceChanged)
        val revisionBefore = Kdx12Fixture.sha256(harness.file)

        val result = harness.service.upload(
            lease, entry.uuid, "refused.txt", "refused".toByteArray(),
        ) { snapshot -> harness.rebase(lease, snapshot) }

        assertRejected(ActiveVaultAttachmentWriteFailure.SourceChanged, result)
        assertEquals(revisionBefore, Kdx12Fixture.sha256(harness.file))
    }

    private fun assertRejected(
        expected: ActiveVaultAttachmentWriteFailure,
        result: ActiveVaultAttachmentWriteResult,
    ) {
        assertTrue("Expected rejection, got $result", result is ActiveVaultAttachmentWriteResult.Rejected)
        assertEquals(expected, (result as ActiveVaultAttachmentWriteResult.Rejected).failure)
    }
}
