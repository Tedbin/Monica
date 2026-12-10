package takagi.ru.monica.keepass

import app.keemobile.kotpass.models.BinaryData
import app.keemobile.kotpass.models.Entry
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.ByteString

/**
 * KDX-12-A attachment storage contract for the single active KDBX.
 *
 * Attachments are part of the credential-constrained vault content:
 *
 * - the non-secret index (file name, MIME, byte size, binary reference id) is
 *   projected from the decoded live session and never contains bytes;
 * - content is only readable through a lease-bound stream that rechecks lock
 *   generation, session, expiry and (periodically) the source revision;
 * - upload/replace/delete run through the existing KDBX writer and must be
 *   verified against the committed artifact before a caller sees success;
 * - a read-only source is rejected before the mutation port is invoked.
 *
 * This file has no Android, Room, DAO, preference-store, ContentResolver or
 * file-writing dependency. It never materializes a plaintext copy.
 */

/** Non-secret attachment metadata projected from one KDBX entry. */
internal data class ActiveVaultAttachmentMetadata(
    /** Stable `v1:<hash>:<name>` reference; no content is encoded in it. */
    val attachmentId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val protected: Boolean,
)

/** Freshly re-decoded committed state used for post-write verification. */
internal data class ActiveVaultAttachmentSnapshot(
    val databaseId: Long,
    val sourceRevision: String,
    val entries: List<ActiveVaultEntry>,
    val binaryPool: Map<ByteString, BinaryData>,
) {
    fun matching(nativeUuid: String): List<ActiveVaultEntry> =
        entries.filter { entry -> entry.uuid.equals(nativeUuid, ignoreCase = true) }
}

internal object ActiveVaultAttachmentIndex {
    fun metadataFor(
        entry: Entry,
        binaryPool: Map<ByteString, BinaryData>,
    ): List<ActiveVaultAttachmentMetadata> = entry.binaries.mapNotNull { reference ->
        val data = binaryPool[reference.hash] ?: return@mapNotNull null
        val size = runCatching { plainSize(data) }.getOrNull() ?: return@mapNotNull null
        ActiveVaultAttachmentMetadata(
            attachmentId = ActiveVaultAttachmentIds.encode(
                hashHex = reference.hash.hex(),
                fileName = reference.name,
            ),
            fileName = reference.name,
            mimeType = mimeTypeFor(reference.name),
            sizeBytes = size,
            protected = data.memoryProtection,
        )
    }

    /**
     * KDBX does not persist a MIME type; derive it from the file name. This is
     * display metadata only and is never used to decode bytes.
     */
    fun mimeTypeFor(fileName: String): String {
        val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
            .trim()
            .lowercase()
        return mimeTypes[extension] ?: DEFAULT_MIME
    }

    /** Plaintext size without retaining a second copy of the bytes. */
    fun plainSize(data: BinaryData): Long = when (data) {
        is BinaryData.Uncompressed -> data.rawContent.size.toLong()
        is BinaryData.Compressed -> data.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) total += count
            }
            total
        }
    }

    private const val DEFAULT_MIME = "application/octet-stream"

    private val mimeTypes = mapOf(
        "txt" to "text/plain",
        "log" to "text/plain",
        "md" to "text/markdown",
        "csv" to "text/csv",
        "json" to "application/json",
        "xml" to "application/xml",
        "pdf" to "application/pdf",
        "zip" to "application/zip",
        "gz" to "application/gzip",
        "7z" to "application/x-7z-compressed",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "bmp" to "image/bmp",
        "svg" to "image/svg+xml",
        "heic" to "image/heic",
        "mp3" to "audio/mpeg",
        "wav" to "audio/wav",
        "ogg" to "audio/ogg",
        "mp4" to "video/mp4",
        "webm" to "video/webm",
        "key" to "application/pgp-keys",
        "pem" to "application/x-pem-file",
        "cer" to "application/x-x509-ca-cert",
        "crt" to "application/x-x509-ca-cert",
        "der" to "application/x-x509-ca-cert",
    )
}

internal data class ActiveVaultAttachmentReference(
    val hashHex: String,
    val fileName: String?,
)

/**
 * Same on-disk reference syntax used by the legacy KeePass attachment rows
 * (`v1:<hash>:<urlencoded name>`), so new metadata can be compared with the
 * existing projection without a second unreconciled identifier format.
 */
internal object ActiveVaultAttachmentIds {
    private const val PREFIX = "v1:"
    private const val SEPARATOR = ":"

