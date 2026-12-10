package takagi.ru.monica.autofill_ng

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.data.FeatureFlags

/**
 * no-bitwarden: the upstream candidate loader and its native MDBX/Bitwarden sources do not exist
 * on this branch, so `selectedBitwardenAndMdbxExcludeOtherVaultsBeforeRead` cannot run here.
 * The file is kept so upstream merges stay conflict-free and the assertions pin the isolation.
 */
class AutofillSaveScopeInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun persistedDefaultTracksChangesAndCustomRemainsIndependent() = runBlocking {
        val preferences = AutofillPreferences(context)
        val previous = preferences.saveCheckScope.first()
        val default = preferences.v2DefaultScope.first()
        try {
            preferences.setSaveCheckScope(AutofillSaveScope())
            preferences.setV2DefaultScope(AutofillScope.Bitwarden(2))
            assertEquals(setOf(AutofillScope.Bitwarden(2)), preferences.effectiveSaveCheckScopes.first())
            preferences.setV2DefaultScope(AutofillScope.KeePass(3))
            assertEquals(setOf(AutofillScope.KeePass(3)), preferences.effectiveSaveCheckScopes.first())
            val chosen = AutofillSaveScope(false, setOf("bitwarden:1", "mdbx:4", "future:5"))
            preferences.setSaveCheckScope(chosen)
            preferences.setV2DefaultScope(AutofillScope.All)
            assertEquals(chosen, AutofillPreferences(context).saveCheckScope.first())
            assertEquals(setOf(AutofillScope.Bitwarden(1), AutofillScope.Mdbx(4)), preferences.effectiveSaveCheckScopes.first())
            preferences.setSaveCheckScope(chosen.copy(followDefault = true))
            assertEquals(setOf(AutofillScope.All), preferences.effectiveSaveCheckScopes.first())
        } finally {
            preferences.setSaveCheckScope(previous)
            preferences.setV2DefaultScope(default)
        }
    }

    @Test fun scopedCandidateSourcesStayDisabledOnThisBranch() {
        assertFalse(FeatureFlags.ENABLE_BITWARDEN)
        assertFalse(FeatureFlags.ENABLE_MDBX)
    }
}
