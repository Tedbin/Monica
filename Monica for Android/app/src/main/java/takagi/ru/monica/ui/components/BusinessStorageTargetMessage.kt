package takagi.ru.monica.ui.components

import android.content.Context
import takagi.ru.monica.R
import takagi.ru.monica.data.BusinessStorageTargetResolution
import takagi.ru.monica.data.BusinessStorageUnavailableReason

fun BusinessStorageTargetResolution.userMessage(context: Context): String = when (this) {
    is BusinessStorageTargetResolution.Ready -> ""
    BusinessStorageTargetResolution.NeedsDatabaseCreation,
    is BusinessStorageTargetResolution.NeedsDatabaseSelection -> context.getString(R.string.create_select_keepass_database)
    is BusinessStorageTargetResolution.Unavailable -> when (reason) {
        BusinessStorageUnavailableReason.MISSING_DATABASE,
        BusinessStorageUnavailableReason.NON_PRIMARY_DATABASE,
        BusinessStorageUnavailableReason.INVALID_TARGET,
        BusinessStorageUnavailableReason.NO_TARGET -> context.getString(R.string.create_select_keepass_database)

        BusinessStorageUnavailableReason.DISABLED_BACKEND -> context.getString(R.string.multi_storage_no_target)
        BusinessStorageUnavailableReason.READ_ONLY,
        BusinessStorageUnavailableReason.WRITE_UNAVAILABLE -> context.getString(R.string.keepass_operation_unavailable_title)
    }
    is BusinessStorageTargetResolution.NeedsUnlock -> context.getString(R.string.current_database_locked)
}