    fun encode(hashHex: String, fileName: String?): String {
        val hash = hashHex.trim()
        val name = fileName?.takeIf { it.isNotBlank() } ?: return hash
        return "$PREFIX${urlEncode(hash)}$SEPARATOR${urlEncode(name)}"
    }

    fun decode(raw: String): ActiveVaultAttachmentReference? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith(PREFIX)) {
            return ActiveVaultAttachmentReference(hashHex = trimmed, fileName = null)
        }
        val body = trimmed.removePrefix(PREFIX)
        val separator = body.indexOf(SEPARATOR)
        return if (separator < 0) {
            ActiveVaultAttachmentReference(hashHex = urlDecode(body), fileName = null)
        } else {
            ActiveVaultAttachmentReference(
                hashHex = urlDecode(body.substring(0, separator)),
                fileName = urlDecode(body.substring(separator + 1)).takeIf { it.isNotBlank() },
            )
        }
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, Charsets.UTF_8.name()) }.getOrElse { value }
}

/**
 * Accepts a native UUID or the KDX-05-A `kdbx:<databaseId>:<uuid>` key.
 * Numeric Room ids and `room:`/`local:` aliases never resolve.
 */
internal fun resolveActiveVaultEntryUuid(
    databaseId: Long,
    raw: String,
): String? {
    val parsed = ActiveVaultContentId.parse(raw)
    if (parsed != null) {
        if (parsed.databaseId != databaseId || parsed.subKey != null) return null
        return parsed.nativeUuid
    }
    return runCatching { UUID.fromString(raw.trim()).toString() }.getOrNull()
}

/** Thrown by a stream whose lease was revoked; carries the authorization cause. */
internal class ActiveVaultAttachmentRevokedException(
    val failure: ActiveVaultFailure,
) : IOException("Active vault attachment access revoked: $failure")

/**
 * Lease-bound attachment content.
 *
 * The metadata is safe to retain; [openStream] revalidates the lease every
 * time it is called and returns a stream that fails after lock, switch, expiry,
 * or (at bounded intervals) a source revision change.
 */
internal class ActiveVaultAttachmentContent internal constructor(
    val metadata: ActiveVaultAttachmentMetadata,
    private val streamFactory: () -> InputStream,
) {
    fun openStream(): InputStream = streamFactory()
}

internal class ActiveVaultAttachmentReader(
    private val authority: ActiveVaultAccessAuthority,
) {
    fun list(
        lease: ActiveVaultLease,
        entryUuid: String,
    ): ActiveVaultReadResult<List<ActiveVaultAttachmentMetadata>> =
        authority.attachmentList(lease, entryUuid)

    fun open(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
    ): ActiveVaultReadResult<ActiveVaultAttachmentContent> =
        authority.attachmentContent(lease, entryUuid, attachmentId)

    /**
     * Streams one attachment into a caller-owned output. No application-side
     * temporary file is created; the caller decides where the bytes go.
     */
    suspend fun copyTo(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        output: OutputStream,
    ): ActiveVaultReadResult<Long> {
        val opened = when (val result = open(lease, entryUuid, attachmentId)) {
            is ActiveVaultReadResult.Failure -> return result
            is ActiveVaultReadResult.Success -> result.value
        }
        val input = try {
            opened.openStream()
        } catch (revoked: ActiveVaultAttachmentRevokedException) {
            return ActiveVaultReadResult.Failure(revoked.failure)
        } catch (_: IOException) {
            return ActiveVaultReadResult.Failure(ActiveVaultFailure.SourceUnavailable)
        }
        return try {
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) {
                    output.write(buffer, 0, count)
                    total += count
                }
            }
            ActiveVaultReadResult.Success(total)
        } catch (revoked: ActiveVaultAttachmentRevokedException) {
            ActiveVaultReadResult.Failure(revoked.failure)
        } catch (_: IOException) {
            ActiveVaultReadResult.Failure(ActiveVaultFailure.SourceUnavailable)
        } finally {
            runCatching { input.close() }
        }
    }
}

internal sealed interface ActiveVaultAttachmentCommit {
    data class Committed(
        val databaseId: Long,
        val sourceRevision: String,
        val snapshot: ActiveVaultAttachmentSnapshot,
        val entryUuid: String,
        /** Null for delete. */
        val attachment: ActiveVaultAttachmentMetadata?,
    ) : ActiveVaultAttachmentCommit

