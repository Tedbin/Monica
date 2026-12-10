package takagi.ru.monica.keepass.kdx04

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.R
import takagi.ru.monica.ime.ImeVaultLeaseClient
import takagi.ru.monica.ime.ImeVaultLeaseSnapshot
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.utils.AppLocaleStringResolver

/**
 * KDX-04-E-6: main-process death caused by the real Android lowmemorykiller.
 *
 * The test APK is built with
 * `-Pkdx04e5TargetProcesses=takagi.ru.monica:ime` so the runner lives in the
 * production IME process. After the vault is unlocked the main task is sent to
 * the background; the default five-minute auto-lock window keeps the session
 * and lease valid, while the system demotes the main process to the cached
 * score range. A test-only external memory pressure generator (not part of the
 * app) then drives lmkd until the system itself selects the main process.
 */
@RunWith(AndroidJUnit4::class)
class Kdx04e6RealLmkMainDeathDeviceTest {
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private val strings = AppLocaleStringResolver(targetContext)
    private val unlockTitle: String get() = strings.get(R.string.ime_unlock_title)
    private val unlockLabel: String get() = strings.get(R.string.unlock)
    private val automation: UiAutomation = instrumentation.getUiAutomation(
        UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES,
    )
    private lateinit var driver: Kdx04eUiDriver
    private lateinit var vault: Kdx04eRegisteredVault

    private var client: ImeVaultLeaseClient? = null
    private var unlockLatch: CountDownLatch = CountDownLatch(1)
    private var leaseLostLatch: CountDownLatch = CountDownLatch(1)
    private var failureCode: Int? = null

    @Before
    fun setUp() {
        assertFalse("runner must not run in the vault owner process", ActiveVaultRuntime.isVaultOwnerProcess)
        assertEquals(
            "runner is not in the real IME process",
            "${targetContext.packageName}:ime",
            android.app.Application.getProcessName(),
        )
        Log.d(
            TAG,
            "runner process=${android.app.Application.getProcessName()} " +
                "uid=${Process.myUid()} pid=${Process.myPid()}",
        )
        driver = Kdx04eUiDriver(instrumentation, automation)
        driver.shell("input keyevent KEYCODE_WAKEUP")
        driver.shell("wm dismiss-keyguard")
        vault = Kdx04eRegisteredVault.install(
            context = targetContext,
            assets = context.assets,
            fixture = "password.kdbx",
            name = VAULT_NAME,
        )
    }

    @After
    fun tearDown() {
        client?.let { current ->
            runCatching { instrumentation.runOnMainSync { current.release() } }
        }
        client = null
        runCatching { driver.shell("input keyevent KEYCODE_BACK") }
        runCatching { vault.restore(targetContext) }
    }

    @Test
    fun realLmkMainDeathLosesLeaseImmediatelyAndRestartDoesNotRestore() {
        val productionClient = createProductionClient()
        unlockWithProductionClient(productionClient)
        val snapshot = requireNotNull(productionClient.currentSnapshot())
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            snapshot.entries.map { it.title },
        )

        val mainPid = mainProcessPid()
        val imePid = Process.myPid()
        val memBefore = meminfo()

        // Backgrounding the main task keeps the default five-minute auto-lock
        // window open and lets the system demote the main process.
        driver.shell("input keyevent KEYCODE_HOME")
        SystemClock.sleep(2_000L)
        assertTrue(
            "backgrounding before memory pressure already lost the lease",
            productionClient.hasActiveLease(),
        )
        val mainAdj = oomScoreAdj(mainPid)
        val imeAdj = oomScoreAdj(imePid)
        Log.d(
            TAG,
            "KDX04E6_LMK_READY target=main main_pid=$mainPid ime_pid=$imePid " +
                "main_adj=$mainAdj ime_adj=$imeAdj " +
                "main_rss=${vmRss(mainPid)} ime_rss=${vmRss(imePid)} " +
                "mem_before=${memBefore.replace('\n', ';')}",
        )

