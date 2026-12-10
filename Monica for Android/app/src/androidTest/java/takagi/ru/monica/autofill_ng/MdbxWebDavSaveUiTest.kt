package takagi.ru.monica.autofill_ng

import org.junit.Assert.assertFalse
import org.junit.Test
import takagi.ru.monica.data.FeatureFlags

/**
 * no-bitwarden: native MDBX vaults, KeePass remote (WebDAV) sync and the upstream save Activity's
 * intent-extras contract are disabled on this branch, so the save flow cannot run here. The file is
 * kept so upstream merges stay conflict-free and the assertions pin the isolation behind that.
 */
class MdbxWebDavSaveUiTest {
    @Test fun nativeAndRemoteBackendsStayDisabled() {
        assertFalse(FeatureFlags.ENABLE_MDBX)
        assertFalse(FeatureFlags.ENABLE_KEEPASS_REMOTE_SYNC)
    }
}
