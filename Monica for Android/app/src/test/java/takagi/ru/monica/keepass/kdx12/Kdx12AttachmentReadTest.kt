package takagi.ru.monica.keepass.kdx12

import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAttachmentRevokedException
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultReadResult

class Kdx12AttachmentReadTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `entry detail exposes only non-secret attachment metadata`() {
        val harness = Kdx12Harness(temporaryFolder)
        val entry = harness.detail(harness.currentLease())

        assertEquals(2, entry.attachments.size)
        val text = entry.attachments.first { it.fileName == Kdx12Fixture.TEXT_NAME }
        assertEquals(Kdx12Fixture.TEXT_MIME, text.mimeType)
        assertEquals(Kdx12Fixture.textBytes.size.toLong(), text.sizeBytes)
        assertEquals(
            Kdx12Fixture.expectedId(Kdx12Fixture.textBytes, Kdx12Fixture.TEXT_NAME),
            text.attachmentId,
        )

        val image = entry.attachments.first { it.fileName == Kdx12Fixture.IMAGE_NAME }
        assertEquals(Kdx12Fixture.IMAGE_MIME, image.mimeType)
        assertEquals(Kdx12Fixture.imageBytes.size.toLong(), image.sizeBytes)
        assertTrue(image.protected)

        // Metadata must never carry attachment bytes or plaintext sentinels.
        assertFalse(entry.toString().contains(Kdx12Fixture.TEXT_PLAINTEXT))
        assertFalse(text.toString().contains(Kdx12Fixture.TEXT_PLAINTEXT))
    }

    @Test
    fun `attachment list and content are read from the live session under lease`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val text = entry.attachments.first { it.fileName == Kdx12Fixture.TEXT_NAME }

        val listed = harness.reader.list(lease, entry.uuid)
        assertTrue(listed is ActiveVaultReadResult.Success)
        assertEquals(entry.attachments, (listed as ActiveVaultReadResult.Success).value)

        val opened = harness.reader.open(lease, entry.uuid, text.attachmentId)
        assertTrue(opened is ActiveVaultReadResult.Success)
        val streamed = (opened as ActiveVaultReadResult.Success).value.openStream().use { input ->
            input.readBytes()
        }
        assertArrayEquals(Kdx12Fixture.textBytes, streamed)

        val output = ByteArrayOutputStream()
        val copied = harness.reader.copyTo(lease, entry.uuid, text.attachmentId, output)
        assertTrue(copied is ActiveVaultReadResult.Success)
        assertEquals(Kdx12Fixture.textBytes.size.toLong(), (copied as ActiveVaultReadResult.Success).value)
        assertArrayEquals(Kdx12Fixture.textBytes, output.toByteArray())
    }

    @Test
    fun `read-only active vault still allows metadata and content reads`() = runBlocking {
        val harness = Kdx12Harness(temporaryFolder, readOnly = true)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val text = entry.attachments.first { it.fileName == Kdx12Fixture.TEXT_NAME }
        val revisionBefore = Kdx12Fixture.sha256(harness.file)

        assertTrue(harness.reader.list(lease, entry.uuid) is ActiveVaultReadResult.Success)
        val output = ByteArrayOutputStream()
        val copied = harness.reader.copyTo(lease, entry.uuid, text.attachmentId, output)
        assertTrue(copied is ActiveVaultReadResult.Success)
        assertArrayEquals(Kdx12Fixture.textBytes, output.toByteArray())
        assertEquals(revisionBefore, Kdx12Fixture.sha256(harness.file))
    }

    @Test
    fun `lock invalidates metadata lists and open streams`() {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val text = entry.attachments.first { it.fileName == Kdx12Fixture.TEXT_NAME }
        val opened = harness.reader.open(lease, entry.uuid, text.attachmentId)
        val stream = (opened as ActiveVaultReadResult.Success).value.openStream()
        assertEquals(Kdx12Fixture.textBytes[0].toInt() and 0xff, stream.read())
        assertTrue(stream.read() >= 0)

        harness.authority.lock()

        assertFailure(
            ActiveVaultFailure.Locked,
            harness.reader.list(lease, entry.uuid),
        )
        assertFailure(
            ActiveVaultFailure.Locked,
            harness.reader.open(lease, entry.uuid, text.attachmentId),
        )
        try {
            stream.read()
            error("Expected the lease-bound stream to fail after lock")
        } catch (revoked: ActiveVaultAttachmentRevokedException) {
            assertEquals(ActiveVaultFailure.Locked, revoked.failure)
        } finally {
            stream.close()
        }
    }

    @Test
    fun `source revision change invalidates reads before content is opened`() {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val text = entry.attachments.first { it.fileName == Kdx12Fixture.TEXT_NAME }

        harness.file.appendBytes(byteArrayOf(0x00))

        assertFailure(
            ActiveVaultFailure.SourceChanged,
            harness.reader.list(lease, entry.uuid),
        )
        assertFailure(
            ActiveVaultFailure.SourceChanged,
            harness.reader.open(lease, entry.uuid, text.attachmentId),
        )
    }

    @Test
    fun `vault switch rejects the previous lease`() {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val text = entry.attachments.first { it.fileName == Kdx12Fixture.TEXT_NAME }

        val otherFile = Kdx12Fixture.writeOther(temporaryFolder)
        harness.open(
            password = takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.OTHER_PASSWORD,
            sourceFile = otherFile,
            databaseId = Kdx12Fixture.OTHER_DATABASE_ID,
        )

        assertFailure(
            ActiveVaultFailure.Locked,
            harness.reader.list(lease, entry.uuid),
        )
        assertFailure(
            ActiveVaultFailure.Locked,
            harness.reader.open(lease, entry.uuid, text.attachmentId),
        )
    }

    @Test
    fun `expired lease rejects attachment content`() {
        val harness = Kdx12Harness(temporaryFolder)
        val lease = harness.currentLease()
        val entry = harness.detail(lease)
        val text = entry.attachments.first { it.fileName == Kdx12Fixture.TEXT_NAME }

        harness.clock.advanceBy(6 * 60 * 1000L)

        assertFailure(
            ActiveVaultFailure.Expired,
            harness.reader.open(lease, entry.uuid, text.attachmentId),
        )
    }

    private fun assertFailure(
        expected: ActiveVaultFailure,
        result: ActiveVaultReadResult<*>,
    ) {
        assertTrue("Expected failure $expected, got $result", result is ActiveVaultReadResult.Failure)
        assertEquals(expected, (result as ActiveVaultReadResult.Failure).failure)
    }
}