        val started = SystemClock.elapsedRealtime()
        assertTrue(
            "the IME lease did not fail after the system killed the main process",
            leaseLostLatch.await(180L, TimeUnit.SECONDS),
        )
        val observed = SystemClock.elapsedRealtime()
        Log.d(TAG, "KDX04E6_LMK_KILL_OBSERVED loss_ms=${observed - started}")

        assertFalse(productionClient.hasActiveLease())
        assertNull(productionClient.currentSnapshot())
        assertNull(runBlocking { productionClient.detail(snapshot.entries.first().uuid) })
        assertNull(runBlocking { productionClient.remainingLeaseMillis() })

        assertTrue(
            "main process $mainPid was still alive after the lease loss",
            awaitCondition(15_000L) { mainPid !in mainProcessPids() },
        )
        val evidence = awaitLmkKillLine(TARGET_PROCESS, mainPid)
        Log.d(TAG, "KDX04E6_LMK_EVIDENCE $evidence")
        assertNotNull(
            "no lowmemorykiller line named $TARGET_PROCESS pid $mainPid",
            evidence,
        )
        assertTrue(
            "kill evidence was not produced by lmkd's min-watermark path: $evidence",
            evidence!!.contains("min watermark", ignoreCase = true),
        )
        Log.d(TAG, "KDX04E6_LMK_MEM_AFTER ${meminfo().replace('\n', ';')}")

        // Give the host watcher time to release the external pressure before
        // restarting the main process.
        SystemClock.sleep(8_000L)
        startMainProcess()
        assertFalse(
            "relaunching the main process restored the IME lease",
            productionClient.hasActiveLease(),
        )
        assertNull(productionClient.currentSnapshot())

