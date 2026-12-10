package takagi.ru.monica.keepass.kdx04

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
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
import takagi.ru.monica.security.SessionManager
import takagi.ru.monica.utils.SettingsManager

/**
 * KDX-04-E real-system lifecycle acceptance.
 *
 * The setup still opens the vault through the test-owned runtime because the
 * production open entry point is not authorized yet (see KDX-04-E design). The
 * lifecycle signals, however, are driven only by the real system: HOME,
 * recents swipe, stack removal, screen off/on. No coordinator or wiring method
 * is called directly.
 */
@RunWith(AndroidJUnit4::class)
class Kdx04RealLifecycleDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private lateinit var workDir: File
    private lateinit var passwordFile: File
    private val links = mutableListOf<ClientLink>()
    private var originalAutoLock: Int = 5
    private lateinit var settingsManager: SettingsManager
    private val markerFile by lazy { File(targetContext.cacheDir, MARKER_NAME) }
    private var probeStartedCount: Int = 0
    @Volatile
    private var destroyCount: Int = 0
    @Volatile
    private var lastDestroy: String = "none"
    private val lifecycleProbe = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            probeStartedCount += 1
            Log.d(
                PROBE_TAG,
                "STARTED ${activity.javaClass.name} count=$probeStartedCount " +
                    "timeout=${SessionManager.getAutoLockTimeout()} " +
                    "session=${ActiveVaultRuntime.hasActiveSession()}",
            )
        }

        override fun onActivityStopped(activity: Activity) {
            probeStartedCount = (probeStartedCount - 1).coerceAtLeast(0)
            Log.d(
                PROBE_TAG,
                "STOPPED ${activity.javaClass.name} changingConfig=${activity.isChangingConfigurations} " +
                    "count=$probeStartedCount timeout=${SessionManager.getAutoLockTimeout()} " +
                    "session=${ActiveVaultRuntime.hasActiveSession()}",
            )
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) {
            destroyCount += 1
            lastDestroy = "${activity.javaClass.name} finishing=${activity.isFinishing} " +
                "changingConfig=${activity.isChangingConfigurations}"
            Log.d(
                PROBE_TAG,
                "DESTROYED $lastDestroy session=${ActiveVaultRuntime.hasActiveSession()}",
            )
        }
    }

    @Before
    fun setUp() {
        (targetContext.applicationContext as Application)
            .registerActivityLifecycleCallbacks(lifecycleProbe)
        ActiveVaultRuntime.lock()
        workDir = File(targetContext.cacheDir, "kdx04e-device-${UUID.randomUUID()}")
        assertTrue(workDir.mkdirs())
        passwordFile = copyFixture("password.kdbx")
        settingsManager = SettingsManager(targetContext)
        // A crashed prior run leaves the marker behind; prefer it over the
        // possibly mutated settings value.
        val marked = runCatching { markerFile.readText().trim().toInt() }.getOrNull()
        originalAutoLock = marked ?: currentSettingAutoLock()
        if (marked == null) {
            markerFile.writeText(originalAutoLock.toString())
        }
        Log.d(
            PROBE_TAG,
            "SETUP marked=$marked original=$originalAutoLock " +
                "settings=${currentSettingAutoLock()} " +
                "session=${SessionManager.getAutoLockTimeout()}",
        )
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
        // Stop the Activity first: BaseMonicaActivity reapplies
        // settings.autoLockMinutes through SessionManager while STARTED.
        shell("input keyevent KEYCODE_HOME")
        Thread.sleep(500L)
        runBlocking { settingsManager.updateAutoLockMinutes(originalAutoLock) }
        SessionManager.updateAutoLockTimeout(originalAutoLock)
        val restored = awaitCondition(5_000L) {
            SessionManager.getAutoLockTimeout() == originalAutoLock &&
                currentSettingAutoLock() == originalAutoLock
        }
        assertEquals(
            "auto-lock timeout/setting was not restored (expected $originalAutoLock, " +
                "session=${SessionManager.getAutoLockTimeout()}, " +
                "settings=${currentSettingAutoLock()})",
            true,
            restored,
        )
        markerFile.delete()
        workDir.deleteRecursively()
    }

    @Test
    fun restoreBaselineAfterInterruptedRun() {
        assertEquals(originalAutoLock, SessionManager.getAutoLockTimeout())
    }

    @Test
    fun backgroundZeroRevokesImmediatelyAndDoesNotRestoreOnForeground() {
        assertRuntimeReady()
        setAutoLock(0)
        // Launch first: a stale MainActivity left by the previous test may be
        // destroyed and finish again, which would revoke a session opened too early.
        launchMainActivity()
        openVault(601L)

        val link = newLink()
        val clientPid = clientPid(link)
        val leaseId = grantAndLease(link, clientPid)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(link.call(CMD_LIST, leaseArgs(leaseId))))

        pressHome()
        val revoked = awaitNoSession(5_000L)
        assertTrue(
            "0-minute timeout did not revoke when the last activity stopped; " +
                "probeStartedCount=$probeStartedCount",
            revoked,
        )
        assertEquals(
            ActiveVaultIpcProtocol.CODE_LOCKED,
            code(link.call(CMD_LIST, leaseArgs(leaseId))),
        )
        assertNull(ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME))

        launchMainActivity()
        assertFalse(
            "returning to the foreground must not restore the revoked session",
            ActiveVaultRuntime.hasActiveSession(),
        )
        // The first terminal read already removed the server-side lease record.
        assertStaleLeaseFailsClosed(code(link.call(CMD_LIST, leaseArgs(leaseId))))
    }

    @Test
    fun backgroundOneMinuteKeepsLeaseInsideWindowAndExpiresAtBoundary() {
        assertRuntimeReady()
        setAutoLock(1)
        launchMainActivity()
        openVault(602L)

        val link = newLink()
        val clientPid = clientPid(link)
        val firstLeaseId = grantAndLease(link, clientPid)
        val nearBoundaryGrant = requireNotNull(
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME, GRANT_TTL_MILLIS),
        )
        val afterBoundaryGrant = requireNotNull(
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME, GRANT_TTL_MILLIS),
        )
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(link.call(CMD_LIST, leaseArgs(firstLeaseId))))

        pressHome()
        val backgroundAt = SystemClock.elapsedRealtime()

        Thread.sleep(10_000L)
        assertEquals(
            "lease must stay readable inside the 1-minute background window",
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(CMD_LIST, leaseArgs(firstLeaseId))),
        )
        assertTrue(ActiveVaultRuntime.hasActiveSession())

        Thread.sleep(45_000L)
        val youngLease = requestLease(link, nearBoundaryGrant)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(youngLease))
        val youngLeaseId = requireNotNull(youngLease.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))

        while (SystemClock.elapsedRealtime() - backgroundAt < 61_000L) {
            Thread.sleep(100L)
        }
        val waitedMillis = SystemClock.elapsedRealtime() - backgroundAt
        assertEquals(
            "young lease must expire from the background deadline, not its own TTL",
            ActiveVaultIpcProtocol.CODE_EXPIRED,
            code(link.call(CMD_LIST, leaseArgs(youngLeaseId))),
        )
        assertTrue("expected >= 60s in background, waited ${waitedMillis}ms", waitedMillis >= 60_000L)
        assertFalse(ActiveVaultRuntime.hasActiveSession())
        assertNull(ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME))

        val lateLease = requestLease(link, afterBoundaryGrant)
        assertNotEquals(
            "a new lease request after the background deadline must fail",
            ActiveVaultIpcProtocol.CODE_OK,
            code(lateLease),
        )

        launchMainActivity()
        assertFalse(
            "foreground return after expiry must not restore the session",
            ActiveVaultRuntime.hasActiveSession(),
        )
    }

    @Test
    fun negativeTimeoutDoesNotExpireInBackground() {
        assertRuntimeReady()
        setAutoLock(-1)
        launchMainActivity()
        openVault(603L)

        val link = newLink()
        val clientPid = clientPid(link)
        val leaseId = grantAndLease(link, clientPid)

        pressHome()
        Thread.sleep(10_000L)
        assertEquals(
            "negative timeout must not arm a background deadline",
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(CMD_LIST, leaseArgs(leaseId))),
        )
        assertTrue(ActiveVaultRuntime.hasActiveSession())

        launchMainActivity()
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(CMD_LIST, leaseArgs(leaseId))),
        )
        assertTrue(ActiveVaultRuntime.hasActiveSession())
    }

    @Test
    fun realRecentsSwipeRevokesAllLeasesAndDoesNotRestore() {
        assertRuntimeReady()
        setAutoLock(-1)
        launchMainActivity()
        openVault(605L)

        val link = newLink()
        val clientPid = clientPid(link)
        val leaseId = grantAndLease(link, clientPid)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(link.call(CMD_LIST, leaseArgs(leaseId))))

        val taskId = requireNotNull(findMonicaTaskId()) { "Monica task not found in recents" }
        val pidBefore = Process.myPid()
        swipeAwayMonicaFromRecents(taskId)

        assertTrue("Monica task still present after recents swipe", awaitNoMonicaTask(10_000L))
        assertEquals("process restarted; revocation was not observed in-process", pidBefore, Process.myPid())
        // Task removal destroys the Activity asynchronously; wait for the
        // production onDestroy hook instead of asserting on the first frame.
        val revoked = awaitNoSession(10_000L)
        Log.d(
            PROBE_TAG,
            "SWIPE task=$taskId revoked=$revoked lastDestroy=$lastDestroy " +
                "session=${ActiveVaultRuntime.hasActiveSession()}",
        )
        assertTrue(
            "recents removal did not revoke the session; lastDestroy=$lastDestroy",
            revoked,
        )
        assertEquals(
            ActiveVaultIpcProtocol.CODE_LOCKED,
            code(link.call(CMD_LIST, leaseArgs(leaseId))),
        )
        assertNull(ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME))

        launchMainActivity()
        assertFalse(
            "relaunching the activity must not restore the removed task session",
            ActiveVaultRuntime.hasActiveSession(),
        )
        assertStaleLeaseFailsClosed(code(link.call(CMD_LIST, leaseArgs(leaseId))))
    }

    private fun assertStaleLeaseFailsClosed(actualCode: Int) {
        assertTrue(
            "stale lease must fail closed, got code $actualCode",
            actualCode == ActiveVaultIpcProtocol.CODE_LOCKED ||
                actualCode == ActiveVaultIpcProtocol.CODE_UNKNOWN_LEASE,
        )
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

    private fun setAutoLock(minutes: Int) {
        // SettingsManager is authoritative for the running UI: BaseMonicaActivity
        // reapplies settings.autoLockMinutes through SessionManager on STARTED.
        runBlocking { settingsManager.updateAutoLockMinutes(minutes) }
        SessionManager.updateAutoLockTimeout(minutes)
        assertEquals(minutes, SessionManager.getAutoLockTimeout())
        // The shared settings flow replays its previous value until the eagerly
        // started collector observes the write, so wait for convergence instead
        // of reading the stale replay once.
        assertTrue(
            "settings flow did not converge to $minutes minutes " +
                "(was ${currentSettingAutoLock()})",
            awaitCondition(5_000L) { currentSettingAutoLock() == minutes },
        )
    }

    private fun currentSettingAutoLock(): Int = runBlocking {
        settingsManager.currentSettings().autoLockMinutes
    }

    private fun openVault(databaseId: Long) {
        assertFalse(ActiveVaultRuntime.hasActiveSession())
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
                error("runtime open failed: ${result.failure}")
        }
    }

    private fun launchMainActivity() {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            component = ComponentName(targetContext, "takagi.ru.monica.MainActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        targetContext.startActivity(intent)
        assertTrue(
            "MainActivity did not become the top resumed activity",
            awaitTopActivity(MAIN_ACTIVITY, 20_000L),
        )
        // A stale instance from a previous task can be force-removed after the
        // new one resumes; its unconditional onDestroy hook would revoke a
        // session opened in between, so let those callbacks settle first.
        awaitLifecycleQuiet()
    }

    private fun awaitLifecycleQuiet(
        quietMillis: Long = 500L,
        timeoutMillis: Long = 3_000L,
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        var observed = destroyCount
        var quietSince = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() < deadline) {
            if (destroyCount != observed) {
                observed = destroyCount
                quietSince = SystemClock.elapsedRealtime()
            }
            if (SystemClock.elapsedRealtime() - quietSince >= quietMillis) return
            Thread.sleep(50L)
        }
    }

    private fun pressHome() {
        shell("input keyevent KEYCODE_HOME")
        assertTrue(
            "MainActivity did not stop after HOME",
            awaitTopActivityNot(MAIN_ACTIVITY, 10_000L),
        )
        // Give ActivityLifecycleCallbacks.onActivityStopped time to run.
        Thread.sleep(300L)
    }

    private fun awaitTopActivity(component: String, timeoutMillis: Long): Boolean =
        awaitCondition(timeoutMillis) { topActivityComponent() == component }

    private fun awaitTopActivityNot(component: String, timeoutMillis: Long): Boolean =
        awaitCondition(timeoutMillis) {
            val top = topActivityComponent()
            top != null && top != component
        }

    private fun topActivityComponent(): String? {
        val dump = shell("dumpsys activity activities")
        val line = dump.lineSequence().firstOrNull { it.contains("topResumedActivity=") }
            ?: return null
        return Regex("topResumedActivity=ActivityRecord\\{[^}]*?\\s+([\\w.]+/[\\w.$]+)\\s")
            .find(line)
            ?.groupValues
            ?.get(1)
    }

    private fun findMonicaTaskId(): Int? {
        var inMonicaTask = false
        for (line in shell("dumpsys activity recents").lineSequence()) {
            if (line.contains("Recent #")) {
                inMonicaTask = false
            }
            if (line.contains("mActivityComponent=$MAIN_ACTIVITY")) {
                inMonicaTask = true
            }
            val taskId = Regex("taskId=(\\d+)").find(line)
            if (inMonicaTask && taskId != null) {
                return taskId.groupValues[1].toInt()
            }
        }
        return null
    }

    private fun awaitNoMonicaTask(timeoutMillis: Long): Boolean =
        awaitCondition(timeoutMillis) { findMonicaTaskId() == null }

    private fun swipeAwayMonicaFromRecents(taskId: Int) {
        shell("input keyevent KEYCODE_APP_SWITCH")
        Thread.sleep(1_500L)
        val bounds = awaitMonicaCardBounds(10_000L)
            ?: error("Monica card not found in the recents accessibility tree")
        val centerX = bounds.centerX()
        val startY = bounds.top + (bounds.bottom - bounds.top) * 3 / 4
        val endY = (bounds.top - 200).coerceAtLeast(0)
        shell("input swipe $centerX $startY $centerX $endY 400")
        assertTrue(
            "recents swipe did not remove task $taskId",
            awaitCondition(10_000L) { findMonicaTaskId() == null },
        )
    }

    private fun awaitMonicaCardBounds(timeoutMillis: Long): Rect? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            findMonicaCardBounds()?.let { return it }
            Thread.sleep(200L)
        }
        return null
    }

    private fun findMonicaCardBounds(): Rect? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        var best: Rect? = null
        var bestArea = 0L
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            val label = node.text?.toString().orEmpty() +
                " " + node.contentDescription?.toString().orEmpty()
            if (label.contains("Monica")) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val area = rect.width().toLong() * rect.height()
                if (area > bestArea) {
                    best = rect
                    bestArea = area
                }
            }
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let { pending.add(it) }
            }
        }
        return best
    }

    private fun awaitCondition(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (runCatching(condition).getOrDefault(false)) return true
            Thread.sleep(100L)
        }
        return runCatching(condition).getOrDefault(false)
    }

    private fun awaitNoSession(timeoutMillis: Long): Boolean =
        awaitCondition(timeoutMillis) { !ActiveVaultRuntime.hasActiveSession() }

    private fun newLink(): ClientLink = ClientLink().also {
        links += it
        it.bind()
        it.awaitReaderReady(15_000L)
    }

    private fun clientPid(link: ClientLink): Int {
        val status = link.call(Kdx04cClientService.CMD_STATUS)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(status))
        val pid = status.getInt(Kdx04cClientService.KEY_CLIENT_PID)
        assertNotEquals(Process.myPid(), pid)
        assertTrue(
            status.getString(Kdx04cClientService.KEY_CLIENT_PROCESS_NAME).orEmpty()
                .endsWith(":ime"),
        )
        assertTrue(status.getBoolean(Kdx04cClientService.KEY_CLIENT_CONNECTED))
        return pid
    }

    private fun grantAndLease(link: ClientLink, clientPid: Int): String {
        val grant = requireNotNull(
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME),
        )
        val lease = requestLease(link, grant)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(lease))
        return requireNotNull(lease.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))
    }

    private fun requestLease(link: ClientLink, grant: String): Bundle =
        link.call(
            Kdx04cClientService.CMD_REQUEST_LEASE,
            Bundle().apply {
                putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, grant)
                putString(ActiveVaultIpcProtocol.KEY_PURPOSE, ActiveVaultPurpose.IME.name)
            },
        )

    private fun leaseArgs(leaseId: String): Bundle =
        Bundle().apply { putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, leaseId) }

    private fun code(bundle: Bundle): Int =
        bundle.getInt(ActiveVaultIpcProtocol.KEY_CODE, Int.MIN_VALUE)

    private fun shell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
            return stream.readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun copyFixture(name: String): File {
        val target = File(workDir, name)
        context.assets.open("kdx04/$name").use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target
    }

    private inner class ClientLink {
        private val replies = LinkedBlockingQueue<Bundle>()
        private val connected = CountDownLatch(1)
        private val replyHandler = Handler(Looper.getMainLooper(), Handler.Callback { message ->
            replies.offer(message.data ?: Bundle())
            true
        })
        private val replyMessenger = Messenger(replyHandler)

        @Volatile
        private var messenger: Messenger? = null

        private var bound = false

        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                messenger = Messenger(service)
                connected.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                messenger = null
            }

            override fun onBindingDied(name: ComponentName?) {
                messenger = null
            }

            override fun onNullBinding(name: ComponentName?) {
                messenger = null
            }
        }

        fun bind() {
            bound = targetContext.bindService(
                Intent(targetContext, Kdx04cClientService::class.java),
                connection,
                Context.BIND_AUTO_CREATE,
            )
            assertTrue("could not bind the debug :ime client service", bound)
            assertTrue("debug :ime client did not connect", awaitConnected(15_000L))
        }

        fun awaitConnected(timeoutMillis: Long): Boolean =
            connected.await(timeoutMillis, TimeUnit.MILLISECONDS)

        fun awaitReaderReady(timeoutMillis: Long): Bundle {
            val deadline = SystemClock.elapsedRealtime() + timeoutMillis
            var last: Bundle? = null
            while (SystemClock.elapsedRealtime() < deadline) {
                val status = call(Kdx04cClientService.CMD_STATUS, timeoutMillis = 2_000L)
                last = status
                if (code(status) == ActiveVaultIpcProtocol.CODE_OK &&
                    status.getBoolean(Kdx04cClientService.KEY_CLIENT_CONNECTED)
                ) {
                    return status
                }
                Thread.sleep(50L)
            }
            error(":ime client did not connect to the reader service: $last")
        }

        fun call(
            what: Int,
            args: Bundle = Bundle(),
            timeoutMillis: Long = 15_000L,
        ): Bundle {
            val target = messenger ?: error("client messenger is not connected")
            val message = Message.obtain(null, what).apply {
                data = args
                replyTo = replyMessenger
            }
            target.send(message)
            return replies.poll(timeoutMillis, TimeUnit.MILLISECONDS)
                ?: error("no reply for client command $what")
        }

        fun close() {
            if (!bound) return
            bound = false
            runCatching { targetContext.unbindService(connection) }
        }
    }

    private companion object {
        const val PASSWORD = "kdx02-password-fixture"
        const val MAIN_ACTIVITY = "takagi.ru.monica/.MainActivity"
        const val CMD_LIST = Kdx04cClientService.CMD_LIST
        const val GRANT_TTL_MILLIS = 300_000L
        const val MARKER_NAME = "kdx04e-autolock-original.txt"
        const val PROBE_TAG = "Kdx04eProbe"
    }
}
