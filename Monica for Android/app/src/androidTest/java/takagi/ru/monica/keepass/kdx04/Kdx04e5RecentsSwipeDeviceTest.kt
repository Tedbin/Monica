package takagi.ru.monica.keepass.kdx04

import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
 * KDX-04-E-5 real recents acceptance with two live main tasks.
 *
 * The older task is removed through the actual system overview: APPSWITCH,
 * an injected horizontal swipe to the older card, then an injected upward
 * dismiss. The newer task keeps its vault session and :ime lease. Removing the
 * current task afterwards still revokes both.
 */
@RunWith(AndroidJUnit4::class)
class Kdx04e5RecentsSwipeDeviceTest {
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private lateinit var workDir: File
    private lateinit var passwordFile: File
    private lateinit var settingsManager: SettingsManager
    private var originalAutoLock: Int = 5
    private val createdActivities = mutableListOf<Activity>()
    private val links = mutableListOf<Kdx04eClientLink>()

    @Before
    fun setUp() {
        assertTrue(ActiveVaultRuntime.isInitialized)
        assertTrue(ActiveVaultRuntime.isVaultOwnerProcess)
        assertTrue(ActiveVaultRuntime.lifecycleReady)
        ActiveVaultRuntime.lock()
        settingsManager = SettingsManager(targetContext)
        originalAutoLock = runBlocking { settingsManager.currentSettings().autoLockMinutes }
        workDir = File(targetContext.cacheDir, "kdx04e5-recents-${UUID.randomUUID()}")
        assertTrue(workDir.mkdirs())
        passwordFile = copyFixture("password.kdbx")
    }

    @After
    fun tearDown() {
        links.forEach { it.close() }
        links.clear()
        runCatching {
            runBlocking { settingsManager.updateAutoLockMinutes(originalAutoLock) }
            SessionManager.updateAutoLockTimeout(originalAutoLock)
        }
        val alive = createdActivities.toList()
        instrumentation.runOnMainSync {
            alive.forEach { activity ->
                if (!activity.isDestroyed) runCatching { activity.finishAndRemoveTask() }
            }
        }
        Thread.sleep(500L)
        ActiveVaultRuntime.lock()
        workDir.deleteRecursively()
    }

    @Test
    fun staleTaskRecentsSwipeKeepsNewSessionAndCurrentSwipeRevokes() {
        setAutoLock(-1)
        val stale = launchNewMainTask("e5-stale")
        val current = launchNewMainTask("e5-current")
        assertNotEquals(
            "the two main tasks must be distinct",
            stale.taskId,
            current.taskId,
        )
        val staleTaskId = stale.taskId
        val currentTaskId = current.taskId
        openVault(821L)
        assertTrue(ActiveVaultRuntime.hasActiveSession())

        val link = newLink()
        val clientPid = clientPid(link)
        val leaseId = grantAndLease(link, clientPid)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )
        assertTrue(monicaTaskIds().containsAll(listOf(staleTaskId, currentTaskId)))

        openRecents()
        swipeToOlderTask()
        dismissCenterCard()
        assertTrue(
            "the stale task was not removed by the real recents swipe",
            awaitCondition(10_000L) { staleTaskId !in monicaTaskIds() },
        )
        assertTrue(
            "the current task must remain in recents",
            currentTaskId in monicaTaskIds(),
        )
        assertTrue(
            "removing the stale task revoked the new session",
            ActiveVaultRuntime.hasActiveSession(),
        )
        assertEquals(
            "removing the stale task revoked the new :ime lease",
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )

