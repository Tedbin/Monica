package takagi.ru.monica.ui.screens

import android.content.Context
import takagi.ru.monica.data.FeatureFlags

/** Automatically indexes every UI setting definition, with no page rendering or preference reads. */
internal fun settingsSearchEntries(context: Context, isPlusActivated: Boolean = false): List<SettingsSearchEntry> =
    Setting.entries.filter {
        !it.legacyOnly && (!it.plusOnly || isPlusActivated) && isSettingEnabledInBuild(it)
    }.map { setting ->
        SettingsSearchEntry(
            id = context.resources.getResourceEntryName(setting.titleRes),
            title = context.getString(setting.titleRes),
            summary = if (setting.summaryRes == 0) "" else context.getString(setting.summaryRes),
            path = setting.path.distinct().joinToString(" › ") { context.getString(it) },
            route = setting.route,
            focusTitleRes = setting.focusTitleRes,
            keywords = (listOf(setting.keywords) + setting.relatedText.map { context.getString(it) } +
                Setting.entries.filter { child ->
                    child != setting && !child.legacyOnly && setting.titleRes in child.path &&
                        (!child.plusOnly || isPlusActivated) && isSettingEnabledInBuild(child)
                }.flatMap { child ->
                    listOf(context.getString(child.titleRes),
                        if (child.summaryRes == 0) "" else context.getString(child.summaryRes))
                }).joinToString(" "),
        )
    }

private fun isSettingEnabledInBuild(setting: Setting): Boolean = when (setting) {
    Setting.SYNC_BACKUP_BITWARDEN_SYNC_TITLE,
    Setting.AUTOFILL_V2_DEFAULT_BITWARDEN_TITLE,
    Setting.DEVELOPER_BITWARDEN_FORENSICS_TOGGLE,
    Setting.DEVELOPER_BITWARDEN_FORENSICS_RAW_TOGGLE,
    Setting.DEVELOPER_BITWARDEN_FORENSICS_DIR,
    Setting.DEVELOPER_BITWARDEN_FORENSICS_CLEAR_DIR,
    Setting.BITWARDEN_BOTTOM_STATUS_BAR_TITLE,
    Setting.NAV_V2_SEND -> FeatureFlags.ENABLE_BITWARDEN

    Setting.MDBX_UI_MANAGER_ENTRY_TITLE,
    Setting.AUTOFILL_V2_DEFAULT_MDBX_TITLE,
    Setting.MDBX_FORMAT_TITLE -> FeatureFlags.ENABLE_MDBX

    Setting.LAN_TITLE,
    Setting.NEARBY_LOCAL,
    Setting.DEVICE_SYNC_CUSTOM,
    Setting.NEARBY_DATABASE,
    Setting.DEVICE_SYNC_AUTOMATIC,
    Setting.DEVICE_SYNC_DIRECTION,
    Setting.NEARBY_AUTO_FREQUENCY,
    Setting.DEVICE_SYNC_SHOW_QR,
    Setting.LAN_SCAN,
    Setting.DEVICE_SYNC_USE_LINK,
    Setting.NEARBY_DETAILS,
    Setting.NEARBY_PASSKEY_VIEW,
    Setting.NEARBY_PASSKEY_PROMPT,
    Setting.NEARBY_HOTSPOT_CREATE -> FeatureFlags.ENABLE_NEARBY_SYNC

    Setting.FOLDER_BACKUP,
    Setting.FOLDER_BACKUP_FOLDER,
    Setting.FOLDER_BACKUP_PASSWORD,
    Setting.FOLDER_BACKUP_AUTOMATIC,
    Setting.FOLDER_BACKUP_CHANGES,
    Setting.FOLDER_BACKUP_KEEP -> FeatureFlags.ENABLE_MONICA_LOCAL_STORAGE

    else -> true
}
