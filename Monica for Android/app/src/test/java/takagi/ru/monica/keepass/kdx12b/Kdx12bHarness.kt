package takagi.ru.monica.keepass.kdx12b

import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import java.io.File
import java.util.concurrent.Executor
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.attachments.storage.TransientPreviewStore
import takagi.ru.monica.attachments.util.TransientPreviewUriGateway
import takagi.ru.monica.keepass.ActiveVaultAttachmentPreviewService
import takagi.ru.monica.keepass.ActiveVaultAttachmentMetadata
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.kdx12.Kdx12Fixture
import takagi.ru.monica.keepass.kdx12.Kdx12Harness

/**
 * KDX-12-B fictional fixture.
 *
 * Reuses the KDX-12 runtime-generated KDBX (no committed secrets) and adds a
 * process-local transient preview directory plus a recording URI gateway.
 */
internal class Kdx12bHarness(folder: TemporaryFolder) {
    val kdx12 = Kdx12Harness(folder)
    val cacheRoot: File = File(folder.root, "cache").also { it.mkdirs() }
    val filesRoot: File = File(folder.root, "files").also { it.mkdirs() }
    val storeRoot: File = File(cacheRoot, TransientPreviewStore.DIR_NAME)
    val store = TransientPreviewStore(storeRoot, clock = kdx12.clock)
    val gateway = RecordingPreviewGateway()
    val service = ActiveVaultAttachmentPreviewService(
        authority = kdx12.authority,
        store = store,
        gateway = gateway,
        clock = kdx12.clock,
        cleanupExecutor = DIRECT_EXECUTOR,
        scheduler = null,
    )

    init {
        kdx12.authority.addAuthorizationListener { service.revokeAll() }
    }

    fun entry(): ActiveVaultEntry = kdx12.detail()

    fun textAttachment(entry: ActiveVaultEntry = entry()): ActiveVaultAttachmentMetadata =
        entry.attachments.first { it.fileName == Kdx12Fixture.TEXT_NAME }

    fun imageAttachment(entry: ActiveVaultEntry = entry()): ActiveVaultAttachmentMetadata =
        entry.attachments.first { it.fileName == Kdx12Fixture.IMAGE_NAME }

    fun transientFiles(): List<File> = store.listFiles()

    companion object {
        val DIRECT_EXECUTOR = Executor { runnable -> runnable.run() }
    }
}

internal class RecordingPreviewGateway(
    private val authority: String = "kdx12b.test.fileprovider",
) : TransientPreviewUriGateway {
    val issued = mutableListOf<Uri>()
    val grants = mutableListOf<Pair<String, Uri>>()
    val revoked = mutableListOf<Uri>()
    val legacyRevoked = mutableListOf<Uri>()

    override fun uriFor(file: File): Uri =
        Uri.Builder()
            .scheme("content")
            .authority(authority)
            .appendPath(TransientPreviewStore.DIR_NAME)
            .appendPath(file.name)
            .build()
            .also { issued += it }

    override fun registerDistributed(uri: Uri) {
        issued += uri
    }

    override fun grantReadOnly(uri: Uri, targetPackage: String) {
        issued += uri
        grants += targetPackage to uri
    }

    override fun createReadOnlyViewIntent(
        uri: Uri,
        mimeType: String,
        displayName: String,
    ): Intent {
        grantReadOnly(uri, "com.example.viewer")
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri(displayName, uri)
        }
    }

    override fun revoke(uri: Uri) {
        revoked += uri
    }

    override fun revokeAll(files: Collection<File>) {
        val fileUris = files.map(::uriFor)
        revoked += (issued.distinct() + fileUris).distinct()
        issued.clear()
    }

    override fun revokeLegacyDirectory(directoryName: String, files: Collection<File>) {
        files.forEach { file ->
            legacyRevoked += Uri.Builder()
                .scheme("content")
                .authority(authority)
                .appendPath(directoryName)
                .appendPath(file.name)
                .build()
        }
    }

    fun reset() {
        issued.clear()
        grants.clear()
        revoked.clear()
        legacyRevoked.clear()
    }
}

/**
 * Records the production gateway's calls to `Context.grantUriPermission` /
 * `Context.revokeUriPermission` without needing a real system provider.
 */
internal class RecordingContext(base: Context) : ContextWrapper(base) {
    val granted = mutableListOf<Triple<String, Uri, Int>>()
    val revoked = mutableListOf<Pair<Uri, Int>>()

    override fun grantUriPermission(toPackage: String?, uri: Uri?, modeFlags: Int) {
        if (toPackage != null && uri != null) {
            granted += Triple(toPackage, uri, modeFlags)
        }
    }

    override fun revokeUriPermission(uri: Uri?, modeFlags: Int) {
        if (uri != null) {
            revoked += uri to modeFlags
        }
    }
}
