package takagi.ru.monica.attachments.util

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * The only permission flags Monica ever attaches to a transient attachment
 * preview. Write access is never granted.
 */
internal const val TRANSIENT_PREVIEW_GRANT_FLAGS: Int =
    Intent.FLAG_GRANT_READ_URI_PERMISSION

/**
 * Distributable view of the transient preview directory.
 *
 * Implementations must remember every URI they hand out so that authorization
 * revocation can call `Context.revokeUriPermission` for each of them before the
 * backing file is shredded.
 */
internal interface TransientPreviewUriGateway {
    fun uriFor(file: File): Uri

    fun registerDistributed(uri: Uri)

    fun grantReadOnly(uri: Uri, targetPackage: String)

    fun createReadOnlyViewIntent(uri: Uri, mimeType: String, displayName: String): Intent?

    fun revoke(uri: Uri)

    fun revokeAll(files: Collection<File>)

    /**
     * Older builds exposed `<cacheDir>/attachment_preview/` through
     * FileProvider. Its path entry is gone, but grants handed out by an older
     * process can still be live, so revoke them with the historical URI shape.
     */
    fun revokeLegacyDirectory(directoryName: String, files: Collection<File>)
}

internal class FileProviderTransientPreviewUriGateway(
    private val context: Context,
    private val authority: String,
    private val uriFactory: (File) -> Uri = { file ->
        FileProvider.getUriForFile(context, authority, file)
    },
    private val targetPackageResolver: (Intent) -> String? = { intent ->
        context.packageManager
            .resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo
            ?.packageName
    },
) : TransientPreviewUriGateway {
    private val lock = Any()
    private val distributed = linkedSetOf<Uri>()

    override fun uriFor(file: File): Uri = uriFactory(file).also(::registerDistributed)

    override fun registerDistributed(uri: Uri) {
        synchronized(lock) { distributed += uri }
    }

    override fun grantReadOnly(uri: Uri, targetPackage: String) {
        registerDistributed(uri)
        context.grantUriPermission(targetPackage, uri, TRANSIENT_PREVIEW_GRANT_FLAGS)
    }

    override fun createReadOnlyViewIntent(
        uri: Uri,
        mimeType: String,
        displayName: String,
    ): Intent? {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(TRANSIENT_PREVIEW_GRANT_FLAGS)
            clipData = ClipData.newRawUri(displayName, uri)
        }
        val targetPackage = targetPackageResolver(intent) ?: return null
        grantReadOnly(uri, targetPackage)
        return intent
    }

    override fun revoke(uri: Uri) {
        synchronized(lock) { distributed.remove(uri) }
        runCatching {
            context.revokeUriPermission(uri, TRANSIENT_PREVIEW_GRANT_FLAGS)
        }
    }

    override fun revokeAll(files: Collection<File>) {
        val known = synchronized(lock) {
            val snapshot = distributed.toList()
            distributed.clear()
            snapshot
        }
        val fileUris = files.mapNotNull { file ->
            runCatching { uriFactory(file) }.getOrNull()
        }
        (known + fileUris)
            .distinct()
            .forEach { uri ->
                runCatching {
                    context.revokeUriPermission(uri, TRANSIENT_PREVIEW_GRANT_FLAGS)
                }
            }
    }

    override fun revokeLegacyDirectory(directoryName: String, files: Collection<File>) {
        files.forEach { file ->
            val legacyUri = Uri.Builder()
                .scheme("content")
                .authority(authority)
                .appendPath(directoryName)
                .appendPath(file.name)
                .build()
            runCatching {
                context.revokeUriPermission(legacyUri, TRANSIENT_PREVIEW_GRANT_FLAGS)
            }
        }
    }

    internal fun distributedUriCount(): Int = synchronized(lock) { distributed.size }
}
