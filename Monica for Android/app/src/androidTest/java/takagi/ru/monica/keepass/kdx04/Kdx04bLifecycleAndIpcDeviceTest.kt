package takagi.ru.monica.keepass.kdx04

import android.app.Application
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultAndroidLifecycleWiring
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultLifecycleCoordinator
import takagi.ru.monica.keepass.ActiveVaultLifecycleSignal
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultSource

/**
 * KDX-04-B device coverage.
 *
 * The lifecycle cases use the real Android runtime and file IO. The main-task
 * removal hook is driven by a test double because no production Service/Activity
 * wiring is authorized in this checkpoint; the recorded wiring point proves the
 * hook path that reached the authority. One case injects real sleep/wake key
 * events through UiAutomation so the runtime receiver, not the coordinator,
 * observes ACTION_SCREEN_OFF / ACTION_SCREEN_ON.
 *
 * The IPC cases cross a real process boundary into the test-only provider
 * declared in the androidTest manifest. They are not a production IPC design.
 * One case asks the system to force-stop the provider package, which is a
 * system-reclaim simulation: `am kill` cannot reclaim a provider process that
 * the instrumentation still holds in a foreground provider connection, and
 * LMK itself cannot be triggered deterministically from a test.
 */
@RunWith(AndroidJUnit4::class)
class Kdx04bLifecycleAndIpcDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private lateinit var workDir: File
    private lateinit var passwordFile: File
    private lateinit var otherFile: File

    @Before
    fun setUp() {
        workDir = File(targetContext.cacheDir, "kdx04b-device-${UUID.randomUUID()}")
        assertTrue(workDir.mkdirs())
        passwordFile = copyFixture("password.kdbx")
        otherFile = copyFixture("other-registered.kdbx")
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun screenLockBackgroundTimeoutAndTaskRemovalRevokeTheActiveSession() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 60_000L,
            backgroundTimeoutMillis = 5_000L,
        )
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        val wiring = ActiveVaultAndroidLifecycleWiring(coordinator)
        val application = targetContext.applicationContext as Application
        wiring.attach(application)
        wiring.registerScreenStateReceiver(targetContext)
        wiring.unregisterScreenStateReceiver(targetContext)
        wiring.detach(application)

        val session = openPassword(authority, 201L)
        val lockLease = assertGranted(authority.requestMainLease(session, caller()))
        assertSuccess(authority.list(lockLease))

        coordinator.onScreenLocked()
        assertReadFailure(ActiveVaultFailure.Locked, authority.list(lockLease))
        assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(session, caller()),
        )
        coordinator.onScreenUnlocked()
        assertReadFailure(ActiveVaultFailure.Locked, authority.list(lockLease))

        val backgroundSession = openPassword(authority, 202L)
        val backgroundLease = assertGranted(
            authority.requestMainLease(backgroundSession, caller()),
        )
        coordinator.onApplicationBackgrounded()
        now += 5_000L
        assertReadFailure(ActiveVaultFailure.Expired, authority.list(backgroundLease))
        coordinator.onApplicationForegrounded()
        assertReadFailure(ActiveVaultFailure.Expired, authority.list(backgroundLease))
        assertLeaseFailure(
            ActiveVaultFailure.Expired,
            authority.requestMainLease(backgroundSession, caller()),
        )

        val taskSession = openPassword(authority, 203L)
        val taskLease = assertGranted(authority.requestMainLease(taskSession, caller()))
        wiring.onMainTaskRemoved()
        assertReadFailure(ActiveVaultFailure.Locked, authority.list(taskLease))
        assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(taskSession, caller()),
        )

        val signals = coordinator.wiringPoints().map { it.signal }
        assertTrue(signals.contains(ActiveVaultLifecycleSignal.SCREEN_LOCKED))
        assertTrue(signals.contains(ActiveVaultLifecycleSignal.SCREEN_UNLOCKED))
        assertTrue(signals.contains(ActiveVaultLifecycleSignal.APPLICATION_BACKGROUNDED))
        assertTrue(signals.contains(ActiveVaultLifecycleSignal.APPLICATION_FOREGROUNDED))
        assertTrue(signals.contains(ActiveVaultLifecycleSignal.MAIN_TASK_REMOVED))
        assertTrue(
            coordinator.wiringPoints()
                .single { it.signal == ActiveVaultLifecycleSignal.MAIN_TASK_REMOVED }
                .hook
                .contains("onTaskRemoved"),
        )
    }

    @Test
    fun realScreenOffBroadcastRevokesAndWakeDoesNotRestoreTheSession() {
        val authority = ActiveVaultAccessAuthority()
        val coordinator = ActiveVaultLifecycleCoordinator(authority)
        val wiring = ActiveVaultAndroidLifecycleWiring(coordinator)
        val application = targetContext.applicationContext as Application

        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        Thread.sleep(300L)
        coordinator.clearWiringPoints()

        wiring.attach(application)
        wiring.registerScreenStateReceiver(targetContext)
        try {
            val session = openPassword(authority, 231L)
            val lease = assertGranted(authority.requestMainLease(session, caller()))
            assertSuccess(authority.list(lease))

            shell("input keyevent KEYCODE_SLEEP")
            if (!awaitSignal(
                    coordinator,
                    ActiveVaultLifecycleSignal.SCREEN_LOCKED,
                    6_000L,
                )
            ) {
                shell("input keyevent KEYCODE_POWER")
            }
            assertTrue(
                "real screen-off broadcast did not reach the receiver",
                awaitSignal(
                    coordinator,
                    ActiveVaultLifecycleSignal.SCREEN_LOCKED,
                    10_000L,
                ),
            )
            val lockPoint = coordinator.wiringPoints()
                .last { it.signal == ActiveVaultLifecycleSignal.SCREEN_LOCKED }
            assertTrue(lockPoint.hook.contains("ACTION_SCREEN_OFF"))
            assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
            assertLeaseFailure(
                ActiveVaultFailure.Locked,
                authority.requestMainLease(session, caller()),
            )

            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            assertTrue(
                "real screen-on broadcast did not reach the receiver",
                awaitSignal(
                    coordinator,
                    ActiveVaultLifecycleSignal.SCREEN_UNLOCKED,
                    15_000L,
                ),
            )
            assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
            assertLeaseFailure(
                ActiveVaultFailure.Locked,
                authority.requestMainLease(session, caller()),
            )
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            wiring.unregisterScreenStateReceiver(targetContext)
            wiring.detach(application)
        }
    }

    @Test
    fun systemForceStoppedProviderProcessCancelsLeaseAndRestartsWithNewIdentity() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority, 241L)
        val agent = Kdx04bMainProcessAgent(authority, session)
        bindAgent(agent)

        val before = providerCall(Kdx04bIpcProtocol.METHOD_STATUS, Bundle())
        val beforePid = before.getInt("providerPid")
        val beforeNonce = requireNotNull(before.getString("processNonce"))
        assertNotEquals(Process.myPid(), beforePid)

        val lease = requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_REQUEST_LEASE,
                Bundle().apply {
                    putString(Kdx04bIpcProtocol.KEY_REQUEST_ID, "ipc-system-kill-1")
                    putString(Kdx04bIpcProtocol.KEY_PURPOSE, "AUTOFILL")
                },
            ),
        )
        val leaseId = requireNotNull(lease.getString(Kdx04bIpcProtocol.KEY_LEASE_ID))
        requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_READ,
                Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, leaseId) },
            ),
        )

        shell("am force-stop ${context.packageName}")
        assertTrue(
            "system force-stop did not reach the provider process",
            agent.awaitProviderDeath(20_000L),
        )
        assertTrue(agent.providerDeathCount >= 1)

        val restarted = waitForRestartedProvider(beforePid)
        assertNotEquals(beforePid, restarted.getInt("providerPid"))
        assertNotEquals(beforeNonce, requireNotNull(restarted.getString("processNonce")))

        bindAgent(agent)
        assertEquals(
            ActiveVaultFailure.RequestCancelled.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_READ,
                    Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, leaseId) },
                ),
            ),
        )
        assertEquals(
            ActiveVaultFailure.RequestIdReused.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_REQUEST_LEASE,
                    Bundle().apply {
                        putString(Kdx04bIpcProtocol.KEY_REQUEST_ID, "ipc-system-kill-1")
                        putString(Kdx04bIpcProtocol.KEY_PURPOSE, "AUTOFILL")
                    },
                ),
            ),
        )

        val fresh = requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_REQUEST_LEASE,
                Bundle().apply {
                    putString(Kdx04bIpcProtocol.KEY_REQUEST_ID, "ipc-system-kill-2")
                    putString(Kdx04bIpcProtocol.KEY_PURPOSE, "AUTOFILL")
                },
            ),
        )
        val freshLeaseId = requireNotNull(fresh.getString(Kdx04bIpcProtocol.KEY_LEASE_ID))
        val freshRead = requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_READ,
                Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, freshLeaseId) },
            ),
        )
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            freshRead.getStringArray(Kdx04bIpcProtocol.KEY_TITLES)!!.toList(),
        )

        authority.lock()
        assertEquals(
            ActiveVaultFailure.Locked.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_READ,
                    Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, freshLeaseId) },
                ),
            ),
        )
    }

    @Test
    fun independentProcessGetsScopedLeaseAndMainLockRejectsOldAndLateReads() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority, 211L)
        val agent = Kdx04bMainProcessAgent(authority, session)
        bindAgent(agent)

        val providerStatus = providerCall(Kdx04bIpcProtocol.METHOD_STATUS, Bundle())
        val providerPid = providerStatus.getInt("providerPid")
        val providerUid = providerStatus.getInt("providerUid")
        val processNonce = requireNotNull(providerStatus.getString("processNonce"))
        assertNotEquals(Process.myPid(), providerPid)
        assertNotEquals(Process.myUid(), providerUid)
        assertTrue(providerCallStatus(providerStatus))
        assertTrue(providerStatus.getString("processName").orEmpty().contains(":kdx04b_authority"))
        assertTrue(providerStatus.getBoolean("agentBound"))

        val lease = requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_REQUEST_LEASE,
                Bundle().apply {
                    putString(Kdx04bIpcProtocol.KEY_REQUEST_ID, "ipc-request-1")
                    putString(Kdx04bIpcProtocol.KEY_PURPOSE, "AUTOFILL")
                },
            ),
        )
        val leaseId = requireNotNull(lease.getString(Kdx04bIpcProtocol.KEY_LEASE_ID))
        val firstRead = requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_READ,
                Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, leaseId) },
            ),
        )
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            firstRead.getStringArray(Kdx04bIpcProtocol.KEY_TITLES)!!.toList(),
        )

        requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_COMPLETE,
                Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, leaseId) },
            ),
        )
        assertEquals(
            ActiveVaultFailure.RequestCompleted.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_READ,
                    Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, leaseId) },
                ),
            ),
        )
        assertEquals(
            ActiveVaultFailure.RequestIdReused.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_REQUEST_LEASE,
                    Bundle().apply {
                        putString(Kdx04bIpcProtocol.KEY_REQUEST_ID, "ipc-request-1")
                        putString(Kdx04bIpcProtocol.KEY_PURPOSE, "AUTOFILL")
                    },
                ),
            ),
        )
        assertEquals(
            ActiveVaultFailure.RequestCompleted.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_COMPLETE,
                    Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, leaseId) },
                ),
            ),
        )

        val lateLease = requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_REQUEST_LEASE,
                Bundle().apply {
                    putString(Kdx04bIpcProtocol.KEY_REQUEST_ID, "ipc-late-1")
                    putString(Kdx04bIpcProtocol.KEY_PURPOSE, "AUTOFILL")
                },
            ),
        )
        val lateLeaseId = requireNotNull(
            lateLease.getString(Kdx04bIpcProtocol.KEY_LEASE_ID),
        )
        val lateBundle = AtomicReference<Bundle>()
        var published = listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA")
        val lateReader = Thread {
            val result = providerCall(
                Kdx04bIpcProtocol.METHOD_READ_LATE,
                Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, lateLeaseId) },
            )
            if (providerCallStatus(result)) {
                published = result.getStringArray(Kdx04bIpcProtocol.KEY_TITLES)!!.toList()
            }
            lateBundle.set(result)
        }
        lateReader.start()
        assertTrue(
            "late read did not reach the publish gate",
            agent.awaitLateReadStarted(15_000L),
        )

        authority.lock()
        val otherSession = openPassword(authority, 212L, otherFile, OTHER)
        val otherLease = assertGranted(authority.requestMainLease(otherSession, caller()))
        published = assertSuccess(authority.list(otherLease)).map { it.title }
        assertEquals(listOf("KDX02_OTHER_DB_ENTRY"), published)

        agent.releaseLateRead()
        lateReader.join(15_000L)
        assertTrue("late reader did not finish", !lateReader.isAlive)
        assertEquals(
            ActiveVaultFailure.Locked.name,
            failureOf(requireNotNull(lateBundle.get())),
        )
        assertEquals(listOf("KDX02_OTHER_DB_ENTRY"), published)
        assertEquals(
            ActiveVaultFailure.Locked.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_READ,
                    Bundle().apply {
                        putString(Kdx04bIpcProtocol.KEY_LEASE_ID, lateLeaseId)
                    },
                ),
            ),
        )
        assertEquals(
            ActiveVaultFailure.Locked.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_COMPLETE,
                    Bundle().apply {
                        putString(Kdx04bIpcProtocol.KEY_LEASE_ID, lateLeaseId)
                    },
                ),
            ),
        )
        assertNotEquals(providerPid, Process.myPid())
        assertNotNull(processNonce)
    }

    @Test
    fun independentProcessDeathCancelsLeaseAndRestartChangesPid() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority, 221L)
        val agent = Kdx04bMainProcessAgent(authority, session)
        bindAgent(agent)

        val before = providerCall(Kdx04bIpcProtocol.METHOD_STATUS, Bundle())
        val beforePid = before.getInt("providerPid")
        val beforeNonce = requireNotNull(before.getString("processNonce"))

        val lease = requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_REQUEST_LEASE,
                Bundle().apply {
                    putString(Kdx04bIpcProtocol.KEY_REQUEST_ID, "ipc-death-1")
                    putString(Kdx04bIpcProtocol.KEY_PURPOSE, "AUTOFILL")
                },
            ),
        )
        val leaseId = requireNotNull(lease.getString(Kdx04bIpcProtocol.KEY_LEASE_ID))
        requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_READ,
                Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, leaseId) },
            ),
        )

        requireSuccess(providerCall(Kdx04bIpcProtocol.METHOD_DIE, Bundle()))
        assertTrue("provider death was not observed", agent.awaitProviderDeath(15_000L))
        assertTrue(agent.providerDeathCount >= 1)

        val restarted = waitForRestartedProvider(beforePid)
        val afterPid = restarted.getInt("providerPid")
        val afterNonce = requireNotNull(restarted.getString("processNonce"))
        assertNotEquals(beforePid, afterPid)
        assertNotEquals(beforeNonce, afterNonce)
        assertNotEquals(Process.myPid(), afterPid)

        bindAgent(agent)
        assertEquals(
            ActiveVaultFailure.RequestCancelled.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_READ,
                    Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, leaseId) },
                ),
            ),
        )
        assertEquals(
            ActiveVaultFailure.RequestIdReused.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_REQUEST_LEASE,
                    Bundle().apply {
                        putString(Kdx04bIpcProtocol.KEY_REQUEST_ID, "ipc-death-1")
                        putString(Kdx04bIpcProtocol.KEY_PURPOSE, "AUTOFILL")
                    },
                ),
            ),
        )

        val fresh = requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_REQUEST_LEASE,
                Bundle().apply {
                    putString(Kdx04bIpcProtocol.KEY_REQUEST_ID, "ipc-death-2")
                    putString(Kdx04bIpcProtocol.KEY_PURPOSE, "AUTOFILL")
                },
            ),
        )
        val freshLeaseId = requireNotNull(fresh.getString(Kdx04bIpcProtocol.KEY_LEASE_ID))
        val freshRead = requireSuccess(
            providerCall(
                Kdx04bIpcProtocol.METHOD_READ,
                Bundle().apply { putString(Kdx04bIpcProtocol.KEY_LEASE_ID, freshLeaseId) },
            ),
        )
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            freshRead.getStringArray(Kdx04bIpcProtocol.KEY_TITLES)!!.toList(),
        )

        authority.lock()
        assertEquals(
            ActiveVaultFailure.Locked.name,
            failureOf(
                providerCall(
                    Kdx04bIpcProtocol.METHOD_READ,
                    Bundle().apply {
                        putString(Kdx04bIpcProtocol.KEY_LEASE_ID, freshLeaseId)
                    },
                ),
            ),
        )
    }

    private fun shell(command: String): String {
        val descriptor = instrumentation.uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
            return stream.readBytes().toString(Charsets.UTF_8)
        }
    }

    private fun awaitSignal(
        coordinator: ActiveVaultLifecycleCoordinator,
        signal: ActiveVaultLifecycleSignal,
        timeoutMillis: Long,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (coordinator.wiringPoints().any { it.signal == signal }) {
                return true
            }
            Thread.sleep(50L)
        }
        return false
    }

    private fun bindAgent(agent: Kdx04bMainProcessAgent) {
        val result = providerCall(
            Kdx04bIpcProtocol.METHOD_BIND_AGENT,
            Bundle().apply { putBinder(Kdx04bIpcProtocol.KEY_AGENT, agent.binder) },
        )
        assertTrue(providerCallStatus(result))
        assertTrue(result.getBoolean("agentBound"))
    }

    private fun waitForRestartedProvider(previousPid: Int): Bundle {
        val deadline = System.currentTimeMillis() + 20_000L
        var lastFailure: Exception? = null
        while (System.currentTimeMillis() < deadline) {
            try {
                val status = providerCall(Kdx04bIpcProtocol.METHOD_STATUS, Bundle())
                if (status.getInt("providerPid") != previousPid) {
                    return status
                }
            } catch (exception: Exception) {
                lastFailure = exception
            }
            Thread.sleep(100L)
        }
        throw AssertionError("provider did not restart with a new pid", lastFailure)
    }

    private fun providerCall(method: String, extras: Bundle): Bundle =
        requireNotNull(
            context.contentResolver.call(providerUri(), method, null, extras),
        ) { "provider returned no bundle for $method" }

    private fun providerUri(): Uri =
        Uri.parse("content://${context.packageName}${Kdx04bTestAuthorityProvider.AUTHORITY_SUFFIX}")

    private fun providerCallStatus(bundle: Bundle): Boolean =
        bundle.getString(Kdx04bIpcProtocol.KEY_STATUS) == Kdx04bIpcProtocol.STATUS_OK

    private fun requireSuccess(bundle: Bundle): Bundle {
        if (!providerCallStatus(bundle)) {
            throw AssertionError("provider failure: ${bundle.getString(Kdx04bIpcProtocol.KEY_FAILURE)}")
        }
        return bundle
    }

    private fun failureOf(bundle: Bundle): String? =
        bundle.getString(Kdx04bIpcProtocol.KEY_FAILURE)

    private fun openPassword(
        authority: ActiveVaultAccessAuthority,
        databaseId: Long,
        file: File = passwordFile,
        password: String = PASSWORD,
    ): ActiveVaultSession = assertOpened(
        authority.open(
            ActiveVaultOpenRequest(
                source = ActiveVaultSource(
                    databaseId = databaseId,
                    sourceId = file.name,
                    bytesReader = { readBytesOrNull(file) },
                ),
                credential = ActiveVaultCredential.Password(password),
            ),
        ),
    )

    private fun copyFixture(name: String): File {
        val target = File(workDir, name)
        context.assets.open("kdx04/$name").use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target
    }

    private fun readBytesOrNull(file: File): ByteArray? =
        try {
            file.readBytes()
        } catch (_: IOException) {
            null
        }

    private fun caller(): ActiveVaultCaller =
        ActiveVaultCaller("home", "takagi.ru.monica")

    private fun assertOpened(result: ActiveVaultOpenResult): ActiveVaultSession =
        when (result) {
            is ActiveVaultOpenResult.Opened -> result.session
            is ActiveVaultOpenResult.Failed -> error("Expected open success, got ${result.failure}")
        }

    private fun assertGranted(result: ActiveVaultLeaseResult): ActiveVaultLease =
        when (result) {
            is ActiveVaultLeaseResult.Granted -> result.lease
            is ActiveVaultLeaseResult.Failed -> error("Expected lease success, got ${result.failure}")
        }

    private fun assertLeaseFailure(expected: ActiveVaultFailure, result: ActiveVaultLeaseResult) {
        when (result) {
            is ActiveVaultLeaseResult.Granted -> error("Expected $expected, got granted lease")
            is ActiveVaultLeaseResult.Failed -> assertEquals(expected, result.failure)
        }
    }

    private fun <T> assertSuccess(result: ActiveVaultReadResult<T>): T =
        when (result) {
            is ActiveVaultReadResult.Success -> result.value
            is ActiveVaultReadResult.Failure -> error("Expected read success, got ${result.failure}")
        }

    private fun assertReadFailure(expected: ActiveVaultFailure, result: ActiveVaultReadResult<*>) {
        when (result) {
            is ActiveVaultReadResult.Success -> error("Expected $expected, got content")
            is ActiveVaultReadResult.Failure -> assertEquals(expected, result.failure)
        }
    }

    private companion object {
        const val PASSWORD = "kdx02-password-fixture"
        const val OTHER = "kdx02-other-passphrase"
    }
}
