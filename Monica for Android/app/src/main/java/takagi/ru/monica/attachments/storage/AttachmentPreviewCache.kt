package takagi.ru.monica.attachments.storage

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import takagi.ru.monica.attachments.util.FileProviderTransientPreviewUriGateway
import takagi.ru.monica.attachments.util.TransientPreviewUriGateway
import java.io.File
import java.io.InputStream

/**
 * 附件预览的短生命周期明文缓存。
 *
 * - 目录：`<cacheDir>/vault_transient_previews/`
 * - 文件名：`<uuid>.<ext>`（不携带用户文件名，仅保留扩展名）
 * - 普通活动库附件必须经 [ActiveVaultAttachmentPreviewService] 的租约绑定
 *   预览路径写入；本类的 [materialize] 仅服务于旧预览门面，并要求
 *   [TransientPreviewAuthorizationGate] 中存在当前活动库会话。
 * - 主动锁定、锁屏、切后台超时、换库、进程重启或显式撤销时，预览文件会被
 *   覆盖后删除，同时撤销已分发的 FileProvider URI 权限。
 */
class AttachmentPreviewCache internal constructor(
    context: Context,
    private val store: TransientPreviewStore,
    private val uriGateway: TransientPreviewUriGateway,
) {
    constructor(context: Context) : this(
        context = context.applicationContext,
        store = TransientPreviewStore(
            File(context.applicationContext.cacheDir, DIR_NAME)
        ),
        uriGateway = FileProviderTransientPreviewUriGateway(
            context = context.applicationContext,
            authority = "${context.applicationContext.packageName}.fileprovider",
        ),
    )

    /**
     * 把 [source] 的明文字节写入新的临时预览文件。
     *
     * 调用方负责在需要时通过 FileProvider 把它包装成 content URI。没有活动库
     * 授权时拒绝落盘，避免旧门面在锁库状态下生成明文副本。
     */
    suspend fun materialize(fileName: String, source: InputStream): File =
        withContext(Dispatchers.IO) {
            val authorization = TransientPreviewAuthorizationGate.current()
                ?: throw TransientPreviewRevokedException(
                    "Preview requires a live active vault authorization"
                )
            val record = store.materialize(
                fileName = fileName,
                sessionId = authorization.sessionId,
                lockGeneration = authorization.lockGeneration,
                sourceRevision = authorization.sourceRevision,
                leaseExpiresAtMillis = authorization.expiresAtMillis,
                source = source,
                guard = { TransientPreviewAuthorizationGate.isCurrent(authorization) },
            )
            record.file
        }

    /** 清理超过 [ttlMillis] 的预览临时文件。 */
    suspend fun purgeExpired(ttlMillis: Long = DEFAULT_TTL_MS) =
        withContext(Dispatchers.IO) {
            store.shredOlderThan(System.currentTimeMillis(), ttlMillis)
        }

    /** 撤销全部 FileProvider 授权并物理删除当前预览目录中的文件。 */
    suspend fun revokeAll() = withContext(Dispatchers.IO) {
        val files = store.listFiles()
        uriGateway.revokeAll(files)
        store.shredAll()
    }

    /** 仅供探针/诊断：列出当前临时预览文件。 */
    fun listTransientFiles(): List<File> = store.listFiles()

    companion object {
        const val DIR_NAME: String = TransientPreviewStore.DIR_NAME
        const val LEGACY_DIR_NAME: String = TransientPreviewStore.LEGACY_DIR_NAME
        const val DEFAULT_TTL_MS: Long = 10 * 60 * 1000L
    }
}
