package takagi.ru.monica.keepass.kdx04

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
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
import takagi.ru.monica.keepass.ActiveVaultCaller
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultIpcProtocol
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultOpenRequest
import takagi.ru.monica.keepass.ActiveVaultOpenResult
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReaderService
import takagi.ru.monica.keepass.ActiveVaultRuntime
import takagi.ru.monica.keepass.ActiveVaultSession
import takagi.ru.monica.keepass.ActiveVaultSource

/**
 * KDX-04-C device acceptance for the production wiring and IPC.
 *
 * The instrumentation runs in the main process, which owns [ActiveVaultRuntime].
 * The debug-only [Kdx04cClientService] runs in the real `:ime` process, so every
 * lease crosses an actual process boundary through the non-exported
 * [ActiveVaultReaderService]. User-presence grants are minted only by the test
 * calling [ActiveVaultRuntime.issueGrant] in the main process; the IPC surface
 * itself can never mint one.
 */
@RunWith(AndroidJUnit4::class)
class Kdx04cRuntimeAndIpcDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.context
    private val targetContext = instrumentation.targetContext
    private lateinit var workDir: File
    private lateinit var passwordFile: File
    private val links = mutableListOf<ClientLink>()

    @Before
    fun setUp() {
        ActiveVaultRuntime.lock()
        workDir = File(targetContext.cacheDir, "kdx04c-device-${UUID.randomUUID()}")
        assertTrue(workDir.mkdirs())
        passwordFile = copyFixture("password.kdbx")
    }

    @After
    fun tearDown() {
        links.forEach { it.close() }
        links.clear()
        ActiveVaultRuntime.lock()
        workDir.deleteRecursively()
    }

    @Test
    fun mainProcessOwnsRuntimeAndImeProcessBorrowsLeaseOverProductionAidl() {
        assertRuntimeOwnedByMainProcess()
        openVault(401L)

        val link = newLink()
        val status = link.call(Kdx04cClientService.CMD_STATUS)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(status))
        val clientPid = status.getInt(Kdx04cClientService.KEY_CLIENT_PID)
        assertNotEquals(Process.myPid(), clientPid)
        assertEquals(Process.myUid(), status.getInt(Kdx04cClientService.KEY_CLIENT_UID))
        assertTrue(
            status.getString(Kdx04cClientService.KEY_CLIENT_PROCESS_NAME).orEmpty()
                .endsWith(":ime"),
        )
        assertFalse(status.getBoolean(Kdx04cClientService.KEY_CLIENT_RUNTIME_OWNER))
        assertTrue(status.getBoolean(Kdx04cClientService.KEY_CLIENT_RUNTIME_INITIALIZED))
        assertTrue(status.getBoolean(Kdx04cClientService.KEY_CLIENT_CONNECTED))

        val grant = requireNotNull(
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME),
        ) { "main process did not mint a grant" }
        val opened = requestLease(link, grant, ActiveVaultPurpose.IME)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(opened))
        val leaseId = requireNotNull(opened.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))
        assertNotNull(opened.getString(ActiveVaultIpcProtocol.KEY_REQUEST_ID))
        assertTrue(opened.getLong(ActiveVaultIpcProtocol.KEY_EXPIRES_IN_MS) > 0L)

        val listed = link.call(
            Kdx04cClientService.CMD_LIST,
            leaseArgs(leaseId),
        )
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(listed))
        val entries = entriesOf(listed)
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            entries.map { it.getString(ActiveVaultIpcProtocol.KEY_TITLE) },
        )
        val alpha = requireNotNull(
            entries.firstOrNull {
                it.getString(ActiveVaultIpcProtocol.KEY_TITLE) == "KDX02_ACTIVE_ALPHA"
            },
        )
        assertEquals(
            "KDX02_ACTIVE_USER_ALPHA",
            alpha.getString(ActiveVaultIpcProtocol.KEY_USER_NAME),
        )
        assertNull(
            "list must not expose secrets",
            alpha.getString(ActiveVaultIpcProtocol.KEY_PASSWORD),
        )

        val searched = link.call(
            Kdx04cClientService.CMD_SEARCH,
            leaseArgs(leaseId).apply {
                putString(ActiveVaultIpcProtocol.KEY_QUERY, "BETA")
            },
        )
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(searched))
        assertEquals(
            listOf("KDX02_ACTIVE_BETA"),
            entriesOf(searched).map { it.getString(ActiveVaultIpcProtocol.KEY_TITLE) },
        )

        val detail = link.call(
            Kdx04cClientService.CMD_DETAIL,
            leaseArgs(leaseId).apply {
                putString(
                    ActiveVaultIpcProtocol.KEY_ENTRY_UUID,
                    alpha.getString(ActiveVaultIpcProtocol.KEY_UUID),
                )
            },
        )
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(detail))
        val entry = requireNotNull(detail.getBundle(ActiveVaultIpcProtocol.KEY_ENTRY))
        assertEquals("kdx02-entry-secret-alpha", entry.getString(ActiveVaultIpcProtocol.KEY_PASSWORD))
        assertEquals("KDX02_ACTIVE_NOTE_ALPHA", entry.getString(ActiveVaultIpcProtocol.KEY_NOTES))

        val completed = link.call(Kdx04cClientService.CMD_COMPLETE, leaseArgs(leaseId))
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(completed))
        val afterComplete = link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))
        assertEquals(ActiveVaultIpcProtocol.CODE_UNKNOWN_LEASE, code(afterComplete))

        val reusedGrant = requestLease(link, grant, ActiveVaultPurpose.IME)
        assertEquals(ActiveVaultIpcProtocol.CODE_GRANT_INVALID, code(reusedGrant))

        val secondGrant = requireNotNull(
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME),
        )
        val secondLease = requestLease(link, secondGrant, ActiveVaultPurpose.IME)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(secondLease))
        val secondLeaseId =
            requireNotNull(secondLease.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))
        ActiveVaultRuntime.lock()
        assertEquals(
            ActiveVaultIpcProtocol.CODE_LOCKED,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(secondLeaseId))),
        )
        assertLeaseCount(0)
    }

    @Test
    fun grantIsSingleUseAndRejectsTheWrongPurposeWithoutBeingBurned() {
        assertRuntimeOwnedByMainProcess()
        openVault(402L)

        val link = newLink()
        val clientPid = link.call(Kdx04cClientService.CMD_STATUS)
            .getInt(Kdx04cClientService.KEY_CLIENT_PID)

        val homeGrant = ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.HOME)
        assertEquals(null, homeGrant)
        val invalidPidGrant = ActiveVaultRuntime.issueGrant(0, ActiveVaultPurpose.IME)
        assertEquals(null, invalidPidGrant)

        val grant = requireNotNull(
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME),
        )
        val wrongPurpose = requestLease(link, grant, ActiveVaultPurpose.AUTOFILL)
        assertEquals(ActiveVaultIpcProtocol.CODE_GRANT_INVALID, code(wrongPurpose))

        val rightPurpose = requestLease(link, grant, ActiveVaultPurpose.IME)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(rightPurpose))
        val leaseId = requireNotNull(rightPurpose.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))

        val secondUse = requestLease(link, grant, ActiveVaultPurpose.IME)
        assertEquals(ActiveVaultIpcProtocol.CODE_GRANT_INVALID, code(secondUse))

        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_CANCEL, leaseArgs(leaseId))),
        )
        assertLeaseCount(0)
    }

    @Test
    fun mainTaskRemovalRevokesCrossProcessLeasesAndBlocksNewGrants() {
        assertRuntimeOwnedByMainProcess()
        openVault(403L)

        val link = newLink()
        val clientPid = link.call(Kdx04cClientService.CMD_STATUS)
            .getInt(Kdx04cClientService.KEY_CLIENT_PID)
        val grant = requireNotNull(
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME),
        )
        val lease = requestLease(link, grant, ActiveVaultPurpose.IME)
        val leaseId = requireNotNull(lease.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )

        ActiveVaultRuntime.onMainTaskRemoved()

        assertFalse(ActiveVaultRuntime.hasActiveSession())
        assertEquals(
            ActiveVaultIpcProtocol.CODE_LOCKED,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )
        assertEquals(
            null,
            ActiveVaultRuntime.issueGrant(clientPid, ActiveVaultPurpose.IME),
        )
        assertLeaseCount(0)
    }

    @Test
    fun clientProcessDeathCancelsItsLeaseAndDoesNotReviveTheGrant() {
        assertRuntimeOwnedByMainProcess()
        openVault(404L)

        val link = newLink()
        val status = link.call(Kdx04cClientService.CMD_STATUS)
        val firstPid = status.getInt(Kdx04cClientService.KEY_CLIENT_PID)
        val grant = requireNotNull(
            ActiveVaultRuntime.issueGrant(firstPid, ActiveVaultPurpose.IME),
        )
        val lease = requestLease(link, grant, ActiveVaultPurpose.IME)
        val leaseId = requireNotNull(lease.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))
        val requestId = requireNotNull(lease.getString(ActiveVaultIpcProtocol.KEY_REQUEST_ID))
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_LIST, leaseArgs(leaseId))),
        )
        assertTrue(ActiveVaultReaderService.debugLeaseCount() >= 1)

        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(link.call(Kdx04cClientService.CMD_DIE)),
        )
        assertTrue("client process death was not observed", link.awaitDisconnected(15_000L))
        link.close()
        links.remove(link)
        assertLeaseCount(0)

        when (
            val mainProbe = ActiveVaultRuntime.requestScopedLease(
                requestId = requestId,
                purpose = ActiveVaultPurpose.IME,
                caller = ActiveVaultCaller("main-probe", targetContext.packageName),
            )
        ) {
            is ActiveVaultLeaseResult.Granted ->
                error("server-issued request id was reused after client death")
            is ActiveVaultLeaseResult.Failed -> assertEquals(
                ActiveVaultFailure.RequestIdReused,
                mainProbe.failure,
            )
        }

        val restarted = newLink()
        val restartedStatus = restarted.call(Kdx04cClientService.CMD_STATUS)
        val secondPid = restartedStatus.getInt(Kdx04cClientService.KEY_CLIENT_PID)
        assertNotEquals(firstPid, secondPid)
        assertEquals(
            ActiveVaultIpcProtocol.CODE_UNKNOWN_LEASE,
            code(
                restarted.call(
                    Kdx04cClientService.CMD_LIST,
                    leaseArgs(leaseId),
                ),
            ),
        )

        val freshGrant = requireNotNull(
            ActiveVaultRuntime.issueGrant(secondPid, ActiveVaultPurpose.IME),
        )
        val freshLease = requestLease(restarted, freshGrant, ActiveVaultPurpose.IME)
        assertEquals(ActiveVaultIpcProtocol.CODE_OK, code(freshLease))
        val freshLeaseId =
            requireNotNull(freshLease.getString(ActiveVaultIpcProtocol.KEY_LEASE_ID))
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(restarted.call(Kdx04cClientService.CMD_LIST, leaseArgs(freshLeaseId))),
        )
        assertEquals(
            ActiveVaultIpcProtocol.CODE_OK,
            code(restarted.call(Kdx04cClientService.CMD_COMPLETE, leaseArgs(freshLeaseId))),
        )
        assertLeaseCount(0)
    }

    @Test
    fun realScreenOffRevokesTheProductionRuntimeSessionWithoutRestore() {
        assertRuntimeOwnedByMainProcess()
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        Thread.sleep(300L)

        openVault(405L)
        assertTrue(ActiveVaultRuntime.hasActiveSession())

        shell("input keyevent KEYCODE_SLEEP")
        if (!awaitNoSession(6_000L)) {
            shell("input keyevent KEYCODE_POWER")
        }
        assertTrue(
            "real screen-off did not reach the production lifecycle receiver",
            awaitNoSession(10_000L),
        )

        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        Thread.sleep(1_000L)
        assertFalse(
            "device unlock must not restore the revoked session",
            ActiveVaultRuntime.hasActiveSession(),
        )

        openVault(406L)
        assertTrue(ActiveVaultRuntime.hasActiveSession())
        ActiveVaultRuntime.lock()
    }

    private fun assertRuntimeOwnedByMainProcess() {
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

    private fun openVault(databaseId: Long): ActiveVaultSession {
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
        return when (result) {
            is ActiveVaultOpenResult.Opened -> result.session
            is ActiveVaultOpenResult.Failed ->
                error("runtime open failed: ${result.failure}")
        }
    }

    private fun newLink(): ClientLink = ClientLink().also {
        links += it
        it.bind()
        it.awaitReaderReady(15_000L)
    }

    private fun requestLease(
        link: ClientLink,
        grant: String,
        purpose: ActiveVaultPurpose,
    ): Bundle = link.call(
        Kdx04cClientService.CMD_REQUEST_LEASE,
        Bundle().apply {
            putString(ActiveVaultIpcProtocol.KEY_GRANT_HANDLE, grant)
            putString(ActiveVaultIpcProtocol.KEY_PURPOSE, purpose.name)
        },
    )

    private fun leaseArgs(leaseId: String): Bundle =
        Bundle().apply { putString(ActiveVaultIpcProtocol.KEY_LEASE_ID, leaseId) }

    private fun code(bundle: Bundle): Int =
        bundle.getInt(ActiveVaultIpcProtocol.KEY_CODE, Int.MIN_VALUE)

    private fun entriesOf(bundle: Bundle): List<Bundle> {
        @Suppress("DEPRECATION")
        return bundle.getParcelableArrayList<Bundle>(ActiveVaultIpcProtocol.KEY_ENTRIES)
            .orEmpty()
    }

    private fun assertLeaseCount(expected: Int) {
        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline) {
            if (ActiveVaultReaderService.debugLeaseCount() == expected) return
            Thread.sleep(50L)
        }
        assertEquals(expected, ActiveVaultReaderService.debugLeaseCount())
    }

    private fun awaitNoSession(timeoutMillis: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            if (!ActiveVaultRuntime.hasActiveSession()) return true
            Thread.sleep(50L)
        }
        return false
    }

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
        private val disconnected = CountDownLatch(1)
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
                disconnected.countDown()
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

        fun awaitDisconnected(timeoutMillis: Long): Boolean =
            disconnected.await(timeoutMillis, TimeUnit.MILLISECONDS)

        fun awaitReaderReady(timeoutMillis: Long): Bundle {
            val deadline = System.currentTimeMillis() + timeoutMillis
            var last: Bundle? = null
            while (System.currentTimeMillis() < deadline) {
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
    }
}
