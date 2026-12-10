package takagi.ru.monica.keepass

import takagi.ru.monica.utils.KeePassKdbxService

/**
 * Process-wide KDBX cache lifecycle, separated from the storage engine.
 *
 * Restore and credential-change flows must drop a decoded copy without taking
 * a dependency on the 11k-line service; they only need these two effects.
 */
internal interface KdbxProcessCachePort {
    fun invalidate(databaseId: Long)
    fun clearActiveDatabase(databaseId: Long)
}

internal object KdbxProcessCaches : KdbxProcessCachePort {
    override fun invalidate(databaseId: Long) {
        KeePassKdbxService.invalidateProcessCache(databaseId)
    }

    override fun clearActiveDatabase(databaseId: Long) {
        KeePassKdbxService.clearActiveDatabase(databaseId)
    }
}
