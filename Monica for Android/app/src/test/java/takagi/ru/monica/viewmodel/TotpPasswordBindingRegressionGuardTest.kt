package takagi.ru.monica.viewmodel

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TotpPasswordBindingRegressionGuardTest {

    @Test
    fun passwordEditorAwaitsBindingAndPreservesNativeOtpEditorIdentity() {
        val addPasswordSource = projectFile(
            "app/src/main/java/takagi/ru/monica/ui/screens/AddEditPasswordScreen.kt"
        ).readText()
        val totpViewModelSource = projectFile(
            "app/src/main/java/takagi/ru/monica/viewmodel/TotpViewModel.kt"
        ).readText()
        val mainActivitySource = projectFile(
            "app/src/main/java/takagi/ru/monica/MainActivity.kt"
        ).readText()
        val screensSource = projectFile(
            "app/src/main/java/takagi/ru/monica/navigation/Screens.kt"
        ).readText()
        val saveTotpSection = addPasswordSource
            .substringAfter("// Save TOTP if authenticatorKey is provided")
            .substringBefore("} else if (currentAuthKey.isEmpty()")
        val savePasswordBoundTotpBody = totpViewModelSource
            .substringAfter("fun savePasswordBoundTotp(")
            .substringBefore("/**\n     * 根据ID获取TOTP项目")
        val addEditTotpRouteBody = mainActivitySource
            .substringAfter("route = Screen.AddEditTotp.route")
            .substringBefore("route = Screen.WalletAdd.route")

        assertTrue(
            "Password editor must save authenticator data through the bound TOTP path.",
            saveTotpSection.contains("totpViewModel.savePasswordBoundTotpsAwait(") &&
                saveTotpSection.contains("passwordIds = savedPasswordIds.ifEmpty { listOf(firstPasswordId) }") &&
                saveTotpSection.contains("totpData = totpData")
        )
        assertTrue(
            "The bound TOTP path must update the selected persisted item first, then fall back to an existing binding.",
            savePasswordBoundTotpBody.contains("repository.getItemsByType(ItemType.TOTP).first()") &&
                savePasswordBoundTotpBody.contains("val activeStoredItems = existingStoredTotps.mapNotNull") &&
                savePasswordBoundTotpBody.contains("data.boundPasswordId == passwordId") &&
                savePasswordBoundTotpBody.contains("val preferredItem = selectedSourceItem") &&
                savePasswordBoundTotpBody.contains("preferredTotpId != null && item.id == preferredTotpId") &&
                savePasswordBoundTotpBody.contains("id = preferredItem?.first?.id")
        )
        assertTrue(
            "Local bindings must retain their existing standalone persistence path.",
            savePasswordBoundTotpBody.contains("title = metadataSource?.first?.title ?: title") &&
                savePasswordBoundTotpBody.contains("notes = metadataSource?.first?.notes ?: notes") &&
                savePasswordBoundTotpBody.contains("isFavorite = metadataSource?.first?.isFavorite ?: isFavorite")
        )
        assertTrue(
            "A selected persisted authenticator must keep its storage source while only the binding metadata changes.",
            savePasswordBoundTotpBody.contains("val preserveSelectedSourceStorage") &&
                savePasswordBoundTotpBody.contains("followBoundPasswordStorage = !preserveSelectedSourceStorage")
        )
        assertTrue(
            "KeePass OTP belongs to its login; binding must consolidate the source and may return without creating another native entry.",
            savePasswordBoundTotpBody.contains("if (boundPassword?.keepassDatabaseId != null)") &&
                savePasswordBoundTotpBody.contains("consolidateBoundSource(boundPassword, source.first")
        )
        assertTrue(
            "New authenticator navigation must use a non-negative sentinel so negative virtual ids remain editable.",
            screensSource.contains("\"add_edit_totp/0\"") &&
                !screensSource.contains("\"add_edit_totp/-1\"")
        )
        assertTrue(
            "Compact authenticator editing must hydrate negative virtual password-derived TOTP items instead of opening an empty add form.",
            addEditTotpRouteBody.contains("LaunchedEffect(totpId)") &&
                addEditTotpRouteBody.contains("totpId < 0 -> totpViewModel.getTotpItemById(totpId)") &&
                addEditTotpRouteBody.contains("totpId = if (resolvedTotpId != 0L) resolvedTotpId else null")
        )
    }

    @Test
    fun saveTotpAcrossTargetsUpdatesMetadataAndOtpTogetherThroughKeePassExecutor() {
        val totpViewModelSource = projectFile(
            "app/src/main/java/takagi/ru/monica/viewmodel/TotpViewModel.kt"
        ).readText()
        val virtualSaveBody = totpViewModelSource
            .substringAfter("boundPasswordId == passwordId -> {")
            .substringBefore("boundPasswordId == null -> {")

        assertTrue(
            "Virtual bound item save must construct the updated entry containing the newly encoded authenticatorKey.",
            virtualSaveBody.contains("val payload = TotpDataResolver.toBitwardenPayload(targetTitle, totpData)") &&
                virtualSaveBody.contains("val storedAuthenticatorKey = encodeStoredSensitiveValueForNewWrite(payload)") &&
                virtualSaveBody.contains("authenticatorKey = storedAuthenticatorKey")
        )
        assertTrue(
            "Virtual bound item save must persist both metadata and OTP changes through KeePassPasswordUpdateExecutor for KeePass targets.",
            virtualSaveBody.contains("if (password.keepassDatabaseId != null)") &&
                virtualSaveBody.contains("keepassPasswordUpdateExecutor.syncUpdatedEntry(") &&
                virtualSaveBody.contains("existingEntry = password") &&
                virtualSaveBody.contains("updatedEntry = updatedEntry") &&
                virtualSaveBody.contains("otpIntent = KeePassOtpMutationIntent.Replace(totpData)") &&
                virtualSaveBody.contains("passwordRepository.updatePasswordEntry(updatedEntry)")
        )
        assertFalse(
            "Virtual bound item save must not overwrite the new key with a stale password snapshot.",
            virtualSaveBody.contains("updatePasswordAuthenticatorKeyForStorage(")
        )
    }

    private fun projectFile(path: String): File {
        var dir = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            dir.parentFile != null &&
            !File(dir, "settings.gradle").exists() &&
            !File(dir, "settings.gradle.kts").exists()
        ) {
            dir = dir.parentFile!!.canonicalFile
        }
        return File(dir, path)
    }
}
