package takagi.ru.monica.keepass.kdx04

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.R
import takagi.ru.monica.ime.ImeVaultLeaseClient
import takagi.ru.monica.ime.ImeVaultLeaseSnapshot
import takagi.ru.monica.kdx04c.Kdx04cClientService
import takagi.ru.monica.keepass.ActiveVaultIpcProtocol
import takagi.ru.monica.keepass.ActiveVaultPanel
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.utils.AppLocaleStringResolver

/**
 * KDX-04-E-5 main-process death acceptance from inside the real `:ime`
 * process. The test APK is built with
 * `-Pkdx04e5TargetProcesses=takagi.ru.monica:ime` so SIGKILL to the main PID
 * leaves this process alive to observe the production client and IPC outcomes.
 */
@RunWith(AndroidJUnit4::class)
class Kdx04e5ImeProcessDeathDeviceTest {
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
    private val links = mutableListOf<Kdx04eClientLink>()

    @Before
    fun setUp() {
        assertFalse("runner must not run in the vault owner process", ActiveVaultRuntime.isVaultOwnerProcess)
        val processName = android.app.Application.getProcessName()
        assertEquals(
            "runner is not in the real IME process",
            "${targetContext.packageName}:ime",
            processName,
        )
        Log.d(
            TAG,
            "runner process=$processName uid=${Process.myUid()} pid=${Process.myPid()}",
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
        links.forEach { it.close() }
        links.clear()
        runCatching { driver.shell("input keyevent KEYCODE_BACK") }
        runCatching { vault.restore(targetContext) }
    }

    @Test
    fun mainProcessSigkillLosesLeaseImmediatelyAndRestartDoesNotRestore() {
        val productionClient = createProductionClient()
        unlockWithProductionClient(productionClient)
        val snapshot = requireNotNull(productionClient.currentSnapshot())
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            snapshot.entries.map { it.title },
        )

        killMainProcess()
        assertTrue(
            "production IME client did not report a lost lease after SIGKILL",
            leaseLostLatch.await(20L, TimeUnit.SECONDS),
        )
        assertFalse(productionClient.hasActiveLease())
        assertNull(productionClient.currentSnapshot())
        assertNull(runBlocking { productionClient.detail(snapshot.entries.first().uuid) })
        assertNull(runBlocking { productionClient.remainingLeaseMillis() })

        startMainProcess()
        assertFalse(
            "relaunching the main process restored the IME lease",
            productionClient.hasActiveLease(),
        )
        assertNull(productionClient.currentSnapshot())

        // A fresh request must still require user presence, not a restored
        // session. The broker launches the unlock Activity again.
        unlockLatch = CountDownLatch(1)
        instrumentation.runOnMainSync {
            productionClient.requestUnlock(
                databaseId = vault.id,
                databaseName = vault.name,
                panel = ActiveVaultPanel.PASSWORDS,
            )
        }
        assertNotNull(
            "a fresh request did not require user presence again",
            waitForUnlockUi(30_000L),
        )
        driver.shell("input keyevent KEYCODE_BACK")
        instrumentation.runOnMainSync { productionClient.release() }
    }

