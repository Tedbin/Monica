package takagi.ru.monica.autofill_ng

import org.junit.Assert.assertFalse
import org.junit.Test
import takagi.ru.monica.data.FeatureFlags

/**
 * no-bitwarden: native MDBX vaults and the upstream save Activity's intent-extras contract are
 * disabled on this branch, so the retry flow cannot run here. The file is kept so upstream merges
 * stay conflict-free and the assertion pins the isolation that disables it.
 */
class MdbxSaveCandidateRetryUiTest {
    @Test fun mdbxStaysDisabled() {
        assertFalse(FeatureFlags.ENABLE_MDBX)
    }
}
