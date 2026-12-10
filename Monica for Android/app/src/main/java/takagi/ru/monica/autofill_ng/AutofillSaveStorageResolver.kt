package takagi.ru.monica.autofill_ng

import takagi.ru.monica.data.AppSettings
import takagi.ru.monica.data.BusinessStoragePolicy
import takagi.ru.monica.data.BusinessStorageRequest
import takagi.ru.monica.data.BusinessStorageTargetResolution
import takagi.ru.monica.data.BusinessStorageTargetResolver
import takagi.ru.monica.data.FeatureFlags
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.data.LocalMdbxDatabase
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.model.StorageTarget
import takagi.ru.monica.data.toBusinessStorageCatalog
import java.util.Locale

private const val SAVED_FILTER_MDBX_DATABASE = "mdbx_database"
private const val SAVED_FILTER_MDBX_FOLDER = "mdbx_folder"

internal data class AutofillSaveInitialTarget(
    val keepassDatabaseId: Long? = null,
    val keepassGroupPath: String? = null,
    val mdbxDatabaseId: Long? = null,
    val mdbxFolderId: String? = null,
    val mdbxDatabasesFallback: List<LocalMdbxDatabase> = emptyList(),
    val keepassResolution: BusinessStorageTargetResolution? = null,
) {
    val isMdbx: Boolean get() = mdbxDatabaseId != null
    val isKeePass: Boolean get() = keepassDatabaseId != null

    fun diagnosticLabel(): String = when {
        keepassDatabaseId != null -> "keepass:$keepassDatabaseId:${keepassGroupPath.orEmpty()}"
        mdbxDatabaseId != null -> "mdbx:$mdbxDatabaseId:${mdbxFolderId.orEmpty()}"
        else -> "local"
    }
}

internal fun resolveAutofillSaveInitialTarget(
    settings: AppSettings,
    mdbxDatabases: List<LocalMdbxDatabase>,
    keepassDatabases: List<LocalKeePassDatabase> = emptyList(),
): AutofillSaveInitialTarget {
    val type = settings.lastPasswordCategoryFilterType.trim().lowercase(Locale.ROOT)

    // Resolve KeePass targets via BusinessStorageTargetResolver
    val activeKeePassFilterTarget = when (type) {
        "keepass_database", "keepass_database_starred", "keepass_database_uncategorized" ->
            settings.lastPasswordCategoryFilterPrimaryId?.let { StorageTarget.KeePass(it, null) }
        "keepass_group" ->
            settings.lastPasswordCategoryFilterPrimaryId?.let {
                StorageTarget.KeePass(it, settings.lastPasswordCategoryFilterText)
            }
        else -> null
    }

    val kpResolution = BusinessStorageTargetResolver.resolve(
        BusinessStorageRequest.create(
            activeFilterTarget = activeKeePassFilterTarget,
            catalog = keepassDatabases.toBusinessStorageCatalog(),
        )
    )

    if (kpResolution is BusinessStorageTargetResolution.Ready) {
        return AutofillSaveInitialTarget(
            keepassDatabaseId = kpResolution.target.databaseId,
            keepassGroupPath = kpResolution.target.groupPath,
            mdbxDatabasesFallback = mdbxDatabases,
            keepassResolution = kpResolution,
        )
    }

    if (FeatureFlags.ENABLE_MDBX) {
        val databaseId = when (type) {
            SAVED_FILTER_MDBX_DATABASE -> settings.lastPasswordCategoryFilterPrimaryId
            SAVED_FILTER_MDBX_FOLDER -> {
                settings.lastPasswordCategoryFilterPrimaryId
                    ?: settings.lastPasswordCategoryFilterSecondaryId
            }
            else -> null
        }

        if (databaseId != null && mdbxDatabases.any { it.id == databaseId }) {
            val folderId = if (type == SAVED_FILTER_MDBX_FOLDER) {
                settings.lastPasswordCategoryFilterText?.takeIf { it.isNotBlank() }
            } else {
                null
            }

            return AutofillSaveInitialTarget(
                mdbxDatabaseId = databaseId,
                mdbxFolderId = folderId,
                mdbxDatabasesFallback = mdbxDatabases,
                keepassResolution = kpResolution,
            )
        }
    }

    return AutofillSaveInitialTarget(
        mdbxDatabasesFallback = mdbxDatabases,
        keepassResolution = kpResolution,
    )
}

internal fun PasswordEntry.withAutofillSaveInitialTarget(
    target: AutofillSaveInitialTarget
): PasswordEntry {
    if (target.isKeePass) {
        return copy(
            categoryId = null,
            keepassDatabaseId = target.keepassDatabaseId,
            keepassGroupPath = target.keepassGroupPath,
            keepassEntryUuid = null,
            keepassGroupUuid = null,
            mdbxDatabaseId = null,
            mdbxFolderId = null,
            bitwardenVaultId = null,
            bitwardenCipherId = null,
            bitwardenFolderId = null,
            bitwardenRevisionDate = null,
            bitwardenLocalModified = false,
        )
    }
    val databaseId = target.mdbxDatabaseId ?: return this
    return copy(
        categoryId = null,
        keepassDatabaseId = null,
        keepassGroupPath = null,
        keepassEntryUuid = null,
        keepassGroupUuid = null,
        mdbxDatabaseId = databaseId,
        mdbxFolderId = target.mdbxFolderId,
        bitwardenVaultId = null,
        bitwardenCipherId = null,
        bitwardenFolderId = null,
        bitwardenRevisionDate = null,
        bitwardenLocalModified = false,
    )
}