    /** The source may be durable, but verification/recovery is still pending. */
    data class DurableNeedsRecovery(
        val databaseId: Long,
        val sourceRevision: String?,
        val cause: String? = null,
    ) : ActiveVaultAttachmentCommit

    data class NotCommitted(
        val failure: ActiveVaultFailure,
        val cause: String? = null,
    ) : ActiveVaultAttachmentCommit
}

/**
 * Mutation port over the existing KDX-03/KDBX writer.
 *
 * Implementations must commit only to the active KDBX source, return the
 * entries and binary pool decoded back from the committed artifact, and never
 * create a Room row, local ciphertext cache or plaintext file.
 */
internal interface ActiveVaultAttachmentMutationPort {
    suspend fun add(
        lease: ActiveVaultLease,
        entryUuid: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean = true,
    ): ActiveVaultAttachmentCommit

    suspend fun replace(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean = true,
    ): ActiveVaultAttachmentCommit

    suspend fun remove(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
    ): ActiveVaultAttachmentCommit
}

internal enum class ActiveVaultAttachmentWriteOutcome {
    UPLOADED,
    REPLACED,
    DELETED,
}

internal enum class ActiveVaultAttachmentWriteFailure {
    Locked,
    SourceChanged,
    ReadOnly,
    CrossVaultRejected,
    EntryNotFound,
    AttachmentNotFound,
    InvalidRequest,
    WriteFailed,
    VerificationFailed,
    DurableNeedsRecovery,
    Denied,
}

internal val ActiveVaultAttachmentWriteFailure.retryable: Boolean
    get() = when (this) {
        ActiveVaultAttachmentWriteFailure.Locked,
        ActiveVaultAttachmentWriteFailure.SourceChanged,
        ActiveVaultAttachmentWriteFailure.WriteFailed -> true

        ActiveVaultAttachmentWriteFailure.ReadOnly,
        ActiveVaultAttachmentWriteFailure.CrossVaultRejected,
        ActiveVaultAttachmentWriteFailure.EntryNotFound,
        ActiveVaultAttachmentWriteFailure.AttachmentNotFound,
        ActiveVaultAttachmentWriteFailure.InvalidRequest,
        ActiveVaultAttachmentWriteFailure.VerificationFailed,
        ActiveVaultAttachmentWriteFailure.DurableNeedsRecovery,
        ActiveVaultAttachmentWriteFailure.Denied -> false
    }

internal sealed interface ActiveVaultAttachmentWriteResult {
    data class Saved(
        val outcome: ActiveVaultAttachmentWriteOutcome,
        /** Null for delete; delete removes the addressable metadata. */
        val attachment: ActiveVaultAttachmentMetadata?,
        val sourceRevision: String,
    ) : ActiveVaultAttachmentWriteResult

    data class Rejected(
        val failure: ActiveVaultAttachmentWriteFailure,
        val retryable: Boolean,
        val cause: ActiveVaultFailure? = null,
        val detail: String? = null,
    ) : ActiveVaultAttachmentWriteResult
}

/**
 * Upload/replace/delete over the active KDBX.
 *
 * Order:
 * 1. authority preflight (lock, expiry, source revision, read-only) before the
 *    port is invoked;
 * 2. entry/attachment identity resolved from the live metadata index;
 * 3. the injected KDBX port commits and re-reads the artifact;
 * 4. the reported revision and attachment content are re-verified;
 * 5. the post-commit lease is rechecked and the session is rebased.
 *
 * A successful result is only returned after verification; there is no
 * Room-only or local-draft success path.
 */
