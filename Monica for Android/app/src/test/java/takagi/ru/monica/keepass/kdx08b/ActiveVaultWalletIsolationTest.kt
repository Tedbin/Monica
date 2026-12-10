package takagi.ru.monica.keepass.kdx08b

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source and data-isolation guards for the KDX-08-B wallet slice.
 *
 * They fail if a future edit reconnects the active-vault wallet path to Room,
 * a legacy projection, logging, saved state or the disabled password-bound
 * notes capability.
 */
class ActiveVaultWalletIsolationTest {
    private val productionSources = listOf(
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentFields.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultWalletProjection.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadViewModel.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentPane.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadModel.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultEmbeddedContentReader.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordReadViewModel.kt",
        "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordPane.kt",
    )

    @Test
    fun walletSourcesHaveNoRoomOrLegacyProjectionDependency() {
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
                assertFalse("$path must not reference $forbidden", source.contains(forbidden))
            }
        }
    }

    @Test
    fun walletSourcesNeverLogSecretMaterialOrPersistEditorState() {
        productionSources.forEach { path ->
            val source = projectFile(path).readText()
            assertFalse(
                "$path must not log",
                source.contains("Log.d(") || source.contains("Log.e(") ||
                    source.contains("Log.i(") || source.contains("Log.w("),
            )
            assertFalse("$path must not print", source.contains("println("))
            assertFalse("$path must not use printStackTrace", source.contains("printStackTrace"))
            assertFalse("$path must not use SavedStateHandle", source.contains("SavedStateHandle"))
            assertFalse("$path must not use rememberSaveable", source.contains("rememberSaveable"))
        }
    }

    @Test
    fun walletSliceDoesNotRestorePasswordBoundNotesOrTouchFeatureFlags() {
        productionSources.forEach { path ->
            val source = projectFile(path).readText()
            assertFalse(source.contains("ENABLE_PASSWORD_BOUND_NOTES"))
            assertFalse(source.contains("boundNoteId"))
            assertFalse(source.contains("FeatureFlags"))
        }
    }

    @Test
    fun walletSurfacesShareOneViewModelAndExposeTabSwitching() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/ui/SimpleMainScreen.kt",
        ).readText()
        assertTrue(source.contains("key = \"active_vault_content_wallet\""))
        assertTrue(source.contains("key = \"active_vault_content_otp\""))
        assertTrue(source.contains("key = \"active_vault_content_note\""))
        assertTrue(source.contains("ActiveVaultWalletPane"))
        val viewModel = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadViewModel.kt",
        ).readText()
        assertTrue(viewModel.contains("fun selectSurface("))
        assertTrue(viewModel.contains("_rows.value = emptyList()"))
    }

    @Test
    fun walletProductionSliceContainsNoParallelWriter() {
        productionSources.forEach { path ->
            val source = projectFile(path).readText()
            assertFalse(
                "$path must not open a parallel writer",
                source.contains("executeWriteSession") ||
                    source.contains("KdbxWriteTransaction") ||
                    source.contains("KeePassKdbxService("),
            )
        }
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
