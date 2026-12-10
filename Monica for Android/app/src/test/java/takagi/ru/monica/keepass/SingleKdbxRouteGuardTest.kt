package takagi.ru.monica.keepass

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.testing.readSourceText
import java.io.File

class SingleKdbxRouteGuardTest {

    private fun projectFile(path: String): File {
        val userDir = File(System.getProperty("user.dir") ?: ".")
        val candidate = File(userDir, path)
        if (candidate.exists()) return candidate
        val parent = userDir.parentFile
        if (parent != null) {
            val fromParent = File(parent, path)
            if (fromParent.exists()) return fromParent
        }
        return candidate
    }

    @Test
    fun obsoleteAppPasswordRoutesInMainActivityAreGuardedAndRedirected() {
        val mainActivity = projectFile("app/src/main/java/takagi/ru/monica/MainActivity.kt").readSourceText()

        // Screen.Login route is redirected to Screen.ActiveVaultStart
        assertTrue(mainActivity.contains("popUpTo(Screen.Login.route) { inclusive = true }"))
        assertTrue(mainActivity.contains("navController.navigate(Screen.ActiveVaultStart.route)"))

        // Screen.ForgotPassword route is redirected
        assertTrue(mainActivity.contains("popUpTo(Screen.ForgotPassword.route) { inclusive = true }"))

        // Screen.ResetPassword route is redirected
        assertTrue(mainActivity.contains("popUpTo(Screen.ResetPassword.route) { inclusive = true }"))

        // Screen.SecurityQuestionsSetup route is redirected
        assertTrue(mainActivity.contains("popUpTo(Screen.SecurityQuestionsSetup.route) { inclusive = true }"))
    }

    @Test
    fun activeVaultStartScreenDoesNotExposeDailyUseAppPasswordButton() {
        val startScreen = projectFile("app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartScreen.kt").readSourceText()

        // Daily onUseAppPassword button must be removed from the start surface
        assertFalse(startScreen.contains("Text(stringResource(R.string.kdx07_use_app_password))"))
        assertTrue(startScreen.contains("TAG_BIOMETRIC_UNLOCK"))
    }

    @Test
    fun settingsSearchCatalogDoesNotIndexObsoleteAppPasswordOrMultiVault() {
        val catalog = projectFile("app/src/main/java/takagi/ru/monica/ui/screens/SettingsSearchCatalog.kt").readSourceText()
        val settings = projectFile("app/src/main/java/takagi/ru/monica/ui/screens/Setting.kt").readSourceText()

        assertTrue(settings.contains("R.string.local_keepass_database"))
        assertTrue(settings.contains("R.string.kdx07_unlock_and_security"))
        assertTrue(catalog.contains("Setting.RESET_MASTER_PASSWORD,"))
        assertTrue(catalog.contains("Setting.SECURITY_QUESTIONS -> false"))
        assertTrue(catalog.contains("Setting.BITWARDEN_VAULT_REMARK,"))
    }

    @Test
    fun lockPolicyDeniesSessionRestoreWithoutActiveVaultSession() {
        val policy = projectFile("app/src/main/java/takagi/ru/monica/security/lock/MainAppLockPolicy.kt").readSourceText()

        assertTrue(policy.contains("ActiveVaultRuntime.hasActiveSession()"))
    }
}
