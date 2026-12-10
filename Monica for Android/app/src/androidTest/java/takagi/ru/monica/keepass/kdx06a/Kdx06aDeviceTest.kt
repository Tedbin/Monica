package takagi.ru.monica.keepass.kdx06a

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.R
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.VaultContentReads
import takagi.ru.monica.keepass.ActiveVaultHomeReadState
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.kdx04.Kdx04eRegisteredVault

/**
 * KDX-06-A device acceptance on the Debug-only read-only host.
 *
 * The fiction KDBX is opened through the same explicit-credential runtime entry
 * used by KDX-04. The test drives the production list/detail Compose surface and
 * verifies that metadata lists carry no secrets, detail reads only with a live
 * lease, and lock/source-revision changes clear the surface.
 */
@RunWith(AndroidJUnit4::class)
class Kdx06aDeviceTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val testContext = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private var vault: Kdx04eRegisteredVault? = null

    @Before
    fun setUp() {
        ActiveVaultRuntime.lock()
        VaultContentReads.active.resetForTesting()
        vault = Kdx04eRegisteredVault.install(
            context = targetContext,
            assets = testContext.assets,
            fixture = FIXTURE,
            name = VAULT_NAME,
        )
        val opened = VaultContentReads.active.openForHome(
            databaseId = vault!!.id,
            credential = ActiveVaultCredential.Password(FIXTURE_PASSWORD),
        )
        assertTrue("fixture vault did not open: $opened", opened is ActiveVaultOpenResult.Opened)
        assertTrue(VaultContentReads.active.state.value is ActiveVaultHomeReadState.Active)
    }

    @After
    fun tearDown() {
        VaultContentReads.active.resetForTesting()
        ActiveVaultRuntime.lock()
        vault?.restore(targetContext)
    }

    @Test
    fun listAndDetailReadMetadataThenFailClosedOnLockAndRevisionChange() {
        ActivityScenario.launch(Kdx06aHostActivity::class.java).use {
            waitForTag(TAG_LIST)

            assertTrue(textVisible(ALPHA))
            assertTrue(textVisible(BETA))
            val listDump = compose.onRoot(useUnmergedTree = true).printToString()
            assertFalse("list leaked the password", listDump.contains(ALPHA_SECRET))
            assertFalse("list leaked note content", listDump.contains(ALPHA_NOTE))
            saveText("list-semantics.txt", listDump)
            saveScreenshot("list.png")

            compose.onNode(hasText(ALPHA) and hasClickAction()).performClick()
            waitForTag(TAG_DETAIL)
            compose.onNodeWithTag(TAG_PASSWORD_VALUE).assertTextContains(MASK)
            compose.onNodeWithContentDescription(targetContext.getString(R.string.show)).performClick()
            compose.onNodeWithTag(TAG_PASSWORD_VALUE).assertTextContains(ALPHA_SECRET)
            val detailDump = compose.onRoot(useUnmergedTree = true).printToString()
            assertTrue(detailDump.contains(ALPHA_NOTE))
            saveText("detail-semantics.txt", detailDump)
            saveScreenshot("detail.png")

            compose.onNodeWithTag(TAG_BACK).performClick()
            waitForTag(TAG_LIST)

            // External source revision change must invalidate both list and detail.
            vault!!.file.appendBytes(byteArrayOf(0))
            waitForTag(TAG_LOCKED, timeoutMillis = 12_000L)
            assertFalse("locked surface still exposes the title", textVisible(ALPHA))
            assertFalse(
                "locked surface still exposes the secret",
                compose.onRoot(useUnmergedTree = true).printToString().contains(ALPHA_SECRET),
            )
            saveText(
                "revision-locked-semantics.txt",
                compose.onRoot(useUnmergedTree = true).printToString(),
            )
            saveScreenshot("revision-locked.png")

            // Restore the fixture and reopen through the explicit runtime entry,
            // then verify explicit lock clears the surface again.
            testContext.assets.open("kdx04/$FIXTURE").use { input ->
                vault!!.file.outputStream().use { output -> input.copyTo(output) }
            }
            val reopened = VaultContentReads.active.openForHome(
                databaseId = vault!!.id,
                credential = ActiveVaultCredential.Password(FIXTURE_PASSWORD),
            )
            assertTrue(reopened is ActiveVaultOpenResult.Opened)
            waitForTag(TAG_LIST, timeoutMillis = 15_000L)
            assertTrue(textVisible(ALPHA))

            ActiveVaultRuntime.lock()
            waitForTag(TAG_LOCKED, timeoutMillis = 12_000L)
            assertFalse(textVisible(ALPHA))
            saveText("lock-semantics.txt", compose.onRoot(useUnmergedTree = true).printToString())
            saveScreenshot("lock.png")
        }
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = 15_000L) {
        compose.waitUntil(timeoutMillis) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun textVisible(value: String): Boolean =
        compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()

    private fun saveText(name: String, value: String) {
        evidenceDir().resolve(name).writeText(value)
    }

    private fun saveScreenshot(name: String) {
        evidenceDir().resolve(name).outputStream().use { output ->
            compose.onRoot().captureToImage().asAndroidBitmap()
                .compress(Bitmap.CompressFormat.PNG, 100, output)
        }
    }

    private fun evidenceDir(): File =
        File(targetContext.getExternalFilesDir("kdx06a") ?: targetContext.filesDir, "kdx06a")
            .apply { mkdirs() }

    private companion object {
        const val FIXTURE = "password.kdbx"
        const val FIXTURE_PASSWORD = "kdx02-password-fixture"
        const val VAULT_NAME = "KDX06A device fixture"
        const val ALPHA = "KDX02_ACTIVE_ALPHA"
        const val BETA = "KDX02_ACTIVE_BETA"
        const val ALPHA_SECRET = "kdx02-entry-secret-alpha"
        const val ALPHA_NOTE = "KDX02_ACTIVE_NOTE_ALPHA"
        const val MASK = "••••••••"
        const val TAG_LIST = "kdx06a_active_list"
        const val TAG_DETAIL = "kdx06a_active_detail"
        const val TAG_PASSWORD_VALUE = "kdx06a_active_password_value"
        const val TAG_BACK = "kdx06a_active_back"
        const val TAG_LOCKED = "kdx06a_active_locked"
    }
}
