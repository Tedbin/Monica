package takagi.ru.monica.data

import takagi.ru.monica.data.model.StorageTarget
import takagi.ru.monica.viewmodel.TotpCategoryFilter

/**
 * Translates the TOTP page filter vocabulary into the shared business storage request.
 * Selection, fallback and readiness policy stay in [BusinessStorageTargetResolver].
 */
object TotpStorageTargetResolver {
    fun activeFilterTarget(filter: TotpCategoryFilter?): StorageTarget.KeePass? {
        return when (filter) {
            is TotpCategoryFilter.KeePassGroupFilter -> StorageTarget.KeePass(filter.databaseId, filter.groupPath)
            is TotpCategoryFilter.KeePassDatabase -> StorageTarget.KeePass(filter.databaseId, null)
            is TotpCategoryFilter.KeePassDatabaseStarred -> StorageTarget.KeePass(filter.databaseId, null)
            is TotpCategoryFilter.KeePassDatabaseUncategorized -> StorageTarget.KeePass(filter.databaseId, null)
            else -> null
        }
    }
}
