package takagi.ru.monica.security.lock

import takagi.ru.monica.data.AppSettings

/**
 * Startup policy for persisted settings.
 *
 * A failed settings read must not fall back to [AppSettings] defaults: applying
 * the default timeout would overwrite a value configured through another path,
 * and reading the default bypass flag would misrepresent user intent. Only a
 * successful read may change session state.
 */
object MainAppStartupSettings {

    data class Resolved(
        val autoLockMinutes: Int,
        val disablePasswordVerification: Boolean,
        val persisted: Boolean,
    )

    fun apply(
        settings: AppSettings?,
        currentAutoLockMinutes: Int,
        updateAutoLockTimeout: (Int) -> Unit,
        enableDeveloperBypass: (Int) -> Unit,
    ): Resolved {
        if (settings == null) {
            return Resolved(
                autoLockMinutes = currentAutoLockMinutes,
                disablePasswordVerification = false,
                persisted = false,
            )
        }
        updateAutoLockTimeout(settings.autoLockMinutes)
        if (settings.disablePasswordVerification) {
            enableDeveloperBypass(settings.autoLockMinutes)
        }
        return Resolved(
            autoLockMinutes = settings.autoLockMinutes,
            disablePasswordVerification = settings.disablePasswordVerification,
            persisted = true,
        )
    }
}
