package takagi.ru.monica.keepass.kdx08a

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.ActiveVaultWritableKind

/**
 * Source and data-isolation guards for the KDX-08-A slice.
 *
 * These checks complement the behavioural tests: they fail if a future edit
 * reintroduces a Room/legacy projection into the active-vault OTP/note path,
 * writes OTP secrets or note bodies to logs, or starts persisting editor state.
 */
class ActiveVaultContentIsolationTest {
    private val productionSources = listOf(
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentFields.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultOtpProjection.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadViewModel.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentPane.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadModel.kt",
    )

    @Test
    fun contentReadAndWriteSourcesHaveNoRoomOrLegacyProjectionDependency() {
        productionSources.forEach { path ->
            val source = projectFile(path).readText()
            listOf(
                "PasswordDatabase",
                "PasswordEntryDao",
                "SecureItemDao",
                "LocalKeePassDatabaseDao",
                "DataStore",
                "SharedPreferences",
                "ContentResolver",
                "insertPasswordEntry",
                "updatePasswordEntry",
                "insertSecureItem",
                "updateSecureItem",
            ).forEach { forbidden ->
                assertFalse(
                    "$path must not reference $forbidden",
                    source.contains(forbidden),
                )
            }
        }
    }

    @Test
    fun contentSourcesNeverLogSecretMaterialOrPersistEditorState() {
        productionSources.forEach { path ->
            val source = projectFile(path).readText()
            assertFalse("$path must not log", source.contains("Log.d(") || source.contains("Log.e(") ||
                source.contains("Log.i(") || source.contains("Log.w("))
            assertFalse("$path must not print", source.contains("println("))
            assertFalse("$path must not use printStackTrace", source.contains("printStackTrace"))
            assertFalse("$path must not use SavedStateHandle", source.contains("SavedStateHandle"))
            assertFalse("$path must not use rememberSaveable", source.contains("rememberSaveable"))
        }
    }

    @Test
    fun contentSliceDoesNotRestorePasswordBoundNotesOrTouchFeatureFlags() {
        productionSources.forEach { path ->
            val source = projectFile(path).readText()
            assertFalse(source.contains("ENABLE_PASSWORD_BOUND_NOTES"))
            assertFalse(source.contains("boundNoteId"))
            assertFalse(source.contains("FeatureFlags"))
        }
    }

    @Test
    fun otpAndNoteSurfacesOwnDistinctViewModels() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/ui/SimpleMainScreen.kt",
        ).readText()
        assertTrue(source.contains("key = \"active_vault_content_otp\""))
        assertTrue(source.contains("key = \"active_vault_content_note\""))
    }

    @Test
    fun draftKindDefaultsToPasswordForExistingCallers() {
        val draft = ActiveVaultPasswordDraft(title = "KDX08A_DEFAULT_KIND")
        assertTrue(draft.kind == ActiveVaultWritableKind.PASSWORD)
        assertTrue(draft.otp == null)
    }

    private fun projectFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Unable to find project file: $relativePath")
    }
}