        unlockLatch = CountDownLatch(1)
        instrumentation.runOnMainSync {
            productionClient.requestUnlock(
                databaseId = vault.id,
                databaseName = vault.name,
                panel = ActiveVaultPanel.PASSWORDS,
            )
        }
        assertNotNull(
            "a fresh request after LMK death did not require user presence",
            waitForUnlockUi(30_000L),
        )
        driver.shell("input keyevent KEYCODE_BACK")
        instrumentation.runOnMainSync { productionClient.release() }
    }

    private fun createProductionClient(): ImeVaultLeaseClient {
        unlockLatch = CountDownLatch(1)
        leaseLostLatch = CountDownLatch(1)
        failureCode = null
        val created = ImeVaultLeaseClient(
            context = targetContext,
            listener = object : ImeVaultLeaseClient.Listener {
                override fun onUnlocked(snapshot: ImeVaultLeaseSnapshot) {
                    Log.d(TAG, "client unlocked entries=${snapshot.entries.size}")
                    unlockLatch.countDown()
                }

                override fun onFailed(code: Int) {
                    Log.d(TAG, "client failed code=$code")
                    failureCode = code
                    unlockLatch.countDown()
                }

                override fun onLeaseLost() {
                    Log.d(TAG, "client lost lease")
                    leaseLostLatch.countDown()
                }
            },
        )
        client = created
        return created
    }

    private fun unlockWithProductionClient(productionClient: ImeVaultLeaseClient) {
        instrumentation.runOnMainSync {
            productionClient.requestUnlock(
                databaseId = vault.id,
                databaseName = vault.name,
                panel = ActiveVaultPanel.PASSWORDS,
            )
        }
        val deadline = SystemClock.elapsedRealtime() + 30_000L
        var unlockUi = waitForUnlockUi(2_000L)
        while (unlockUi == null && SystemClock.elapsedRealtime() < deadline) {
            if (unlockLatch.count == 0L && failureCode != null) {
                error("IME client failed before the unlock UI: code=$failureCode")
            }
            Thread.sleep(200L)
            unlockUi = waitForUnlockUi(2_000L)
        }
        requireNotNull(unlockUi) { "no unlock window; failure=$failureCode" }
        driveUnlockActivity()
        assertTrue(
            "IME client did not publish a lease",
            unlockLatch.await(30L, TimeUnit.SECONDS),
        )
        assertNull("IME client failed with code $failureCode", failureCode)
    }

    private fun driveUnlockActivity() {
        val (field, _) = requireNotNull(waitForUnlockUi(30_000L)) { "no unlock UI" }
        driver.tapNode(field)
        SystemClock.sleep(500L)
        driver.typeKeyText(PASSWORD)
        SystemClock.sleep(900L)
        val typedUi = waitForUnlockUi(5_000L) ?: run {
            if (driver.shell("dumpsys input_method").contains("mInputShown=true")) {
                driver.shell("input keyevent KEYCODE_BACK")
                SystemClock.sleep(500L)
            }
            waitForUnlockUi(10_000L)
        }
        val (typedField, button) = requireNotNull(typedUi) {
            "unlock UI lost its button after typing"
        }
        assertEquals(
            "the unlock field did not receive the full password",
            PASSWORD.length,
            typedField.text?.length,
        )
        driver.clickNode(button)
        assertTrue(
            "unlock Activity did not finish after the lease was minted",
            waitForUnlockTitleGone(30_000L),
        )
    }

    private fun waitForUnlockUi(timeoutMillis: Long): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo>? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            val root = runCatching { automation.rootInActiveWindow }.getOrNull()
            if (root != null && root.packageName?.toString() == targetContext.packageName) {
                val field = driver.findNodeWithin(root) {
                    it.isEditable || it.className?.toString()?.contains("EditText") == true
                }
                val button = driver.findNodeWithin(root) { it.text?.toString() == unlockLabel }
                val titled = driver.findNodeWithin(root) {
                    it.text?.toString()?.contains(unlockTitle) == true
                } != null
                if (titled && field != null && button != null) return field to button
            }
            Thread.sleep(100L)
        }
        return null
    }

    private fun waitForUnlockTitleGone(timeoutMillis: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            val root = runCatching { automation.rootInActiveWindow }.getOrNull()
            val stillVisible = root != null &&
                root.packageName?.toString() == targetContext.packageName &&
                driver.findNodeWithin(root) {
                    it.text?.toString()?.contains(unlockTitle) == true
                } != null
            if (!stillVisible) return true
            Thread.sleep(100L)
        }
        return false
    }

    private fun startMainProcess() {
        driver.shell("am start -n takagi.ru.monica/.MainActivity")
        assertTrue(
            "main process did not start",
            awaitCondition(20_000L) { mainProcessPids().isNotEmpty() },
        )
        Thread.sleep(1_000L)
    }

    private fun mainProcessPid(): Int =
        mainProcessPids().firstOrNull()
            ?: error("main process not found")

    private fun mainProcessPids(): List<Int> =
        driver.shell("pidof takagi.ru.monica")
            .trim()
            .split(Regex("\\s+"))
            .mapNotNull { it.toIntOrNull() }

    /** Collects the exact lmkd kill line for [processName] and [pid]. */
    private fun awaitLmkKillLine(processName: String, pid: Int): String? {
        val pattern = Regex("Kill '" + Regex.escape(processName) + "' \\($pid\\)")
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            val dump = driver.shell("logcat -d -b all -s lowmemorykiller")
            dump.lineSequence().firstOrNull { pattern.containsMatchIn(it) }?.let { return it.trim() }
            Thread.sleep(300L)
        }
        return null
    }

    private fun oomScoreAdj(pid: Int): String =
        driver.shell("cat /proc/$pid/oom_score_adj 2>/dev/null").trim()

    private fun vmRss(pid: Int): String =
        driver.shell("grep VmRSS /proc/$pid/status 2>/dev/null").trim()

    private fun meminfo(): String =
        driver.shell("cat /proc/meminfo | grep -E 'MemTotal|MemFree|MemAvailable|SwapFree'")

    private fun awaitCondition(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (runCatching(condition).getOrDefault(false)) return true
            Thread.sleep(100L)
        }
        return runCatching(condition).getOrDefault(false)
    }

    private companion object {
        const val TAG = "Kdx04e6LmkMain"
        const val TARGET_PROCESS = "takagi.ru.monica"
        const val PASSWORD = "kdx02-password-fixture"
        const val VAULT_NAME = "KDX04E6 LMK MAIN"
    }
}
