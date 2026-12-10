package takagi.ru.monica.keepass.kdx12b

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.attachments.storage.TransientPreviewRevokedException
import takagi.ru.monica.attachments.storage.TransientPreviewStore

class TransientPreviewStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val marker = "KDX12B_STORE_PLAINTEXT_MARKER_556677"

    @Test
    fun `materialize keeps plaintext only in the transient directory with an opaque name`() {
        val root = File(temporaryFolder.root, "cache/vault_transient_previews")
        var now = 10_000L
        val store = TransientPreviewStore(root, clock = { now })

        val record = store.materialize(
            fileName = "../secret-note.txt",
            sessionId = "session-1",
            lockGeneration = 7L,
            sourceRevision = "revision-1",
            leaseExpiresAtMillis = now + 60_000L,
            source = marker.byteInputStream(),
            guard = { true },
        )

        assertTrue(record.file.isFile)
        assertEquals(marker, record.file.readText())
        assertFalse(record.file.name.contains("secret-note"))
        assertTrue(record.file.name.endsWith(".txt"))
        assertEquals(1, store.listFiles().size)
        assertEquals(setOf(record.file), store.listFiles().toSet())

        store.remove(record)
        assertTrue(store.listFiles().isEmpty())
    }

    @Test
    fun `revocation during copy shreds the part file and leaves no residue`() {
        val root = File(temporaryFolder.root, "cache/vault_transient_previews")
        val store = TransientPreviewStore(root, clock = { 1L }, copyBufferBytes = 1024)
        var guardCalls = 0
        val payload = ByteArray(64 * 1024) { index -> (index % 251).toByte() }

        val failure = runCatching {
            store.materialize(
                fileName = "large.bin",
                sessionId = "session-1",
                lockGeneration = 1L,
                sourceRevision = "revision-1",
                leaseExpiresAtMillis = 1_000_000L,
                source = ByteArrayInputStream(payload),
                guard = { guardCalls++ == 0 },
            )
        }.exceptionOrNull()

        assertTrue(failure is TransientPreviewRevokedException)
        assertTrue(store.listFiles().isEmpty())
    }

    @Test
    fun `shredAll removes tracked files and untracked leftovers`() {
        val root = File(temporaryFolder.root, "cache/vault_transient_previews")
        val store = TransientPreviewStore(root, clock = { 1L })
        store.materialize(
            fileName = "tracked.txt",
            sessionId = "session-1",
            lockGeneration = 1L,
            sourceRevision = "revision-1",
            leaseExpiresAtMillis = 1_000_000L,
            source = marker.byteInputStream(),
            guard = { true },
        )
        val untracked = File(root, "leftover.bin").apply { writeText(marker) }
        val part = File(root, "leftover.part").apply { writeText(marker) }

        store.shredAll()

        assertFalse(untracked.exists())
        assertFalse(part.exists())
        assertTrue(store.listFiles().isEmpty())
    }

    @Test
    fun `lease expiry sweep deletes the preview file`() {
        val root = File(temporaryFolder.root, "cache/vault_transient_previews")
        val store = TransientPreviewStore(root, clock = { 100L })
        store.materialize(
            fileName = "expiring.txt",
            sessionId = "session-1",
            lockGeneration = 1L,
            sourceRevision = "revision-1",
            leaseExpiresAtMillis = 5_000L,
            source = marker.byteInputStream(),
            guard = { true },
        )
        assertEquals(1, store.listFiles().size)

        store.sweepExpired(nowMillis = 6_000L)

        assertTrue(store.listFiles().isEmpty())
    }

    @Test
    fun `process restart purge deletes every leftover file`() {
        val root = File(temporaryFolder.root, "cache/vault_transient_previews")
        root.mkdirs()
        File(root, "previous-process.txt").writeText(marker)
        File(root, "previous-process.part").writeText(marker)
        val restarted = TransientPreviewStore(root, clock = { 1L })

        restarted.purgeStaleOnStartup()

        assertTrue(restarted.listFiles().isEmpty())
    }

    @Test
    fun `cleanup racing with materialization cannot publish a plaintext file`() {
        val root = File(temporaryFolder.root, "cache/vault_transient_previews")
        val store = TransientPreviewStore(root, clock = { 1L }, copyBufferBytes = 512)
        val payload = ByteArray(8 * 1024) { 7 }
        val racingSource = object : InputStream() {
            private val delegate = ByteArrayInputStream(payload)
            private var firstRead = true

            override fun read(): Int = delegate.read()

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (firstRead) {
                    firstRead = false
                    store.shredAll()
                }
                return delegate.read(buffer, offset, length)
            }
        }

        val failure = runCatching {
            store.materialize(
                fileName = "racing.bin",
                sessionId = "session-1",
                lockGeneration = 1L,
                sourceRevision = "revision-1",
                leaseExpiresAtMillis = 1_000_000L,
                source = racingSource,
                guard = { true },
            )
        }.exceptionOrNull()

        assertTrue(failure is TransientPreviewRevokedException)
        assertTrue(store.listFiles().isEmpty())
    }

    @Test
    fun `legacy directory purge removes files and the directory itself`() {
        val legacy = File(temporaryFolder.root, "cache/attachment_preview").apply { mkdirs() }
        File(legacy, "old-preview.png").writeText(marker)

        TransientPreviewStore.purgeDirectory(legacy)

        assertFalse(legacy.exists())
    }
}
