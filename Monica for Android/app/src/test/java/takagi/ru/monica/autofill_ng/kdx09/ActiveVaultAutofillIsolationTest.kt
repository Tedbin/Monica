package takagi.ru.monica.autofill_ng.kdx09

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveVaultAutofillIsolationTest {

    private val productionFiles = listOf(
        "app/src/main/java/takagi/ru/monica/autofill_ng/MonicaAutofillServiceNg.kt",
        "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillPickerActivity.kt",
        "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillUnlockActivity.kt",
        "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillAuthenticationActivity.kt",
        "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillSaveTransparentActivity.kt",
        "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillSecretResolver.kt",
        "app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillSessionManager.kt",
        "app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillSaveCoordinator.kt",
        "app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillResponseBuilder.kt",
        "app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillMatcher.kt",
        "app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillModels.kt",
    )

    @Test
    fun autofillDoesNotReadRoomBusinessEntries() {
        productionFiles.forEach { path ->
            val source = projectFile(path).readText()
            assertFalse("$path must not query Room password entries", source.contains("getAllPasswordEntries"))
            assertFalse("$path must not build a PasswordRepository", source.contains("PasswordRepository"))
            assertFalse("$path must not open PasswordDatabase", source.contains("PasswordDatabase"))
            assertFalse("$path must not use the legacy projection", source.contains("getPasswordEntryById"))
            // The shared resolver keeps an upstream compatibility helper for native
            // projections; the active-vault paths above must never read PasswordEntry.
            if (!path.endsWith("AutofillSecretResolver.kt")) {
                assertFalse("$path must not read PasswordEntry", Regex("\\bPasswordEntry\\b").containsMatchIn(source))
            }
        }
    }

    @Test
    fun sensitiveValuesStayOutOfIntentsSavedStateAndLogs() {
        val service = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/MonicaAutofillServiceNg.kt"
        ).readText()
        val save = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillSaveTransparentActivity.kt"
        ).readText()
        val auth = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillAuthenticationActivity.kt"
        ).readText()

        assertFalse(service.contains("putExtra(AutofillSaveTransparentActivity.EXTRA_PASSWORD"))
        assertFalse(service.contains("proposal.password"))
        assertTrue(save.contains("EXTRA_REQUEST_TOKEN"))
        assertFalse(save.contains("EXTRA_PASSWORD"))
        assertFalse(save.contains("rememberSaveable"))
        assertFalse(auth.contains("EXTRA_PASSWORD_VALUE"))
        assertFalse(auth.contains("EXTRA_USERNAME_VALUE"))

        val requestCore = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillSessionManager.kt"
        ).readText()
        assertFalse(requestCore.contains("putExtra"))
        assertFalse(requestCore.contains("SavedState"))
        assertFalse(requestCore.contains("SharedPreferences"))
        assertFalse(requestCore.contains("DataStore"))
        assertFalse(requestCore.contains("android.util.Log"))
    }

    @Test
    fun candidateModelHasNoSecretFields() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillModels.kt"
        ).readText()
        val candidate = source.substringAfter("data class ActiveVaultAutofillCandidate(")
            .substringBefore(")")
        assertFalse(candidate.contains("val password", ignoreCase = true))
        assertFalse(candidate.contains("val otp", ignoreCase = true))
        assertFalse(candidate.contains("val card", ignoreCase = true))
        assertFalse(candidate.contains("val cvv", ignoreCase = true))
        assertFalse(candidate.contains("val secret", ignoreCase = true))
        assertTrue(candidate.contains("userNameHint"))
        assertTrue(candidate.contains("typeLabel"))
        assertTrue(candidate.contains("availability"))
    }

    @Test
    fun blockedFieldAndSaveSourcePoliciesRemainWired() {
        val service = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/MonicaAutofillServiceNg.kt"
        ).readText()
        val saveFactory = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillSaveProposalFactory.kt"
        ).readText()

        assertTrue(service.contains("autofillPreferences.isFieldSignatureBlocked(fieldSignatureKey)"))
        assertTrue(service.contains("blockedAutofillResponse(fillableTargets.map { it.id })"))
        assertTrue(saveFactory.contains("preferences.isInBlacklist(packageName)"))
        assertTrue(saveFactory.contains("preferences.isSaveBlocked(packageName = packageName, webDomain = website)"))
    }

    @Test
    fun requestAndSavePathsUseTheAutofillPurposeAndKdbxIdentityOnly() {
        val manager = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillSessionManager.kt"
        ).readText()
        val save = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillSaveCoordinator.kt"
        ).readText()
        assertTrue(manager.contains("ActiveVaultPurpose.AUTOFILL"))
        assertTrue(manager.contains("ActiveVaultContentId.parse"))
        assertTrue(manager.contains("parsed.subKey != null"))
        assertTrue(save.contains("ActiveVaultPasswordDraft"))
        assertTrue(save.contains("current.readOnly"))
        assertTrue(save.contains("requestLease"))

        productionFiles.forEach { path ->
            val source = projectFile(path).readText()
            assertFalse("$path must not touch global feature flags", source.contains("FeatureFlags"))
            assertFalse("$path must not add persistence", source.contains("PasswordHistory"))
        }
    }

    private fun projectFile(relativePath: String): File {
        val candidates = mutableListOf<File>()
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            candidates += File(dir, relativePath)
            dir = dir.parentFile
        }
        return candidates.firstOrNull { it.isFile }
            ?: error("Unable to find project file: $relativePath")
    }
}
