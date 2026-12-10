package takagi.ru.monica.attachments.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Raised when a preview is no longer authorized while it is being written.
 * The partially written file has already been shredded when this escapes.
 */
internal class TransientPreviewRevokedException(message: String) : IOException(message)

internal data class TransientPreviewRecord(
    val file: File,
    val sessionId: String,
    val lockGeneration: Long,
    val sourceRevision: String,
    val createdAtMillis: Long,
    val leaseExpiresAtMillis: Long,
)

/**
 * Short-lived, app-private plaintext preview area for the single active vault.
 *
 * Invariants:
 * - every write requires a caller-supplied `guard` that re-checks the live
 *   vault session and preview lease; a false guard aborts the copy and shreds
 *   the part file;
 * - a completed preview never outlives [shredAll] / [shredSession]: those bump
 *   an epoch so a concurrent write cannot register a file after cleanup;
 * - deletion overwrites the bytes before unlinking. On flash storage this is
 *   best-effort physical erasure, not a guarantee;
 * - file names carry no user content (random UUID + sanitized extension).
 *
 * The store has no Android dependency and is safe to drive from JVM tests.
 */
internal class TransientPreviewStore(
    val root: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val copyBufferBytes: Int = 16 * 1024,
    private val shredBufferBytes: Int = 64 * 1024,
) {
    private val lock = Any()
    private val records = linkedMapOf<String, TransientPreviewRecord>()
    private var epoch = 0L

    fun ensureDirectory(): File {
        if (!root.exists() && !root.mkdirs() && !root.isDirectory) {
            throw IOException("Unable to create transient preview directory")
        }
        return root
    }

    fun listFiles(): List<File> =
        root.listFiles()
            ?.asSequence()
            ?.filter { it.isFile }
            ?.sortedBy { it.name }
            ?.toList()
            ?: emptyList()

    /**
     * Streams [source] into a newly created preview file.
     *
     * The guard is evaluated before the first byte, between every copied chunk
     * and once more before the file becomes visible. Lease/session revocation
     * therefore never leaves a complete file behind.
     */
    fun materialize(
        fileName: String,
        sessionId: String,
        lockGeneration: Long,
        sourceRevision: String,
        leaseExpiresAtMillis: Long,
        source: InputStream,
        guard: () -> Boolean,
    ): TransientPreviewRecord {
        val epochAtStart = synchronized(lock) { epoch }
        ensureDirectory()
        if (!guard()) {
            throw TransientPreviewRevokedException("Preview authorization is no longer live")
        }

        val target = File(root, "${UUID.randomUUID()}.${extensionFor(fileName)}")
        val part = File(root, "${target.name}.part")
        try {
            FileOutputStream(part).use { raw ->
                val out = raw.buffered()
                val buffer = ByteArray(copyBufferBytes)
                while (true) {
                    if (!guard()) {
                        throw TransientPreviewRevokedException(
                            "Preview authorization was revoked during materialization"
                        )
                    }
                    val read = source.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    out.write(buffer, 0, read)
                }
                out.flush()
                raw.fd.sync()
            }
            if (!guard()) {
                throw TransientPreviewRevokedException(
                    "Preview authorization was revoked before publish"
                )
            }
            if (synchronized(lock) { epoch != epochAtStart }) {
                throw TransientPreviewRevokedException(
                    "Preview cleanup raced with materialization"
                )
            }
            moveIntoPlace(part, target)

            val record = TransientPreviewRecord(
                file = target,
                sessionId = sessionId,
                lockGeneration = lockGeneration,
                sourceRevision = sourceRevision,
                createdAtMillis = clock(),
                leaseExpiresAtMillis = leaseExpiresAtMillis,
            )
            val registered = synchronized(lock) {
                if (epoch != epochAtStart) {
                    false
                } else {
                    records[target.path] = record
                    true
                }
            }
            if (!registered) {
                throw TransientPreviewRevokedException(
                    "Preview cleanup raced with materialization"
                )
            }
            return record
        } catch (error: Throwable) {
            shredAndDelete(part)
            shredAndDelete(target)
            throw error
        }
    }

    fun remove(record: TransientPreviewRecord) {
        synchronized(lock) {
            records.remove(record.file.path)
        }
        shredAndDelete(record.file)
    }

    /**
     * Bumps the cleanup epoch synchronously so an in-flight materialization
     * fails before publishing, without waiting for the physical shred.
     */
    fun invalidate() {
        synchronized(lock) { epoch += 1L }
    }

    /**
     * Revokes every preview for the current session and deletes every file in
     * the directory, including untracked leftovers from another store instance
     * or an earlier process.
     */
    fun shredAll() {
        val files = synchronized(lock) {
            epoch += 1L
            val known = records.values.map { it.file }
            records.clear()
            (known + listFiles()).distinctBy { it.absolutePath }
        }
        files.forEach(::shredAndDelete)
    }

    fun shredSession(sessionId: String) {
        val files = synchronized(lock) {
            epoch += 1L
            val matching = records.values.filter { it.sessionId == sessionId }
            matching.forEach { records.remove(it.file.path) }
            matching.map { it.file }
        }
        files.forEach(::shredAndDelete)
    }

    /**
     * Deletes previews whose lease deadline has passed and untracked files
     * older than [staleUntrackedAfterMillis]. In-flight `.part` files are left
     * to their writer because they are fresh.
     */
    fun sweepExpired(
        nowMillis: Long,
        staleUntrackedAfterMillis: Long = 60 * 60 * 1000L,
    ) {
        val toDelete = synchronized(lock) {
            val expired = records.values.filter { nowMillis >= it.leaseExpiresAtMillis }
            expired.forEach { records.remove(it.file.path) }
            expired.map { it.file }
        }
        toDelete.forEach(::shredAndDelete)

        val threshold = nowMillis - staleUntrackedAfterMillis
        listFiles().forEach { file ->
            val tracked = synchronized(lock) { records.containsKey(file.path) }
            if (!tracked && !file.name.endsWith(PART_SUFFIX) && file.lastModified() < threshold) {
                shredAndDelete(file)
            }
        }
    }

    /** Deletes previews older than [maxAgeMillis]; used by the legacy cache facade. */
    fun shredOlderThan(nowMillis: Long, maxAgeMillis: Long) {
        val threshold = nowMillis - maxAgeMillis
        val toDelete = synchronized(lock) {
            val old = records.values.filter { it.createdAtMillis < threshold }
            old.forEach { records.remove(it.file.path) }
            old.map { it.file }
        }
        toDelete.forEach(::shredAndDelete)
        listFiles().forEach { file ->
            if (!file.name.endsWith(PART_SUFFIX) && file.lastModified() < threshold) {
                shredAndDelete(file)
            }
        }
    }

    /**
     * Process-restart cleanup. Every file in the directory belongs to a dead
     * process and is removed; live sessions never exist before this runs.
     */
    fun purgeStaleOnStartup() {
        shredAll()
    }

    private fun moveIntoPlace(part: File, target: File) {
        try {
            Files.move(
                part.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                part.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun shredAndDelete(file: File) {
        if (!file.exists()) return
        if (file.isFile) {
            runCatching {
                val length = file.length()
                FileOutputStream(file, false).use { out ->
                    val zeros = ByteArray(shredBufferBytes)
                    var remaining = length
                    while (remaining > 0) {
                        val chunk = minOf(remaining, zeros.size.toLong()).toInt()
                        out.write(zeros, 0, chunk)
                        remaining -= chunk
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
        }
        if (!file.delete() && file.exists()) {
            runCatching { Files.deleteIfExists(file.toPath()) }
        }
    }

    companion object {
        const val DIR_NAME = "vault_transient_previews"
        const val LEGACY_DIR_NAME = "attachment_preview"
        private const val PART_SUFFIX = ".part"

        /** Best-effort shred of every file in a directory left by an older build. */
        fun purgeDirectory(directory: File) {
            directory.listFiles()?.forEach { file ->
                if (file.isFile) {
                    runCatching {
                        FileOutputStream(file, false).use { out ->
                            var remaining = file.length()
                            val zeros = ByteArray(64 * 1024)
                            while (remaining > 0) {
                                val chunk = minOf(remaining, zeros.size.toLong()).toInt()
                                out.write(zeros, 0, chunk)
                                remaining -= chunk
                            }
                            out.flush()
                            out.fd.sync()
                        }
                    }
                }
                if (!file.delete() && file.exists()) {
                    runCatching { Files.deleteIfExists(file.toPath()) }
                }
            }
            runCatching { directory.delete() }
        }

        private fun extensionFor(fileName: String): String {
            val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
                .lowercase()
                .filter { it.isLetterOrDigit() }
            return extension.takeIf { it.isNotBlank() }?.take(8) ?: "bin"
        }
    }
}

/**
 * Authorizations published by the main-process runtime for the legacy preview
 * facade. The facade has no per-request lease, so it may only materialize while
 * an active vault session is live; the same session generation gates every
 * write chunk.
 */
internal data class TransientPreviewAuthorization(
    val sessionId: String,
    val lockGeneration: Long,
    val sourceRevision: String,
    val expiresAtMillis: Long,
)

internal object TransientPreviewAuthorizationGate {
    @Volatile
    private var provider: (() -> TransientPreviewAuthorization?)? = null

    fun install(provider: (() -> TransientPreviewAuthorization?)?) {
        this.provider = provider
    }

    fun current(): TransientPreviewAuthorization? = provider?.invoke()

    fun isCurrent(authorization: TransientPreviewAuthorization): Boolean {
        val current = provider?.invoke() ?: return false
        return current.sessionId == authorization.sessionId &&
            current.lockGeneration == authorization.lockGeneration &&
            current.sourceRevision == authorization.sourceRevision
    }

    fun resetForTesting() {
        provider = null
    }
}
