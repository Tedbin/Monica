package takagi.ru.monica.autofill_ng

import org.junit.Assert.assertFalse
import org.junit.Test
import takagi.ru.monica.data.FeatureFlags

/**
 * no-bitwarden: upstream's `loadAutofillSaveCandidates` loader and its native MDBX vaults are not
 * available on this branch, so the end-to-end scan measurements cannot run here. The file is kept
 * so upstream merges stay conflict-free and the assertions pin the isolation that disables them.
 */
class AutofillSaveLoadPerformanceTest {
    @Test fun candidateScanBackendsStayDisabled() {
        assertFalse(FeatureFlags.ENABLE_MDBX)
        assertFalse(FeatureFlags.ENABLE_BITWARDEN)
    }
}
