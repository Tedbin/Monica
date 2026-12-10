package takagi.ru.monica.autofill_ng

import org.junit.Assert.assertFalse
import org.junit.Test
import takagi.ru.monica.data.FeatureFlags

/**
 * no-bitwarden: Bitwarden vaults, sync and the upstream save Activity's intent-extras contract are
 * disabled on this branch, so the cross-process save flow cannot run here. The file is kept so
 * upstream merges stay conflict-free and the assertion pins the isolation that disables it.
 */
class BitwardenAutofillColdProcessTest {
    @Test fun bitwardenStaysDisabled() {
        assertFalse(FeatureFlags.ENABLE_BITWARDEN)
    }
}
