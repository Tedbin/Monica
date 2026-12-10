package takagi.ru.monica.keepass

import android.content.Intent
import android.net.Uri
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import takagi.ru.monica.attachments.storage.TransientPreviewRecord
import takagi.ru.monica.attachments.storage.TransientPreviewRevokedException
import takagi.ru.monica.attachments.storage.TransientPreviewStore
import takagi.ru.monica.attachments.util.TransientPreviewUriGateway

/**
 * User-facing boundary of external preview consumption.
 *
 * Monica can shred its own sandbox copy and revoke the FileProvider grant, but
 * once an external viewer has read bytes into its own process (or persisted
 * them), that copy is outside Monica's control. This sentence is the text a
 * future preview surface should show next to the external-open action.
 */
internal const val EXTERNAL_PREVIEW_BOUNDARY_NOTICE =
    "外部应用读取附件后，其进程内的副本无法随 Monica 锁库撤回"

internal sealed interface ActiveVaultPreviewResult {
    data class Success(val preview: ActiveVaultPreview) : ActiveVaultPreviewResult

    data class Failure(
        val failure: ActiveVaultFailure,
        val cause: String? = null,
    ) : ActiveVaultPreviewResult
}

internal data class ActiveVaultPreview(
    val previewId: String,
    val uri: Uri,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val expiresAtMillis: Long,
)

/**
 * KDX-12-B preview lifecycle.
 *
 * A plaintext preview only exists while:
 * - the attachment lease that produced it is live; and
 * - the active vault session is live and unchanged.
 *
 * Every invalidation path registered by [ActiveVaultRuntime] funnels into
 * [revokeAll], which revokes all distributed URIs and shreds every file in the
 * transient directory. External viewers keep data they already read; that
 * boundary is documented and not used as an excuse to retain Monica-side
 * plaintext.
 */
