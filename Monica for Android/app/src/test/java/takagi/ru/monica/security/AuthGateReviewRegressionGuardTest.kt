package takagi.ru.monica.security

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthGateReviewRegressionGuardTest {

    @Test
    fun passwordViewModelClearsBypassAndAuthenticationOnSessionLock() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/viewmodel/PasswordViewModel.kt"
        ).readText()

        val observeMethod = source.substringAfter("private fun observeSessionLockState()")
            .substringBefore("fun getBitwardenFolders")

        assertFalse(
            "observeSessionLockState must not preserve _isAuthenticated when bypass was active",
            observeMethod.contains("!isBypassActive")
        )
        assertTrue(
            "observeSessionLockState must clear isBypassActive on lock",
            observeMethod.contains("isBypassActive = false")
        )
        assertTrue(
            "observeSessionLockState must clear _isAuthenticated on lock",
            observeMethod.contains("_isAuthenticated.value = false")
        )
    }

    @Test
    fun mainAppLockPolicyAndStateDetectTemporaryKeyguardDenial() {
        val accessStateSource = projectFile(
            "app/src/main/java/takagi/ru/monica/security/lock/MainAppAccessState.kt"
        ).readText()

        assertTrue(
            "MainAppAccessState must have isTemporaryKeyguardDenial field",
            accessStateSource.contains("val isTemporaryKeyguardDenial: Boolean = false")
        )

        val policySource = projectFile(
            "app/src/main/java/takagi/ru/monica/security/lock/MainAppLockPolicy.kt"
        ).readText()

        assertTrue(
            "MainAppLockPolicy must check keyguard lock state",
            policySource.contains("isKeyguardLocked")
        )
        assertTrue(
            "MainAppLockPolicy must check session active and not expired before declaring temporary keyguard denial",
            policySource.contains("SessionManager.isUnlocked.value") &&
                policySource.contains("!SessionManager.isSessionExpired()")
        )
    }

    @Test
    fun mainActivityPreservesActiveSessionAcrossTemporaryKeyguardDenial() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/MainActivity.kt"
        ).readText()

        val gateBlock = source.substringAfter("Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME")
            .substringBefore("viewModel.refreshKeePassFromSourceForCurrentContext()")

        assertTrue(
            "MainActivity must check isTemporaryKeyguardDenial before revoking authenticated state",
            gateBlock.contains("if (accessState.isTemporaryKeyguardDenial)")
        )
        assertTrue(
            "MainActivity must return early across temporary keyguard denial to avoid logout",
            gateBlock.contains("return@LifecycleEventObserver")
        )
    }

    @Test
    fun backgroundAutoLockManagerNotifiedOnSessionUnlockAndSkipVerification() {
        val sessionManagerSource = projectFile(
            "app/src/main/java/takagi/ru/monica/security/SessionManager.kt"
        ).readText()

        val markUnlockedBlock = sessionManagerSource.substringAfter("fun markUnlocked()")
            .substringBefore("fun markLocked(")
        assertTrue(
            "SessionManager.markUnlocked must notify BackgroundAutoLockManager",
            markUnlockedBlock.contains("BackgroundAutoLockManager.onSessionUnlocked()")
        )

        val skipCheckBlock = sessionManagerSource.substringAfter("fun canSkipVerification(context: Context): Boolean")
            .substringBefore("fun refreshSession()")
        assertTrue(
            "SessionManager.canSkipVerification must notify BackgroundAutoLockManager when session is active",
            skipCheckBlock.contains("BackgroundAutoLockManager.onSessionUnlocked()")
        )

        val refreshSessionBlock = sessionManagerSource.substringAfter("fun refreshSession()")
            .substringBefore("fun flushPendingRefresh()")
        assertTrue(
            "SessionManager.refreshSession must notify BackgroundAutoLockManager",
            refreshSessionBlock.contains("BackgroundAutoLockManager.onSessionUnlocked()")
        )

        val autoLockManagerSource = projectFile(
            "app/src/main/java/takagi/ru/monica/security/BackgroundAutoLockManager.kt"
        ).readText()

        assertTrue(
            "BackgroundAutoLockManager must have onSessionUnlocked handler",
            autoLockManagerSource.contains("fun onSessionUnlocked()")
        )
        assertTrue(
            "BackgroundAutoLockManager must schedule lock when session unlocked in background",
            autoLockManagerSource.contains("if (!isAppInForeground)")
        )
    }

    private fun projectFile(relativePath: String): File {
        val candidates = mutableListOf<File>()
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            candidates += File(dir, relativePath)
            dir = dir.parentFile
        }

        return candidates.firstOrNull { it.isFile }
            ?: error("Unable to find project file: $relativePath from ${System.getProperty("user.dir")}")
    }
}
