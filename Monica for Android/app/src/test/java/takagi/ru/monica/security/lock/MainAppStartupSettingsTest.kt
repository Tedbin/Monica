package takagi.ru.monica.security.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.AppSettings

class MainAppStartupSettingsTest {

    @Test
    fun `failed settings read keeps the configured timeout and never enables bypass`() {
        var appliedTimeout: Int? = null
        var bypassAttempts = 0

        val resolved = MainAppStartupSettings.apply(
            settings = null,
            currentAutoLockMinutes = 0,
            updateAutoLockTimeout = { appliedTimeout = it },
            enableDeveloperBypass = { bypassAttempts += 1 },
        )

        assertEquals(null, appliedTimeout)
        assertEquals(0, bypassAttempts)
        assertEquals(0, resolved.autoLockMinutes)
        assertFalse(resolved.disablePasswordVerification)
        assertFalse(resolved.persisted)
    }

    @Test
    fun `successful settings read applies the persisted timeout and bypass`() {
        var appliedTimeout: Int? = null
        var bypassAttempts = 0

        val resolved = MainAppStartupSettings.apply(
            settings = AppSettings(autoLockMinutes = 0, disablePasswordVerification = true),
            currentAutoLockMinutes = 5,
            updateAutoLockTimeout = { appliedTimeout = it },
            enableDeveloperBypass = { bypassAttempts += 1 },
        )

        assertEquals(0, appliedTimeout)
        assertEquals(1, bypassAttempts)
        assertEquals(0, resolved.autoLockMinutes)
        assertTrue(resolved.disablePasswordVerification)
        assertTrue(resolved.persisted)
    }

    @Test
    fun `successful settings read without bypass leaves the bypass untouched`() {
        var bypassAttempts = 0

        MainAppStartupSettings.apply(
            settings = AppSettings(autoLockMinutes = 1),
            currentAutoLockMinutes = 5,
            updateAutoLockTimeout = {},
            enableDeveloperBypass = { bypassAttempts += 1 },
        )

        assertEquals(0, bypassAttempts)
    }
}