internal class ActiveVaultAttachmentPreviewService(
    private val authority: ActiveVaultAccessAuthority,
    private val store: TransientPreviewStore,
    private val gateway: TransientPreviewUriGateway,
    private val clock: () -> Long = System::currentTimeMillis,
    private val cleanupExecutor: Executor = newCleanupExecutor(),
    private val scheduler: ScheduledExecutorService? = newSweepScheduler(),
) {
    private data class LivePreview(
        val previewId: String,
        val lease: ActiveVaultLease,
        val record: TransientPreviewRecord,
        val uri: Uri,
        val fileName: String,
        val mimeType: String,
        val sizeBytes: Long,
    )

    private val lock = Any()
    private val previews = linkedMapOf<String, LivePreview>()
    private val reader = ActiveVaultAttachmentReader(authority)

    @Volatile
    private var leaseSweep: ScheduledFuture<*>? = null

    @Volatile
    private var sessionSweep: ScheduledFuture<*>? = null

    suspend fun prepare(
        lease: ActiveVaultLease,
        entryUuid: String,
        attachmentId: String,
    ): ActiveVaultPreviewResult = withContext(Dispatchers.IO) {
        if (!authority.isLeaseLiveWithoutSourceProbe(lease)) {
            return@withContext deny(lease, ActiveVaultFailure.Locked)
        }
        val content = when (val opened = reader.open(lease, entryUuid, attachmentId)) {
            is ActiveVaultReadResult.Failure ->
                return@withContext deny(lease, opened.failure)
            is ActiveVaultReadResult.Success -> opened.value
        }
        val metadata = content.metadata
        val guard = {
            clock() < lease.expiresAtMillis &&
                authority.isLeaseLiveWithoutSourceProbe(lease)
        }
        val record = try {
            content.openStream().use { input ->
                store.materialize(
                    fileName = metadata.fileName,
                    sessionId = lease.sessionId,
                    lockGeneration = lease.lockGeneration,
                    sourceRevision = lease.sourceRevision,
                    leaseExpiresAtMillis = lease.expiresAtMillis,
                    source = input,
                    guard = guard,
                )
            }
        } catch (revoked: ActiveVaultAttachmentRevokedException) {
            return@withContext deny(lease, revoked.failure)
        } catch (revoked: TransientPreviewRevokedException) {
            return@withContext deny(
                lease = lease,
                failure = ActiveVaultFailure.Locked,
                cause = "preview-revoked",
            )
        } catch (error: IOException) {
            return@withContext deny(
                lease = lease,
                failure = ActiveVaultFailure.SourceUnavailable,
                cause = error.javaClass.simpleName,
            )
        }

        if (!guard()) {
            store.remove(record)
            return@withContext deny(lease, ActiveVaultFailure.Locked)
        }
        val uri = try {
            gateway.uriFor(record.file)
        } catch (error: Throwable) {
            store.remove(record)
            return@withContext deny(
                lease = lease,
                failure = ActiveVaultFailure.SourceUnavailable,
                cause = "file-provider-unavailable",
            )
        }

        val previewId = UUID.randomUUID().toString()
        val preview = LivePreview(
            previewId = previewId,
            lease = lease,
            record = record,
            uri = uri,
            fileName = metadata.fileName,
            mimeType = metadata.mimeType,
            sizeBytes = metadata.sizeBytes,
        )
        synchronized(lock) { previews[previewId] = preview }
        // Close the window where lock/cleanup ran between the guard check and
        // registration; the listener cleans registered previews, this cleans
        // the orphan if the listener already finished.
        if (!guard() || !authority.isLeaseLiveWithoutSourceProbe(lease)) {
            discard(previewId)
            return@withContext ActiveVaultPreviewResult.Failure(ActiveVaultFailure.Locked)
        }
        scheduleLeaseSweep(lease.expiresAtMillis)
        ActiveVaultPreviewResult.Success(
            ActiveVaultPreview(
                previewId = previewId,
                uri = uri,
                fileName = metadata.fileName,
                mimeType = metadata.mimeType,
                sizeBytes = metadata.sizeBytes,
                expiresAtMillis = lease.expiresAtMillis,
            )
        )
    }

    /** Grants read-only access to one already resolved external package. */
    fun grantReadOnly(previewId: String, targetPackage: String): Boolean {
        val preview = livePreview(previewId) ?: return false
        gateway.grantReadOnly(preview.uri, targetPackage)
        return true
    }

    /**
     * Returns an ACTION_VIEW intent that carries only
     * `FLAG_GRANT_READ_URI_PERMISSION`, or null when no viewer resolves or the
     * preview is no longer authorized.
     */
    fun createViewIntent(previewId: String): Intent? {
        val preview = livePreview(previewId) ?: return null
        return gateway.createReadOnlyViewIntent(
            uri = preview.uri,
            mimeType = preview.mimeType,
            displayName = preview.fileName,
        )
    }

    /** Input source for in-app rendering; does not grant any external access. */
    fun uriFor(previewId: String): Uri? = livePreview(previewId)?.uri

    /**
     * Removes one preview immediately: revoke the URI first, then shred the
     * file. The authority request is completed when it is still live.
     */
    fun discard(previewId: String): Boolean {
        val preview = synchronized(lock) { previews.remove(previewId) } ?: return false
        gateway.revoke(preview.uri)
        cleanupExecutor.execute { store.remove(preview.record) }
        runCatching { authority.completeRequest(preview.lease) }
        return true
    }

    /** Deletes previews that are past their lease or whose session died. */
    fun sweepExpired() {
        val now = clock()
        val snapshot = synchronized(lock) { previews.values.toList() }
        snapshot.forEach { preview ->
            if (now >= preview.lease.expiresAtMillis ||
                !authority.isLeaseLiveWithoutSourceProbe(preview.lease)
            ) {
                discard(preview.previewId)
            }
        }
        cleanupExecutor.execute { store.sweepExpired(now) }
    }

    /**
     * Full revocation invoked by the authority lifecycle listener: screen
     * lock, main-task removal, background expiry, vault switch, process
     * restart and source revision changes all land here.
     */
    fun revokeAll() {
        // Fail any concurrent materialization before the asynchronous shred.
        store.invalidate()
        val tracked = synchronized(lock) {
            val snapshot = previews.values.toList()
            previews.clear()
            snapshot
        }
        val files = store.listFiles()
        gateway.revokeAll(files + tracked.map { it.record.file })
        cleanupExecutor.execute { store.shredAll() }
        leaseSweep?.cancel(false)
        sessionSweep?.cancel(false)
    }

    /**
     * Arms a full revocation at the background auto-lock deadline. The
     * scheduler is best-effort: Android may freeze a backgrounded process, in
     * which case the foreground transition or the next process start purges
     * the same directory.
     */
    fun scheduleSessionRevokeAt(deadlineAtMillis: Long?) {
        sessionSweep?.cancel(false)
        sessionSweep = null
        val scheduler = scheduler ?: return
        val deadline = deadlineAtMillis ?: return
        val delay = (deadline - clock()).coerceAtLeast(0L)
        sessionSweep = scheduler.schedule(
            { revokeAll() },
            delay,
            TimeUnit.MILLISECONDS,
        )
    }

    fun cancelSessionSweep() {
        sessionSweep?.cancel(false)
        sessionSweep = null
    }

    internal fun activePreviewCount(): Int = synchronized(lock) { previews.size }

    internal fun shutdownForTesting() {
        leaseSweep?.cancel(false)
        sessionSweep?.cancel(false)
        scheduler?.shutdownNow()
    }

    private fun deny(
        lease: ActiveVaultLease,
        failure: ActiveVaultFailure,
        cause: String? = null,
    ): ActiveVaultPreviewResult {
        runCatching { authority.completeRequest(lease) }
        return ActiveVaultPreviewResult.Failure(failure, cause)
    }

    private fun livePreview(previewId: String): LivePreview? {
        val preview = synchronized(lock) { previews[previewId] } ?: return null
        if (clock() >= preview.lease.expiresAtMillis ||
            !authority.isLeaseLiveWithoutSourceProbe(preview.lease)
        ) {
            discard(previewId)
            return null
        }
        return preview
    }

    private fun scheduleLeaseSweep(deadlineAtMillis: Long) {
        val scheduler = scheduler ?: return
        val earliest = synchronized(lock) {
            previews.values.minOfOrNull { it.lease.expiresAtMillis }
        } ?: deadlineAtMillis
        leaseSweep?.cancel(false)
        val delay = (earliest - clock()).coerceAtLeast(0L)
        leaseSweep = scheduler.schedule(
            { sweepExpired() },
            delay,
            TimeUnit.MILLISECONDS,
        )
    }

    private companion object {
        fun newCleanupExecutor(): Executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "kdx12b-preview-cleaner").apply { isDaemon = true }
        }

        fun newSweepScheduler(): ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "kdx12b-preview-expiry").apply { isDaemon = true }
            }
    }
}

