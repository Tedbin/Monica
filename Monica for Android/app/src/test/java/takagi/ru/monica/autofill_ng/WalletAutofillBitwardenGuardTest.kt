package takagi.ru.monica.autofill_ng

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.FeatureFlags
import takagi.ru.monica.data.WalletPasswordRow

class WalletAutofillBitwardenGuardTest {

    @Test
    fun featureFlagDisablesBitwardenOnNoBitwardenBranch() {
        assertFalse(
            "ENABLE_BITWARDEN must remain false on no-bitwarden branch per AGENTS.md",
            FeatureFlags.ENABLE_BITWARDEN
        )
    }

    @Test
    fun walletAutofillRepositoryExcludesBitwardenOwnedRows() {
        val file = projectFile("app/src/main/java/takagi/ru/monica/autofill_ng/WalletAutofillRepository.kt")
        val content = file.readText()

        assertTrue(
            "WalletAutofillRepository must check ENABLE_BITWARDEN and bitwardenVaultId to exclude Bitwarden wallet entries per AGENTS.md:55",
            content.contains("(!FeatureFlags.ENABLE_BITWARDEN && owner.bitwardenVaultId != null)")
        )
        assertTrue(
            "WalletAutofillRepository.resolveCurrent must guard against Bitwarden entries when ENABLE_BITWARDEN is false",
            content.contains("(FeatureFlags.ENABLE_BITWARDEN || it.bitwardenVaultId == null)")
        )
    }

    private fun projectFile(relativePath: String): File {
        var directory = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            directory.parentFile != null &&
            !File(directory, "settings.gradle").exists() &&
            !File(directory, "settings.gradle.kts").exists()
        ) {
            directory = directory.parentFile!!
        }
        return File(directory, relativePath)
    }
}
