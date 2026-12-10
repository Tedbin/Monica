package takagi.ru.monica.sync

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import takagi.ru.monica.data.FeatureFlags
import takagi.ru.monica.lansync.LanSyncException
import takagi.ru.monica.lansync.RustLanSync
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class RustLanSyncGuardTest {

    @Test
    fun nearbySyncFeatureFlagIsDisabled() {
        assertFalse(FeatureFlags.ENABLE_NEARBY_SYNC)
    }

    @Test
    fun invokingRequestThrowsWithoutEvaluatingNativeLibrary() {
        assertFalse(FeatureFlags.ENABLE_NEARBY_SYNC)

        val exception = assertThrows(LanSyncException::class.java) {
            RustLanSync.request(JSONObject().put("operation", "discover"))
        }
        assertEquals("nearby_sync_disabled", exception.code)
        assertEquals("discover", exception.operation)

        // Verify that available$delegate was not initialized when request() was rejected
        val delegateField = RustLanSync::class.java.getDeclaredField("available\$delegate")
        delegateField.isAccessible = true
        val lazyDelegate = delegateField.get(RustLanSync) as Lazy<*>
        assertFalse("Native library loader must remain uninitialized when nearby sync is disabled", lazyDelegate.isInitialized())
    }

    @Test
    fun rustLanSyncSourceContainsDisabledCheckBeforeNativeLoad() {
        val file = projectFile("src/main/java/takagi/ru/monica/lansync/RustLanSync.kt")
        val content = file.readText()
        val lazyBlock = content.substringAfter("private val available by lazy {")
            .substringBefore("}")
        assertTrue(
            "Lazy loader must check FeatureFlags.ENABLE_NEARBY_SYNC before loading native library",
            lazyBlock.contains("FeatureFlags.ENABLE_NEARBY_SYNC")
        )
    }

    private fun projectFile(relativePath: String): File {
        val fromModule = File(relativePath)
        if (fromModule.exists()) return fromModule
        val fromAndroidRoot = File("app", relativePath)
        if (fromAndroidRoot.exists()) return fromAndroidRoot
        return File("Monica for Android/app", relativePath)
    }
}