/**
 * Main-process preview bridge for the attachment UI.
 *
 * The bridge requests a short-lived ATTACHMENT lease, materializes the preview
 * only while it is live, and exposes read-only distribution helpers. It never
 * falls back to a raw file URI, never grants write access and never writes
 * outside the transient preview directory.
 */
internal object ActiveVaultAttachmentPreviewBridge {
    const val DEFAULT_PREVIEW_TTL_MILLIS: Long = 10 * 60 * 1000L

    suspend fun prepare(
        entryUuid: String,
        attachmentId: String,
        ttlMillis: Long = DEFAULT_PREVIEW_TTL_MILLIS,
    ): ActiveVaultPreviewResult {
        val service = ActiveVaultRuntime.attachmentPreviewService()
            ?: return ActiveVaultPreviewResult.Failure(
                failure = ActiveVaultFailure.LifecycleUnavailable,
                cause = "preview-unavailable",
            )
        val lease = when (
            val result = ActiveVaultRuntime.requestAttachmentLease(
                requestId = ActiveVaultRuntime.newRequestId(),
                ttlMillis = ttlMillis,
            )
        ) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed ->
                return ActiveVaultPreviewResult.Failure(result.failure)
        }
        return service.prepare(lease, entryUuid, attachmentId)
    }

    fun grantReadOnly(previewId: String, targetPackage: String): Boolean =
        ActiveVaultRuntime.attachmentPreviewService()
            ?.grantReadOnly(previewId, targetPackage)
            ?: false

    fun createViewIntent(previewId: String): Intent? =
        ActiveVaultRuntime.attachmentPreviewService()?.createViewIntent(previewId)

    fun uriFor(previewId: String): Uri? =
        ActiveVaultRuntime.attachmentPreviewService()?.uriFor(previewId)

    fun discard(previewId: String): Boolean =
        ActiveVaultRuntime.attachmentPreviewService()?.discard(previewId) ?: false
}
