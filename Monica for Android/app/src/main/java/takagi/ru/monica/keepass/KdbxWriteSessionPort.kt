package takagi.ru.monica.keepass

import takagi.ru.monica.utils.KeePassKdbxService

/**
 * The writer capabilities the active-vault adapters need: one commit session,
 * one native session for read-back, and cache invalidation.
 *
 * Credential material crosses this seam only as the in-flight override of the
 * live vault session; callers never receive the storage engine itself.
 */
internal interface KdbxWriteSessionPort {
    suspend fun <T> commit(
        databaseId: Long,
        expectedRevisionToken: String?,
        passwordOverride: String?,
        keyFileBytesOverride: ByteArray?,
        mutation: suspend (KdbxWriteSession) -> KdbxMutationPlan<T>,
    ): KdbxWriteCommit<T>

    suspend fun openNativeSession(
        databaseId: Long,
        passwordOverride: String? = null,
        keyFileBytesOverride: ByteArray? = null,
    ): Result<KeePassNativeSession>

    fun invalidateCache(databaseId: Long)
}

internal class KeePassServiceWriteSession(
    private val service: KeePassKdbxService,
) : KdbxWriteSessionPort {
    override suspend fun <T> commit(
        databaseId: Long,
        expectedRevisionToken: String?,
        passwordOverride: String?,
        keyFileBytesOverride: ByteArray?,
        mutation: suspend (KdbxWriteSession) -> KdbxMutationPlan<T>,
    ): KdbxWriteCommit<T> = service.executeWriteSession(
        databaseId = databaseId,
        expectedRevisionToken = expectedRevisionToken,
        passwordOverride = passwordOverride,
        keyFileBytesOverride = keyFileBytesOverride,
        mutation = mutation,
    )

    override suspend fun openNativeSession(
        databaseId: Long,
        passwordOverride: String?,
        keyFileBytesOverride: ByteArray?,
    ): Result<KeePassNativeSession> = service.openNativeSession(
        databaseId = databaseId,
        passwordOverride = passwordOverride,
        keyFileBytesOverride = keyFileBytesOverride,
    )

    override fun invalidateCache(databaseId: Long) {
        KeePassKdbxService.invalidateProcessCache(databaseId)
    }
}
