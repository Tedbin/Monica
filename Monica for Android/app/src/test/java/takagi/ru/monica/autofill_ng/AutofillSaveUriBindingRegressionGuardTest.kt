package takagi.ru.monica.autofill_ng

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutofillSaveUriBindingRegressionGuardTest {

    @Test
    fun saveUriBindingMustSyncKeePassKdbx() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillPickerActivityV2.kt"
        ).readText()
        val saveUriBindingBlock = source
            .substringAfter("private fun saveUriBinding(password: PasswordEntry)")
            .substringBefore("private fun copyToClipboard")

        assertTrue(
            "saveUriBinding must initialize KeePassCompatibilityBridge",
            saveUriBindingBlock.contains("KeePassCompatibilityBridge")
        )
        assertTrue(
            "saveUriBinding must initialize KeePassPasswordUpdateExecutor",
            saveUriBindingBlock.contains("KeePassPasswordUpdateExecutor(keepassBridge)")
        )
        assertTrue(
            "saveUriBinding must invoke keepassUpdateExecutor.syncUpdatedEntry to persist to KeePass kdbx file",
            saveUriBindingBlock.contains("keepassUpdateExecutor.syncUpdatedEntry")
        )
    }

    @Test
    fun saveUriBindingMustExcludeKnownBrowsersFromAppPackageBinding() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillPickerActivityV2.kt"
        ).readText()
        val saveUriBindingBlock = source
            .substringAfter("private fun saveUriBinding(password: PasswordEntry)")
            .substringBefore("private fun copyToClipboard")

        assertTrue(
            "saveUriBinding must check isKnownBrowserPackage to avoid binding browsers like Firefox to appPackageName",
            saveUriBindingBlock.contains("AutofillRequestContextPolicy.isKnownBrowserPackage(packageToAdd)")
        )
        assertTrue(
            "saveUriBinding must not bind app package name when in web flow",
            saveUriBindingBlock.contains("!isWebFlow")
        )
    }

    @Test
    fun saveUriBindingMustSupportBitwardenAndMdbxAndTimeline() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillPickerActivityV2.kt"
        ).readText()
        val saveUriBindingBlock = source
            .substringAfter("private fun saveUriBinding(password: PasswordEntry)")
            .substringBefore("private fun copyToClipboard")

        assertTrue(
            "saveUriBinding must pass mdbxRepository to PasswordRepository",
            saveUriBindingBlock.contains("mdbxRepository = mdbxRepository")
        )
        assertTrue(
            "saveUriBinding must trigger BitwardenMutationSyncBridge for Bitwarden vaults",
            saveUriBindingBlock.contains("BitwardenMutationSyncBridge.requestLocalMutationSync")
        )
        assertTrue(
            "saveUriBinding must record changes to OperationLogger",
            saveUriBindingBlock.contains("OperationLogger.logUpdate")
        )
    }

    @Test
    fun browserPackagesAreRecognizedAsKnownBrowsers() {
        assertTrue(AutofillRequestContextPolicy.isKnownBrowserPackage("org.mozilla.firefox"))
        assertTrue(AutofillRequestContextPolicy.isKnownBrowserPackage("org.mozilla.firefox_beta"))
        assertTrue(AutofillRequestContextPolicy.isKnownBrowserPackage("com.android.chrome"))
        assertTrue(AutofillRequestContextPolicy.isKnownBrowserPackage("mark.via"))
        assertFalse(AutofillRequestContextPolicy.isKnownBrowserPackage("com.twitter.android"))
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
