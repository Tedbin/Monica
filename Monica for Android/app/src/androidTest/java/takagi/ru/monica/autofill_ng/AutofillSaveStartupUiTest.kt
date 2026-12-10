package takagi.ru.monica.autofill_ng

import org.junit.Assert.assertFalse
import org.junit.Test
import takagi.ru.monica.data.FeatureFlags

/**
 * no-bitwarden: the upstream startup flow drives the save Activity through intent extras and then
 * opens the password editor. This branch's save Activity only accepts an in-memory proposal token,
 * so that flow cannot run here. The file is kept so upstream merges stay conflict-free and the
 * assertions pin the isolation that disables the backends it depended on.
 */
class AutofillSaveStartupUiTest {
    @Test fun saveStartupBackendsStayDisabled() {
        assertFalse(FeatureFlags.ENABLE_MDBX)
        assertFalse(FeatureFlags.ENABLE_BITWARDEN)
    }
}
