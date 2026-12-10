package takagi.ru.monica.autofill_ng

import org.junit.Assert.assertFalse
import org.junit.Test
import takagi.ru.monica.data.FeatureFlags

/**
 * no-bitwarden: the upstream mixed-vault startup flow needs Bitwarden vaults, native MDBX vaults and
 * the save Activity's intent-extras contract, none of which exist on this branch. The file is kept
 * so upstream merges stay conflict-free and the assertions pin the isolation that disables them.
 */
class AutofillSaveMixedVaultStartupTest {
    @Test fun mixedVaultBackendsStayDisabled() {
        assertFalse(FeatureFlags.ENABLE_BITWARDEN)
        assertFalse(FeatureFlags.ENABLE_MDBX)
    }
}
