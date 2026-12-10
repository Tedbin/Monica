package takagi.ru.monica.keepass.kdx04

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Collections
import java.util.UUID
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
import takagi.ru.monica.kdx04c.Kdx04cClientService
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultIpcProtocol
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.ActiveVaultSource

/**
 * KDX-04-E-4 regression: a delayed `onDestroy` from a superseded MainActivity
 * task must not revoke the vault session opened by the current task.
 *
 * Two real main tasks are created through the system (HOME + MULTIPLE_TASK).
 * The older task is removed only after the newer task has opened the vault.
 * The current task removal still has to revoke the session and every lease.
 */
@RunWith(AndroidJUnit4::class)
class Kdx04e4MainTaskRaceDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private lateinit var workDir: File
    private lateinit var passwordFile: File
    private val createdActivities = Collections.synchronizedList(mutableListOf<Activity>())
    private val destroyedActivities = Collections.synchronizedSet(
        Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Activity, Boolean>()),
    )
    private val links = mutableListOf<Kdx04eClientLink>()

    private val lifecycleProbe = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            if (activity.javaClass.name == MAIN_ACTIVITY_CLASS && activity !in createdActivities) {
                createdActivities += activity
            }
            Log.d(
                TAG,
                "STARTED ${activity.javaClass.simpleName} task=${activity.taskId} " +
                    "session=${ActiveVaultRuntime.hasActiveSession()}",
            )
        }

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) {
            if (activity.javaClass.name == MAIN_ACTIVITY_CLASS) {
                destroyedActivities += activity
            }
            Log.d(
                TAG,
                "DESTROYED ${activity.javaClass.simpleName} task=${activity.taskId} " +
                    "finishing=${activity.isFinishing} " +
                    "changingConfig=${activity.isChangingConfigurations} " +
                    "session=${ActiveVaultRuntime.hasActiveSession()}",
            )
        }
    }

    @Before
    fun setUp() {
        (targetContext.applicationContext as Application)
            .registerActivityLifecycleCallbacks(lifecycleProbe)
        ActiveVaultRuntime.lock()
        workDir = File(targetContext.cacheDir, "kdx04e4-device-${UUID.randomUUID()}")
        assertTrue(workDir.mkdirs())
        passwordFile = copyFixture("password.kdbx")
        Log.d(TAG, "SETUP session=${ActiveVaultRuntime.hasActiveSession()}")
    }

    @After
    fun tearDown() {
        runCatching {
            (targetContext.applicationContext as Application)
                .unregisterActivityLifecycleCallbacks(lifecycleProbe)
        }
        links.forEach { it.close() }
        links.clear()
        ActiveVaultRuntime.lock()
        val alive = synchronized(createdActivities) { createdActivities.toList() }
        instrumentation.runOnMainSync {
            alive.forEach { activity ->
                if (!activity.isDestroyed) {
                    runCatching { activity.finishAndRemoveTask() }
                }
            }
        }
        Thread.sleep(500L)
        workDir.deleteRecursively()
    }

    @Test
    fun staleTaskDestroyDoesNotRevokeNewSession() {
        assertRuntimeReady()
        repeat(3) { cycle ->
            val superseded = launchNewMainTask("cycle$cycle-old")
            val current = launchNewMainTask("cycle$cycle-current")
            assertNotEquals(
                "MULTIPLE_TASK must place the two instances in different tasks",
                superseded.taskId,
                current.taskId,
            )

            openVault(700L + cycle)
            assertTrue(
                "cycle $cycle: vault did not open before the stale destroy",
                ActiveVaultRuntime.hasActiveSession(),
            )

            val link = newLink()
            val clientPid = clientPid(link)
            val leaseId = grantAndLease(link, clientPid)
            assertEquals(
                ActiveVaultIpcProtocol.CODE_OK,
                code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
            )

            Log.d(
                TAG,
                "CYCLE $cycle supersededTask=${superseded.taskId} currentTask=${current.taskId} " +
                    "sessionBeforeStaleDestroy=${ActiveVaultRuntime.hasActiveSession()}",
            )
            logActivitySnapshot("before-stale-destroy cycle=$cycle")
            finishAndAwaitDestroyed(superseded, "superseded cycle=$cycle")

            assertTrue(
                "cycle $cycle: a stale MainActivity task destroy revoked the new session " +
                    "(superseded=${superseded.taskId}, current=${current.taskId})",
                ActiveVaultRuntime.hasActiveSession(),
            )
            assertEquals(
                "cycle $cycle: stale destroy revoked the IME lease",
                ActiveVaultIpcProtocol.CODE_OK,
                code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
            )
            Log.d(
                TAG,
                "STALE_DESTROY_OK cycle=$cycle session=${ActiveVaultRuntime.hasActiveSession()}",
            )

            finishAndAwaitDestroyed(current, "current cycle=$cycle")
            assertTrue(
                "cycle $cycle: removing the current main task must revoke the session",
                awaitNoSession(10_000L),
            )
            assertEquals(
                "cycle $cycle: removing the current main task must revoke its leases",
                ActiveVaultIpcProtocol.CODE_LOCKED,
                code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
            )
            assertNull(ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME))
            Log.d(TAG, "CURRENT_DESTROY_REVOKED cycle=$cycle")

            val relaunched = launchNewMainTask("cycle$cycle-relaunch")
            assertFalse(
                "cycle $cycle: relaunching a main task must not restore the revoked session",
                ActiveVaultRuntime.hasActiveSession(),
            )
            finishAndAwaitDestroyed(relaunched, "relaunched cycle=$cycle")
        }
    }

    @Test
    fun currentTaskRemovalStillRevokesSessionAndLeases() {
        assertRuntimeReady()
        val current = launchNewMainTask("single-current")
        openVault(710L)

        val link = newLink()
        val clientPid = clientPid(link)
        val leaseId = grantAndLease(link, clientPid)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )

        finishAndAwaitDestroyed(current, "single-current")
        assertTrue(
            "current main-task removal must revoke the session",
            awaitNoSession(10_000L),
        )
        assertEquals(
            ActiveVaultIpcProtocol.CODE_LOCKED,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )
        assertNull(ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME))

        val relaunched = launchNewMainTask("single-relaunch")
        assertFalse(
            "foreground return must not restore a session revoked by task removal",
            ActiveVaultRuntime.hasActiveSession(),
        )
        finishAndAwaitDestroyed(relaunched, "single-relaunch")
    }

    private fun launchNewMainTask(label: String): Activity {
        shell("input keyevent KEYCODE_HOME")
        assertTrue(
            "$label: MainActivity was still top after HOME",
            awaitCondition(10_000L) { topActivityComponent() != MAIN_ACTIVITY },
        )
        Thread.sleep(300L)
        val intent = Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName(targetContext, MAIN_ACTIVITY_CLASS)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        val activity = instrumentation.startActivitySync(intent)
        assertTrue(
            "$label: MainActivity did not become top resumed",
            awaitCondition(20_000L) { topActivityComponent() == MAIN_ACTIVITY },
        )
        Log.d(
            TAG,
            "LAUNCHED label=$label instance=${System.identityHashCode(activity)} " +
                "task=${activity.taskId} session=${ActiveVaultRuntime.hasActiveSession()}",
        )
        return activity
    }

    private fun finishAndAwaitDestroyed(activity: Activity, label: String) {
        val taskId = activity.taskId
        Log.d(
            TAG,
            "FINISH label=$label instance=${System.identityHashCode(activity)} task=$taskId " +
                "session=${ActiveVaultRuntime.hasActiveSession()}",
        )
        instrumentation.runOnMainSync {
            if (!activity.isDestroyed) activity.finishAndRemoveTask()
        }
        assertTrue(
            "task $taskId ($label) was not destroyed",
            awaitCondition(10_000L) { activity.isDestroyed || activity in destroyedActivities },
        )
        Thread.sleep(300L)
    }

    private fun logActivitySnapshot(label: String) {
        val dump = shell(
            "dumpsys activity activities | grep -E " +
                "'topResumedActivity=|mResumedActivity=|taskId=|Hist #'",
        )
        Log.d(TAG, "ACTIVITY_SNAPSHOT $label\n$dump")
    }

    private fun openVault(databaseId: Long) {
        val result = ActiveVaultRuntime.open(
            ActiveVaultOpenRequest(
                source = ActiveVaultSource(
                    databaseId = databaseId,
                    sourceId = passwordFile.name,
                    bytesReader = {
                        runCatching { passwordFile.readBytes() }.getOrNull()
                    },
                ),
                credential = ActiveVaultCredential.Password(PASSWORD),
            ),
        )
        when (result) {
            is ActiveVaultOpenResult.Opened -> Unit
            is ActiveVaultOpenResult.Failed ->
                error("openVault returned ${result.failure} for database $databaseId")
        }
    }

    private fun assertRuntimeReady() {
        assertTrue("runtime was not initialized", ActiveVaultRuntime.isInitialized)
        assertTrue(
            "instrumentation is not running in the vault owner process",
            ActiveVaultRuntime.isVaultOwnerProcess,
        )
        assertTrue(
            "production lifecycle wiring was not registered",
            ActiveVaultRuntime.lifecycleReady,
        )
    }

    private fun newLink(): Kdx04eClientLink = Kdx04eClientLink(targetContext).bind().also {
        links += it
        it.awaitStatus(15_000L)
    }

    private fun clientPid(link: Kdx04eClientLink): Int {
        val status = link.awaitStatus(15_000L)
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
        )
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

    private fun leaseArgs(leaseId: String): Bundle =
        Bundle().apply { putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, leaseId) }

    private fun code(bundle: Bundle): Int =
        bundle.getInt(ActiveVaultIpcProtocol.KEY_CODE, Int.MIN_VALUE)

    private fun topActivityComponent(): String? {
        val dump = shell("dumpsys activity activities")
        val line = dump.lineSequence().firstOrNull { it.contains("topResumedActivity=") }
            ?: return null
        return Regex("topResumedActivity=ActivityRecord\\{[^}]*?\\s+([\\w.]+/[\\w.$]+)\\s")
            .find(line)
            ?.groupValues
            ?.get(1)
    }

    private fun awaitNoSession(timeoutMillis: Long): Boolean =
        awaitCondition(timeoutMillis) { !ActiveVaultRuntime.hasActiveSession() }

    private fun awaitCondition(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (runCatching(condition).getOrDefault(false)) return true
            Thread.sleep(100L)
        }
        return runCatching(condition).getOrDefault(false)
    }

    private fun shell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
            stream.readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun copyFixture(name: String): File {
        val target = File(workDir, name)
        context.assets.open("kdx04/$name").use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target
    }

    private companion object {
        const val TAG = "Kdx04e4Race"
        const val PASSWORD = "kdx02-password-fixture"
        const val MAIN_ACTIVITY_CLASS = "takagi.ru.monica.MainActivity"
        const val MAIN_ACTIVITY = "takagi.ru.monica/.MainActivity"
    }
}