        openRecents()
        dismissCenterCard()
        assertTrue(
            "removing the current task did not revoke the session",
            awaitCondition(10_000L) { !ActiveVaultRuntime.hasActiveSession() },
        )
        assertEquals(
            "removing the current task did not revoke all leases",
            ActiveVaultIpcProtocol.CODE_LOCKED,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )
        assertTrue(ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME) == null)

        val relaunched = launchNewMainTask("e5-relaunch")
        assertFalse(
            "returning to the foreground restored a revoked session",
            ActiveVaultRuntime.hasActiveSession(),
        )
        finishTask(relaunched)
    }

    private fun setAutoLock(minutes: Int) {
        runBlocking { settingsManager.updateAutoLockMinutes(minutes) }
        SessionManager.updateAutoLockTimeout(minutes)
        assertEquals(minutes, SessionManager.getAutoLockTimeout())
        assertTrue(
            "settings flow did not converge to $minutes minutes",
            awaitCondition(5_000L) {
                runBlocking { settingsManager.currentSettings().autoLockMinutes } == minutes
            },
        )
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
        createdActivities += activity
        assertTrue(
            "$label: MainActivity did not become top resumed",
            awaitCondition(20_000L) { topActivityComponent() == MAIN_ACTIVITY },
        )
        Thread.sleep(500L)
        return activity
    }

    private fun finishTask(activity: Activity) {
        instrumentation.runOnMainSync {
            if (!activity.isDestroyed) runCatching { activity.finishAndRemoveTask() }
        }
        awaitCondition(10_000L) { activity.isDestroyed }
        Thread.sleep(300L)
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
                error("openVault returned ${result.failure}")
        }
    }

    private fun newLink(): Kdx04eClientLink =
        Kdx04eClientLink(targetContext).bind().also { links += it }

    private fun clientPid(link: Kdx04eClientLink): Int =
        link.awaitStatus(15_000L).getInt(Kdx04cClientService.KEY_CLIENT_PID)

    private fun grantAndLease(link: Kdx04eClientLink, clientPid: Int): String {
        val grant = requireNotNull(
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME),
        )
        val reply = link.call(
            Kdx04cClientService.CMD_REQUEST_LEASE,
            android.os.Bundle().apply {
                putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, grant)
                putString(ActiveVaultIpcProtocol.KEY_PURPOSE, ActiveVaultPurpose.IME.name)
            },
        )
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            reply.getInt(ActiveVaultIpcProtocol.KEY_CODE, Int.MIN_VALUE),
        )
        return requireNotNull(reply.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))
    }

    private fun leaseArgs(leaseId: String): android.os.Bundle =
        android.os.Bundle().apply {
            putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, leaseId)
        }

    private fun code(bundle: android.os.Bundle): Int =
        bundle.getInt(ActiveVaultIpcProtocol.KEY_CODE, Int.MIN_VALUE)

    private fun openRecents() {
        // Start from HOME so APP_SWITCH always opens overview, even if the
        // previous dismiss left the overview activity in front.
        shell("input keyevent KEYCODE_HOME")
        Thread.sleep(700L)
        shell("input keyevent KEYCODE_APP_SWITCH")
        assertTrue(
            "recents did not open",
            awaitCondition(10_000L) {
                centerCardBounds() != null
            },
        )
        Thread.sleep(1_500L)
    }

    /**
     * Opening overview centers the most recent task, which is the current
     * task. One horizontal swipe moves to the next card: the stale task.
     */
    private fun swipeToOlderTask() {
        shell("input swipe 300 1300 1000 1300 400")
        Thread.sleep(2_500L)
    }

    private fun dismissCenterCard() {
        val bounds = requireNotNull(centerCardBounds()) { "no centered recents card" }
        val centerX = bounds.centerX()
        val startY = bounds.top + (bounds.bottom - bounds.top) * 3 / 4
        val endY = (bounds.top - 200).coerceAtLeast(0)
        shell("input swipe $centerX $startY $centerX $endY 400")
        Thread.sleep(1_500L)
    }

    private fun centerCardBounds(): Rect? = centerCardNode()?.let { node ->
        Rect().also { node.getBoundsInScreen(it) }
    }

    private fun centerCardNode(): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        val candidates = mutableListOf<AccessibilityNodeInfo>()
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            val id = runCatching { node.viewIdResourceName }.getOrNull().orEmpty()
            if (id.endsWith("task_view_single")) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 500 && rect.height() > 500) candidates += node
            }
            for (index in 0 until node.childCount) {
                runCatching { node.getChild(index) }.getOrNull()?.let(pending::add)
            }
        }
        return candidates.maxByOrNull { node ->
            Rect().also { node.getBoundsInScreen(it) }.width()
        }
    }

    private fun monicaTaskIds(): Set<Int> {
        val ids = mutableSetOf<Int>()
        var inMonicaTask = false
        for (line in shell("dumpsys activity recents").lineSequence()) {
            if (line.contains("Recent #")) inMonicaTask = false
            if (line.contains("mActivityComponent=$MAIN_ACTIVITY")) inMonicaTask = true
            val match = Regex("taskId=(\\d+)").find(line)
            if (inMonicaTask && match != null) ids += match.groupValues[1].toInt()
        }
        return ids
    }

    private fun topActivityComponent(): String? {
        val line = shell("dumpsys activity activities").lineSequence()
            .firstOrNull { it.contains("topResumedActivity=") }
            ?: return null
        return Regex("topResumedActivity=ActivityRecord\\{[^}]*?\\s+([\\w.]+/[\\w.$]+)\\s")
            .find(line)
            ?.groupValues
            ?.get(1)
    }

    private fun awaitCondition(timeoutMillis: Long, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (runCatching(condition).getOrDefault(false)) return true
            Thread.sleep(100L)
        }
        return runCatching(condition).getOrDefault(false)
    }

    private fun shell(command: String): String =
        instrumentation.uiAutomation.executeShellCommand(command).use { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                .bufferedReader()
                .readText()
        }

    private fun copyFixture(name: String): File {
        val target = File(workDir, name)
        context.assets.open("kdx04/$name").use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target
    }

    private companion object {
        const val PASSWORD = "kdx02-password-fixture"
        const val MAIN_ACTIVITY_CLASS = "takagi.ru.monica.MainActivity"
        const val MAIN_ACTIVITY = "takagi.ru.monica/.MainActivity"
    }
}
