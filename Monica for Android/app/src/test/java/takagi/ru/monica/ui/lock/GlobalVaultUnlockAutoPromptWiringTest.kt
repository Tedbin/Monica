package takagi.ru.monica.ui.lock

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.testing.readSourceText

class GlobalVaultUnlockAutoPromptWiringTest {

    @Test
    fun overlayWaitsForFocusedWindowBeforeAutoPrompt() {
        val overlay = projectFile(
            "app/src/main/java/takagi/ru/monica/ui/lock/GlobalVaultUnlockOverlay.kt"
        ).readSourceText()

        assertTrue(
            "Automatic biometric prompts must wait for a focused host window.",
            overlay.contains("LocalWindowInfo.current") &&
                overlay.contains("windowInfo.isWindowFocused") &&
                overlay.contains("hasWindowFocus()") &&
                overlay.contains("withFrameNanos"),
        )
        assertTrue(
            "The overlay must invoke the auto-prompt callback after those guards.",
            overlay.contains("onAutoBiometricUnlock()"),
        )
        assertTrue(
            "Dialog content receives a themed wrapper context, so the host " +
                "activity must be resolved by unwrapping it.",
            overlay.contains("findHostFragmentActivity()") &&
                !overlay.contains("LocalContext.current as? FragmentActivity"),
        )
    }

    @Test
    fun mainActivityWiresTheAutomaticPromptThroughTheViewModel() {
        val activity = projectFile(
            "app/src/main/java/takagi/ru/monica/MainActivity.kt"
        ).readSourceText()

        assertTrue(
            "The blocking lock overlay must request an automatic biometric unlock.",
            activity.contains("onAutoBiometricUnlock =") &&
                activity.contains("auto = true"),
        )
    }

    @Test
    fun onlyTransientCancellationRearmsTheAutomaticPrompt() {
        val viewModel = projectFile(
            "app/src/main/java/takagi/ru/monica/ui/lock/GlobalVaultUnlockViewModel.kt"
        ).readSourceText()
        val onErrorBody = viewModel
            .substringAfter("onError = { errorMessage ->")
            .substringBefore("onCancel = {")
        val onCancelBody = viewModel
            .substringAfter("onCancel = {")
            .substringBefore("onTransientError = {")

        assertTrue(
            "The view model must own the one-shot auto-prompt budget.",
            viewModel.contains("shouldAutoPromptBiometric()") &&
                viewModel.contains("autoPromptGate.markPrompted") &&
                viewModel.contains("allowTransientRetry"),
        )
        assertFalse(
            "A real authentication error must keep the auto attempt consumed.",
            onErrorBody.contains("allowTransientRetry"),
        )
        assertFalse(
            "An explicit user cancellation must keep the auto attempt consumed.",
            onCancelBody.contains("allowTransientRetry"),
        )
    }

    private fun projectFile(relativePath: String): File {
        var directory = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            directory.parentFile != null &&
            !File(directory, "settings.gradle").exists() &&
            !File(directory, "settings.gradle.kts").exists()
        ) {
            directory = directory.parentFile!!.canonicalFile
        }
        return File(directory, relativePath)
    }
}
