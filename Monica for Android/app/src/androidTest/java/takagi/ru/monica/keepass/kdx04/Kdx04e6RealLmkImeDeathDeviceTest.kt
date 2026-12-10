package takagi.ru.monica.keepass.kdx04

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.kdx04c.Kdx04cClientService
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultIpcProtocol
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.ActiveVaultSource

/**
 * KDX-04-E-6: `:ime` death caused by the real Android lowmemorykiller.
 *
 * The instrumentation runs in the vault owner process. The main task stays
 * foreground (score 0), so the system selects the lower-importance `:ime`
 * process. The main process observes the real lmkd line, verifies the old
 * lease and grant fail closed from a freshly started `:ime` process, and
 * verifies the session itself is not silently re-granting IME access.
 */
@RunWith(AndroidJUnit4::class)
class Kdx04e6RealLmkImeDeathDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private lateinit var workDir: File
    private lateinit var vaultFile: File
    private var mainActivity: Activity? = null
    private val links = mutableListOf<Kdx04eClientLink>()

    @Before
    fun setUp() {
        assertTrue(
            "instrumentation is not running in the vault owner process",
            ActiveVaultRuntime.isVaultOwnerProcess,
        )
        assertTrue("lifecycle wiring is not ready", ActiveVaultRuntime.lifecycleReady)
        ActiveVaultRuntime.lock()
        workDir = File(targetContext.cacheDir, "kdx04e6-lmk-${UUID.randomUUID()}")
        assertTrue(workDir.mkdirs())
        vaultFile = File(workDir, "password.kdbx")
        context.assets.open("kdx04/password.kdbx").use { input ->
            vaultFile.outputStream().use { output -> input.copyTo(output) }
        }
        val driver = Kdx04eUiDriver(instrumentation)
        driver.shell("input keyevent KEYCODE_WAKEUP")
        driver.shell("wm dismiss-keyguard")
        driver.shell("input keyevent KEYCODE_HOME")
        Thread.sleep(500L)
        mainActivity = launchMainActivity()
    }

    @After
    fun tearDown() {
        links.forEach { it.close() }
        links.clear()
        mainActivity?.let { activity ->
            instrumentation.runOnMainSync {
                if (!activity.isDestroyed) runCatching { activity.finishAndRemoveTask() }
            }
        }
        mainActivity = null
        ActiveVaultRuntime.lock()
        workDir.deleteRecursively()
    }

    @Test
    fun realLmkImeDeathDoesNotLeaveUsableLeaseOrGrant() {
        openVault()
        val link = newLink()
        val oldImePid = clientPid(link)
        val leaseId = grantAndLease(link, oldImePid)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )
        // A second, never-redeemed grant proves the capability stays bound to
        // the dead process instead of surviving a process restart.
        val spareGrant = requireNotNull(
            ActiveVaultRuntime.issueGrant(
                callerPid = oldImePid,
                purpose = ActiveVaultPurpose.IME,
                ttlMillis = 5 * 60_000L,
            ),
        ) { "could not mint the spare grant for the IME process" }

        val driver = Kdx04eUiDriver(instrumentation)
        val mainPid = Process.myPid()
        Log.d(
            TAG,
            "KDX04E6_LMK_READY target=ime ime_pid=$oldImePid main_pid=$mainPid " +
                "ime_adj=${oomScoreAdj(oldImePid)} main_adj=${oomScoreAdj(mainPid)} " +
                "ime_rss=${vmRss(oldImePid)} main_rss=${vmRss(mainPid)} " +
                "mem_before=${meminfo(driver).replace('\n', ';')}",
        )

        val started = SystemClock.elapsedRealtime()
        assertTrue(
            "the IME process $oldImePid was not killed by the memory pressure",
            awaitCondition(180_000L) { oldImePid !in imeProcessPids(driver) },
        )
        val observed = SystemClock.elapsedRealtime()
        Log.d(TAG, "KDX04E6_LMK_KILL_OBSERVED loss_ms=${observed - started}")

        assertTrue(
            "the vault owner process died during IME-only pressure",
            Process.myPid() in mainProcessPids(driver),
        )
        val evidence = awaitLmkKillLine(driver, IME_PROCESS, oldImePid)
        Log.d(TAG, "KDX04E6_LMK_EVIDENCE $evidence")
        assertNotNull("no lowmemorykiller line named $IME_PROCESS pid $oldImePid", evidence)
        assertTrue(
            "kill evidence was not produced by lmkd's min-watermark path: $evidence",
            evidence!!.contains("min watermark", ignoreCase = true),
        )
        Log.d(TAG, "KDX04E6_LMK_MEM_AFTER ${meminfo(driver).replace('\n', ';')}")

        // Give the host watcher time to release the external pressure before
        // starting the replacement IME process.
        SystemClock.sleep(8_000L)
        assertTrue(
            "killing :ime must not lock the foreground owner session",
            ActiveVaultRuntime.hasActiveSession(),
        )

        val replacement = newLink()
        val newImePid = clientPid(replacement)
        assertNotEquals(
            "the replacement client reused the killed IME pid",
            oldImePid,
            newImePid,
        )

        val oldLease = replacement.call(
            Kdx04cClientService.CMD_LIST,
            leaseArgs(leaseId),
        )
        val oldLeaseCode = code(oldLease)
        Log.d(TAG, "KDX04E6_OLD_LEASE_AFTER_IME_DEATH code=$oldLeaseCode")
        assertTrue(
            "the lease from the killed IME process stayed usable, code=$oldLeaseCode",
            oldLeaseCode in setOf(
                ActiveVaultIpcProtocol.CODE_UNKNOWN_LEASE,
                ActiveVaultIpcProtocol.CODE_LOCKED,
                ActiveVaultIpcProtocol.CODE_CALLER_REJECTED,
            ),
        )

        val reusedGrant = replacement.call(
            Kdx04cClientService.CMD_REQUEST_LEASE,
            Bundle().apply {
                putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, spareGrant)
                putString(ActiveVaultIpcProtocol.KEY_PURPOSE, ActiveVaultPurpose.IME.name)
            },
        )
        assertEquals(
            "a grant minted for the killed IME process was redeemable after restart",
            ActiveVaultIpcProtocol.CODE_GRANT_INVALID,
            code(reusedGrant),
        )

        val freshStatus = replacement.call(Kdx04cClientService.CMD_E5_STATUS)
        assertEquals(
            "the replacement IME process inherited tracked leases",
            0,
            freshStatus.getInt(Kdx04cClientService.KEY_E5_TRACKED_LEASES),
        )
        assertEquals(
            "the replacement IME process did not start with a clean reader",
            0,
            freshStatus.getInt(Kdx04cClientService.KEY_E5_READER_DISCONNECTS),
        )
        Log.d(
            TAG,
            "KDX04E6_IME_RESTART new_pid=$newImePid old_lease_code=$oldLeaseCode " +
                "session=${ActiveVaultRuntime.hasActiveSession()}",
        )
    }

    private fun launchMainActivity(): Activity {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName(targetContext, MAIN_ACTIVITY_CLASS)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        val activity = instrumentation.startActivitySync(intent)
        assertTrue(
            "MainActivity did not become top resumed",
            awaitCondition(20_000L) { topActivityComponent() == MAIN_ACTIVITY },
        )
        return activity
    }

    private fun openVault() {
        val result = ActiveVaultRuntime.open(
            ActiveVaultOpenRequest(
                source = ActiveVaultSource(
                    databaseId = DATABASE_ID,
                    sourceId = vaultFile.name,
                    bytesReader = { runCatching { vaultFile.readBytes() }.getOrNull() },
                ),
                credential = ActiveVaultCredential.Password(PASSWORD),
            ),
        )
        when (result) {
            is ActiveVaultOpenResult.Opened -> Unit
            is ActiveVaultOpenResult.Failed ->
                error("openVault returned ${result.failure}")
        }
    }

    private fun newLink(): Kdx04eClientLink =
        Kdx04eClientLink(targetContext).bind().also {
            links += it
            it.awaitStatus(20_000L)
        }

    private fun clientPid(link: Kdx04eClientLink): Int {
        val status = link.awaitStatus(20_000L)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            status.getInt(ActiveVaultIpcProtocol.KEY_CODE, Int.MIN_VALUE),
        )
        val pid = status.getInt(Kdx04cClientService.KEY_CLIENT_PID)
        assertNotEquals(Process.myPid(), pid)
        assertTrue(
            status.getString(Kdx04cClientService.KEY_CLIENT_PROCESS_NAME).orEmpty()
                .endsWith(":ime"),
        )
        return pid
    }

    private fun grantAndLease(link: Kdx04eClientLink, clientPid: Int): String {
        val grant = requireNotNull(
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME),
        ) { "could not mint a grant for the real IME pid" }
        val lease = link.call(
            Kdx04cClientService.CMD_REQUEST_LEASE,
            Bundle().apply {
                putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, grant)
                putString(ActiveVaultIpcProtocol.KEY_PURPOSE, ActiveVaultPurpose.IME.name)
            },
        )
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            lease.getInt(ActiveVaultIpcProtocol.KEY_CODE, Int.MIN_VALUE),
        )
        return requireNotNull(lease.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))
    }

    private fun imeProcessPids(driver: Kdx04eUiDriver): List<Int> =
        driver.shell("pidof $IME_PROCESS")
            .trim()
            .split(Regex("\\s+"))
            .mapNotNull { it.toIntOrNull() }

    private fun mainProcessPids(driver: Kdx04eUiDriver): List<Int> =
        driver.shell("pidof $MAIN_PROCESS")
            .trim()
            .split(Regex("\\s+"))
            .mapNotNull { it.toIntOrNull() }

    private fun awaitLmkKillLine(
        driver: Kdx04eUiDriver,
        processName: String,
        pid: Int,
    ): String? {
        val pattern = Regex("Kill '" + Regex.escape(processName) + "' \\($pid\\)")
        val deadline = SystemClock.elapsedRealtime() + 20_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            val dump = driver.shell("logcat -d -b all -s lowmemorykiller")
            dump.lineSequence().firstOrNull { pattern.containsMatchIn(it) }?.let { return it.trim() }
            Thread.sleep(300L)
        }
        return null
    }

    private fun topActivityComponent(): String? {
        val dump = instrumentation.uiAutomation
            .executeShellCommand("dumpsys activity activities")
            .use { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                    .bufferedReader()
                    .readText()
            }
        val line = dump.lineSequence().firstOrNull { it.contains("topResumedActivity=") }
            ?: return null
        return Regex("topResumedActivity=ActivityRecord\\{[^}]*?\\s+([\\w.]+/[\\w.$]+)\\s")
            .find(line)
            ?.groupValues
            ?.get(1)
    }

    private fun oomScoreAdj(pid: Int): String =
        instrumentation.uiAutomation
            .executeShellCommand("cat /proc/$pid/oom_score_adj 2>/dev/null")
            .use { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                    .bufferedReader()
                    .readText()
                    .trim()
            }

    private fun vmRss(pid: Int): String =
        instrumentation.uiAutomation
            .executeShellCommand("grep VmRSS /proc/$pid/status 2>/dev/null")
            .use { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                    .bufferedReader()
                    .readText()
                    .trim()
            }

    private fun meminfo(driver: Kdx04eUiDriver): String =
        driver.shell("cat /proc/meminfo | grep -E 'MemTotal|MemFree|MemAvailable|SwapFree'")

    private fun leaseArgs(leaseId: String): Bundle =
        Bundle().apply { putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, leaseId) }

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
        const val TAG = "Kdx04e6LmkIme"
        const val IME_PROCESS = "takagi.ru.monica:ime"
        const val MAIN_PROCESS = "takagi.ru.monica"
        const val MAIN_ACTIVITY_CLASS = "takagi.ru.monica.MainActivity"
        const val MAIN_ACTIVITY = "takagi.ru.monica/.MainActivity"
        const val DATABASE_ID = 700L
        const val PASSWORD = "kdx02-password-fixture"
    }
}