internal class ActiveVaultAttachmentWriteService(
    private val authority: ActiveVaultAccessAuthority,
    private val port: ActiveVaultAttachmentMutationPort,
) {
    suspend fun upload(
        lease: ActiveVaultLease,
        entryUuid: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean = true,
        onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
    ): ActiveVaultAttachmentWriteResult {
        val preflight = preflight(lease, entryUuid) ?: return rejected(
            ActiveVaultAttachmentWriteFailure.InvalidRequest,
            detail = "entry-identity-rejected",
        )
        if (preflight.rejection != null) return preflight.rejection
        val name = normalizeFileName(fileName) ?: return rejected(
            ActiveVaultAttachmentWriteFailure.InvalidRequest,
            detail = "invalid-file-name",
        )
        val expectedId = ActiveVaultAttachmentIds.encode(contentHashHex(bytes), name)

        val commit = try {
            port.add(
                lease = lease,
                entryUuid = preflight.nativeUuid,
                fileName = name,
                bytes = bytes,
                memoryProtection = memoryProtection,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return rejected(
                ActiveVaultAttachmentWriteFailure.WriteFailed,
                detail = error.javaClass.simpleName,
            )
        }

        return finish(
            commit = commit,
            lease = lease,
            nativeUuid = preflight.nativeUuid,
            outcome = ActiveVaultAttachmentWriteOutcome.UPLOADED,
            expectedAttachmentId = expectedId,
            previousAttachmentId = null,
            deleted = false,
            onCommitted = onCommitted,
        )
    }

    suspend fun replace(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        fileName: String,
        bytes: ByteArray,
        memoryProtection: Boolean = true,
        onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
    ): ActiveVaultAttachmentWriteResult {
        val preflight = preflight(lease, entryUuid) ?: return rejected(
            ActiveVaultAttachmentWriteFailure.InvalidRequest,
            detail = "entry-identity-rejected",
        )
        if (preflight.rejection != null) return preflight.rejection
        val current = requireNotNull(preflight.entry)
        val existing = current.attachments.firstOrNull {
            it.attachmentId.equals(attachmentId, ignoreCase = true)
        } ?: return rejected(
            ActiveVaultAttachmentWriteFailure.AttachmentNotFound,
            detail = "attachment-not-found",
        )
        val name = normalizeFileName(fileName) ?: return rejected(
            ActiveVaultAttachmentWriteFailure.InvalidRequest,
            detail = "invalid-file-name",
        )
        val expectedId = ActiveVaultAttachmentIds.encode(contentHashHex(bytes), name)

        val commit = try {
            port.replace(
                lease = lease,
                entryUuid = preflight.nativeUuid,
                attachmentId = existing.attachmentId,
                fileName = name,
                bytes = bytes,
                memoryProtection = memoryProtection,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return rejected(
                ActiveVaultAttachmentWriteFailure.WriteFailed,
                detail = error.javaClass.simpleName,
            )
        }

        return finish(
            commit = commit,
            lease = lease,
            nativeUuid = preflight.nativeUuid,
            outcome = ActiveVaultAttachmentWriteOutcome.REPLACED,
            expectedAttachmentId = expectedId,
            previousAttachmentId = existing.attachmentId,
            deleted = false,
            onCommitted = onCommitted,
        )
    }

    suspend fun delete(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
        onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
    ): ActiveVaultAttachmentWriteResult {
        val preflight = preflight(lease, entryUuid) ?: return rejected(
            ActiveVaultAttachmentWriteFailure.InvalidRequest,
            detail = "entry-identity-rejected",
        )
        if (preflight.rejection != null) return preflight.rejection
        val current = requireNotNull(preflight.entry)
        val existing = current.attachments.firstOrNull {
            it.attachmentId.equals(attachmentId, ignoreCase = true)
        } ?: return rejected(
            ActiveVaultAttachmentWriteFailure.AttachmentNotFound,
            detail = "attachment-not-found",
        )

        val commit = try {
            port.remove(
                lease = lease,
                entryUuid = preflight.nativeUuid,
                attachmentId = existing.attachmentId,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            return rejected(
                ActiveVaultAttachmentWriteFailure.WriteFailed,
                detail = error.javaClass.simpleName,
            )
        }

        return finish(
            commit = commit,
            lease = lease,
            nativeUuid = preflight.nativeUuid,
            outcome = ActiveVaultAttachmentWriteOutcome.DELETED,
            expectedAttachmentId = null,
            previousAttachmentId = existing.attachmentId,
            deleted = true,
            onCommitted = onCommitted,
        )
    }

    private data class Preflight(
        val nativeUuid: String,
        val entry: ActiveVaultEntry? = null,
        val rejection: ActiveVaultAttachmentWriteResult.Rejected? = null,
    )

    private fun preflight(lease: ActiveVaultLease, entryUuid: String): Preflight? {
        val uuid = resolveActiveVaultEntryUuid(lease.databaseId, entryUuid) ?: return null
        val authorization = authority.verifyWritableAttachmentLease(lease)
        if (authorization != null) {
            return Preflight(
                nativeUuid = uuid,
                rejection = rejected(mapAuthorizationFailure(authorization), authorization),
            )
        }
        return when (val detail = authority.detail(lease, uuid)) {
            is ActiveVaultReadResult.Failure -> Preflight(
                nativeUuid = uuid,
                rejection = rejected(mapReadFailure(detail.failure), detail.failure),
            )
            is ActiveVaultReadResult.Success -> Preflight(
                nativeUuid = uuid,
                entry = detail.value,
            )
        }
    }

    private suspend fun finish(
        commit: ActiveVaultAttachmentCommit,
        lease: ActiveVaultLease,
        nativeUuid: String,
        outcome: ActiveVaultAttachmentWriteOutcome,
        expectedAttachmentId: String?,
        previousAttachmentId: String?,
        deleted: Boolean,
        onCommitted: suspend (ActiveVaultAttachmentSnapshot) -> ActiveVaultAttachmentWriteFailure?,
    ): ActiveVaultAttachmentWriteResult {
        var verifiedAttachment: ActiveVaultAttachmentMetadata? = null
        when (commit) {
            is ActiveVaultAttachmentCommit.NotCommitted -> return rejected(
                mapCommitFailure(commit.failure),
                commit.failure,
                detail = commit.cause,
            )

            is ActiveVaultAttachmentCommit.DurableNeedsRecovery -> return rejected(
                ActiveVaultAttachmentWriteFailure.DurableNeedsRecovery,
                detail = commit.cause,
            )

            is ActiveVaultAttachmentCommit.Committed -> {
                if (commit.databaseId != lease.databaseId) {
                    return rejected(ActiveVaultAttachmentWriteFailure.CrossVaultRejected)
                }
                if (commit.sourceRevision.isBlank() ||
                    commit.sourceRevision == lease.sourceRevision
                ) {
                    return rejected(
                        ActiveVaultAttachmentWriteFailure.VerificationFailed,
                        detail = "revision-not-advanced",
                    )
                }
                if (!commit.entryUuid.equals(nativeUuid, ignoreCase = true)) {
                    return rejected(
                        ActiveVaultAttachmentWriteFailure.VerificationFailed,
                        detail = "committed-identity-mismatch",
                    )
                }
                val snapshot = commit.snapshot
                if (snapshot.databaseId != lease.databaseId ||
                    snapshot.sourceRevision != commit.sourceRevision
                ) {
                    return rejected(
                        ActiveVaultAttachmentWriteFailure.VerificationFailed,
                        detail = "committed-snapshot-mismatch",
                    )
                }
                val matches = snapshot.matching(nativeUuid)
                if (matches.size != 1) {
                    return rejected(
                        ActiveVaultAttachmentWriteFailure.VerificationFailed,
                        detail = "committed-entry-missing-or-ambiguous",
                    )
                }
                val committedEntry = matches.single()

                if (deleted) {
                    val oldId = previousAttachmentId
                    if (oldId != null && committedEntry.attachments.any {
                            it.attachmentId.equals(oldId, ignoreCase = true)
                        }
                    ) {
                        return rejected(
                            ActiveVaultAttachmentWriteFailure.VerificationFailed,
                            detail = "deleted-attachment-still-present",
                        )
                    }
                } else {
                    val expectedId = expectedAttachmentId
                        ?: return rejected(
                            ActiveVaultAttachmentWriteFailure.VerificationFailed,
                            detail = "missing-expected-attachment",
                        )
                    val committed = committedEntry.attachments.firstOrNull {
                        it.attachmentId == expectedId
                    } ?: return rejected(
                        ActiveVaultAttachmentWriteFailure.VerificationFailed,
                        detail = "uploaded-attachment-missing",
                    )
                    verifiedAttachment = committed
                    if (previousAttachmentId != null &&
                        previousAttachmentId != expectedId &&
                        committedEntry.attachments.any {
                            it.attachmentId.equals(previousAttachmentId, ignoreCase = true)
                        }
                    ) {
                        return rejected(
                            ActiveVaultAttachmentWriteFailure.VerificationFailed,
                            detail = "replaced-attachment-still-present",
                        )
                    }
                    val reference = ActiveVaultAttachmentIds.decode(expectedId)
                    if (reference == null ||
                        !snapshot.binaryPool.keys.any { hash ->
                            hash.hex().equals(reference.hashHex, ignoreCase = true)
                        }
                    ) {
                        return rejected(
                            ActiveVaultAttachmentWriteFailure.VerificationFailed,
                            detail = "committed-binary-missing",
                        )
                    }
                }

                // A clean write changes the source revision; SourceChanged is
                // the expected post-commit lease result. Lock, expiry, switch
                // and external revision changes still suppress publication.
                val postCommit = authority.leaseStatus(lease)
                if (postCommit is ActiveVaultReadResult.Failure &&
                    postCommit.failure != ActiveVaultFailure.SourceChanged
                ) {
                    return rejected(
                        mapAuthorizationFailure(postCommit.failure),
                        postCommit.failure,
                    )
                }

                val rebaseFailure = onCommitted(snapshot)
                if (rebaseFailure != null) {
                    return rejected(
                        ActiveVaultAttachmentWriteFailure.VerificationFailed,
                        detail = "post-commit-rebase:${rebaseFailure.name}",
                    )
                }
                return ActiveVaultAttachmentWriteResult.Saved(
                    outcome = outcome,
                    attachment = if (deleted) null else verifiedAttachment,
                    sourceRevision = commit.sourceRevision,
                )
            }
        }
    }

    private fun normalizeFileName(raw: String): String? =
        raw.trim().takeIf { it.isNotEmpty() && it.length <= MAX_FILE_NAME_LENGTH }

    private fun contentHashHex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private fun mapAuthorizationFailure(failure: ActiveVaultFailure): ActiveVaultAttachmentWriteFailure =
        when (failure) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled -> ActiveVaultAttachmentWriteFailure.Locked

            ActiveVaultFailure.SourceChanged -> ActiveVaultAttachmentWriteFailure.SourceChanged
            ActiveVaultFailure.ReadOnly -> ActiveVaultAttachmentWriteFailure.ReadOnly
            ActiveVaultFailure.CrossVaultRejected ->
                ActiveVaultAttachmentWriteFailure.CrossVaultRejected
            ActiveVaultFailure.EntryNotFound -> ActiveVaultAttachmentWriteFailure.EntryNotFound
            ActiveVaultFailure.InvalidRequest -> ActiveVaultAttachmentWriteFailure.InvalidRequest
            else -> ActiveVaultAttachmentWriteFailure.Denied
        }

    private fun mapReadFailure(failure: ActiveVaultFailure): ActiveVaultAttachmentWriteFailure =
        when (failure) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled -> ActiveVaultAttachmentWriteFailure.Locked

            ActiveVaultFailure.SourceChanged -> ActiveVaultAttachmentWriteFailure.SourceChanged
            ActiveVaultFailure.CrossVaultRejected ->
                ActiveVaultAttachmentWriteFailure.CrossVaultRejected
            ActiveVaultFailure.EntryNotFound -> ActiveVaultAttachmentWriteFailure.EntryNotFound
            ActiveVaultFailure.CorruptedSource ->
                ActiveVaultAttachmentWriteFailure.VerificationFailed
            else -> ActiveVaultAttachmentWriteFailure.Denied
        }

    private fun mapCommitFailure(failure: ActiveVaultFailure): ActiveVaultAttachmentWriteFailure =
        when (failure) {
            ActiveVaultFailure.Locked,
            ActiveVaultFailure.Expired,
            ActiveVaultFailure.UnknownLease,
            ActiveVaultFailure.RequestCompleted,
            ActiveVaultFailure.RequestCancelled -> ActiveVaultAttachmentWriteFailure.Locked

            ActiveVaultFailure.SourceChanged -> ActiveVaultAttachmentWriteFailure.SourceChanged
            ActiveVaultFailure.ReadOnly -> ActiveVaultAttachmentWriteFailure.ReadOnly
            ActiveVaultFailure.CrossVaultRejected ->
                ActiveVaultAttachmentWriteFailure.CrossVaultRejected
            ActiveVaultFailure.EntryNotFound -> ActiveVaultAttachmentWriteFailure.EntryNotFound
            ActiveVaultFailure.InvalidRequest -> ActiveVaultAttachmentWriteFailure.InvalidRequest
            ActiveVaultFailure.WriteUnavailable -> ActiveVaultAttachmentWriteFailure.WriteFailed
            else -> ActiveVaultAttachmentWriteFailure.WriteFailed
        }

    private fun rejected(
        failure: ActiveVaultAttachmentWriteFailure,
        cause: ActiveVaultFailure? = null,
        detail: String? = null,
    ): ActiveVaultAttachmentWriteResult.Rejected =
        ActiveVaultAttachmentWriteResult.Rejected(
            failure = failure,
            retryable = failure.retryable,
            cause = cause,
            detail = detail,
        )

    private companion object {
        const val MAX_FILE_NAME_LENGTH = 512
    }
}
