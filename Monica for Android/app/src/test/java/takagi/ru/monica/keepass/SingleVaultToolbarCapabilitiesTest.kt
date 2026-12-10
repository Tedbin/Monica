package takagi.ru.monica.keepass

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.steam.data.SteamActiveVaultBridge
import takagi.ru.monica.ui.vaultv2.VaultOverviewUiCapabilities

class SingleVaultToolbarCapabilitiesTest {

    @Test
    fun defaultCapabilitiesPreserveLegacyBehavior() {
        val defaultCaps = VaultOverviewUiCapabilities()
        assertTrue(defaultCaps.showDatabaseScopePicker)
        assertTrue(defaultCaps.showDatabaseContentManager)
        assertTrue(defaultCaps.canScanFido)
    }

    @Test
    fun singleVaultCapabilitiesDisableCrossDatabasePickers() {
        val singleVaultCaps = VaultOverviewUiCapabilities(
            showDatabaseScopePicker = false,
            showDatabaseContentManager = false,
            canScanFido = false,
        )
        assertFalse(singleVaultCaps.showDatabaseScopePicker)
        assertFalse(singleVaultCaps.showDatabaseContentManager)
        assertFalse(singleVaultCaps.canScanFido)
    }

    @Test
    fun singleVaultModeIsConsistentWithFeatureFlag() {
        val isSingleVault = SteamActiveVaultBridge.isSingleVaultMode()
        assertTrue(isSingleVault)
    }
}