    @Test
    fun simulatedReclaimDoesNotRestoreOldLeaseOrGrant() {
        val link = newLink()
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_E5_RESET)),
        )
        val previousCallbacks = link.brokerCallbackCount()
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(requestUnlockWhenBrokerReady(link)),
        )
        driveUnlockActivity()
        val callback = link.awaitBrokerCallback(previousCallbacks, 30_000L)
        val grant = requireNotNull(callback.getString(Kdx04eClientLink.CALLBACK_GRANT))
        val leaseReply = link.call(
            Kdx04cClientService.CMD_REQUEST_LEASE,
            Bundle().apply {
                putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, grant)
                putString(ActiveVaultIpcProtocol.KEY_PURPOSE, ActiveVaultPurpose.IME.name)
            },
        )
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(leaseReply),
        )
        val leaseId = requireNotNull(
            leaseReply.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID),
        )
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )
        assertTrue(ActiveVaultRuntime.isInitialized)
        assertFalse(ActiveVaultRuntime.isVaultOwnerProcess)

        // Simulated system reclaim: SIGKILL the main process. This is not an
        // LMK event; `am kill` cannot target a process hosting a bound service.
        killMainProcess()
        assertTrue(
            ":ime did not record the main-process reader loss",
            awaitCondition(20_000L) {
                val status = link.call(Kdx04cClientService.CMD_E5_STATUS)
                status.getInt(Kdx04cClientService.KEY_E5_READER_DISCONNECTS) >= 1
            },
        )
        val lost = link.call(Kdx04cClientService.CMD_E5_STATUS)
        assertEquals(
            "the lease was not active when the main process died",
            true,
            lost.getBoolean(Kdx04cClientService.KEY_E5_LEASE_ACTIVE_AT_DISCONNECT),
        )
        assertEquals(
            "a read against the dead reader did not fail closed",
            true,
            lost.getBoolean(Kdx04cClientService.KEY_E5_POST_DEATH_READ_FAILED_CLOSED),
        )
        assertTrue(
            "the :ime client did not keep the old lease id for replay",
            lost.getInt(Kdx04cClientService.KEY_E5_TRACKED_LEASES) >= 1,
        )

        startMainProcess()
        assertTrue(
            ":ime client did not reconnect to the restarted reader",
            awaitCondition(20_000L) {
                link.call(Kdx04cClientService.CMD_E5_STATUS)
                    .getInt(Kdx04cClientService.KEY_E5_READER_RECONNECTS) >= 1
            },
        )

        val oldLease = link.call(
            Kdx04cClientService.CMD_LIST,
            leaseArgs(leaseId),
        )
        assertTrue(
            "old lease became usable after restart, code=${code(oldLease)}",
            code(oldLease) in setOf(
                ActiveVaultIpcProtocol.CODE_UNKNOWN_LEASE,
                ActiveVaultIpcProtocol.CODE_LOCKED,
            ),
        )
        val reusedGrant = link.call(
            Kdx04cClientService.CMD_REQUEST_LEASE,
            Bundle().apply {
                putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, grant)
                putString(ActiveVaultIpcProtocol.KEY_PURPOSE, ActiveVaultPurpose.IME.name)
            },
        )
        assertEquals(
            "the grant from the dead session was redeemable",
            ActiveVaultIpcProtocol.CODE_GRANT_INVALID,
            code(reusedGrant),
        )
        Log.d(
            TAG,
            "SIMULATED_RECLAIM_OK lease=$leaseId disconnects=" +
                lost.getInt(Kdx04cClientService.KEY_E5_READER_DISCONNECTS),
        )
    }

    /**
     * From an instrumentation hosted by the non-default `:ime` process the
     * accessibility window list is empty, but the active window root and
     * injected input still work, so the real unlock Activity is driven through
     * that root instead of enumerating windows.
     */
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

    /** Failure diagnostics: visible text only, never the typed secret. */
    private fun rootUiSnapshot(): String {
        val root = runCatching { automation.rootInActiveWindow }.getOrNull()
            ?: return "no active window root"
        val values = mutableListOf<String>()
        collectText(root, values)
        return "root=${root.packageName}/${root.className} values=${values.take(40)}"
    }

    private fun collectText(node: AccessibilityNodeInfo, values: MutableList<String>) {
        if (values.size >= 40) return
        val text = node.text?.toString()
        val description = node.contentDescription?.toString()
        if (!text.isNullOrBlank() && text != PASSWORD) values += "text='$text'"
        if (!description.isNullOrBlank()) values += "desc='$description'"
        for (index in 0 until node.childCount) {
            val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
            collectText(child, values)
        }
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
                error("IME client failed before the unlock UI: code=$failureCode; " +
                    "ui=${rootUiSnapshot()}")
            }
            Thread.sleep(200L)
            unlockUi = waitForUnlockUi(2_000L)
        }
        requireNotNull(unlockUi) {
            "no unlock window; failure=$failureCode; ui=${rootUiSnapshot()}"
        }
        driveUnlockActivity()
        assertTrue(
            "IME client did not publish a lease",
            unlockLatch.await(30L, TimeUnit.SECONDS),
        )
        assertNull("IME client failed with code $failureCode", failureCode)
        assertNotNull(productionClient.currentSnapshot())
    }

    private fun driveUnlockActivity() {
        var typedPair = requireNotNull(waitForUnlockUi(30_000L)) {
            "no unlock UI; ${rootUiSnapshot()}"
        }
        repeat(3) { attempt ->
            val (field, _) = typedPair
            driver.tapNode(field)
            SystemClock.sleep(300L)
            clearUnlockField(field)
            SystemClock.sleep(300L)
            driver.typeKeyText(PASSWORD)
            SystemClock.sleep(900L)
            val typedUi = waitForUnlockUi(5_000L) ?: run {
                if (driver.shell("dumpsys input_method").contains("mInputShown=true")) {
                    driver.shell("input keyevent KEYCODE_BACK")
                    SystemClock.sleep(500L)
                }
                waitForUnlockUi(10_000L)
            }
            typedPair = requireNotNull(typedUi) {
                "unlock UI lost its button after typing; ${rootUiSnapshot()}"
            }
            if (typedPair.first.text?.length == PASSWORD.length) {
                repeat(2) { clickAttempt ->
                    driver.clickNode(typedPair.second)
                    if (waitForUnlockTitleGone(15_000L)) return
                    if (clickAttempt == 0) {
                        // A dropped tap leaves the Activity open with the full
                        // password; re-observe the button and submit once more.
                        typedPair = waitForUnlockUi(5_000L) ?: typedPair
                        SystemClock.sleep(500L)
                    }
                }
                assertTrue(
                    "unlock Activity did not finish after the lease was minted; " +
                        rootUiSnapshot(),
                    waitForUnlockTitleGone(15_000L),
                )
                return
            }
            Log.w(TAG, "unlock field length ${typedPair.first.text?.length} on attempt ${attempt + 1}")
        }
        assertEquals(
            "the unlock field did not receive the full password",
            PASSWORD.length,
            typedPair.first.text?.length,
        )
    }

    private fun clearUnlockField(field: AccessibilityNodeInfo) {
        if (driver.setText(field, "")) {
            SystemClock.sleep(200L)
            if ((waitForUnlockUi(2_000L)?.first?.text?.length ?: 0) == 0) return
        }
        driver.tapNode(field)
        driver.sendKey(KeyEvent.KEYCODE_MOVE_END)
        repeat(PASSWORD.length + 8) { driver.sendKey(KeyEvent.KEYCODE_DEL) }
    }

    private fun newLink(): Kdx04eClientLink =
        Kdx04eClientLink(targetContext).bind().also { links += it }

    /**
     * The debug client connects to the broker asynchronously after binding.
     * A request issued before the main process is ready is refused with
     * CODE_LIFECYCLE_UNAVAILABLE and creates no pending state, so retrying is
     * safe and does not bypass any production guard.
     */
    private fun requestUnlockWhenBrokerReady(link: Kdx04eClientLink): Bundle {
        var reply = Bundle()
        awaitCondition(20_000L) {
            reply = link.requestUnlock(ActiveVaultPurpose.IME.name, vault.id)
            code(reply) != ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE
        }
        return reply
    }

    private fun killMainProcess() {
        val pid = mainProcessPid()
        assertNotEquals("must not kill the :ime runner", Process.myPid(), pid)
        Log.d(TAG, "SIGKILL main pid=$pid")
        Os.kill(pid, OsConstants.SIGKILL)
        assertTrue(
            "main process $pid did not die",
            awaitCondition(10_000L) { pid !in mainProcessPids() },
        )
    }

    private fun startMainProcess() {
        driver.shell("am start -n takagi.ru.monica/.MainActivity")
        assertTrue(
            "main process did not start",
            awaitCondition(20_000L) { mainProcessPids().isNotEmpty() },
        )
        Thread.sleep(1_000L)
    }

    private fun mainProcessPid(): Int {
        val pids = mainProcessPids()
        val main = pids.firstOrNull { it != Process.myPid() }
            ?: error("main process not found; pids=$pids")
        return main
    }

    private fun mainProcessPids(): List<Int> =
        driver.shell("pidof takagi.ru.monica")
            .trim()
            .split(Regex("\\s+"))
            .mapNotNull { it.toIntOrNull() }

    private fun leaseArgs(leaseId: String): Bundle = Bundle().apply {
        putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, leaseId)
    }

    private fun code(bundle: Bundle): Int =
        bundle.getInt(ActiveVaultIpcProtocol.KEY_CODE, Int.MIN_VALUE)

    private fun awaitCondition(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (runCatching(condition).getOrDefault(false)) return true
            Thread.sleep(100L)
        }
        return runCatching(condition).getOrDefault(false)
    }

    private companion object {
        const val TAG = "Kdx04e5ImeDeath"
        const val PASSWORD = "kdx02-password-fixture"
        const val VAULT_NAME = "KDX04E5 IME DEATH"
    }
}
