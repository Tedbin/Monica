package takagi.ru.monica.keepass.kdx07

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultHomeReadCoordinator
import takagi.ru.monica.keepass.ActiveVaultHomeReadState
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultStartCoordinator
import takagi.ru.monica.keepass.ActiveVaultStartDatabase
import takagi.ru.monica.keepass.ActiveVaultStartSourceAccess
import takagi.ru.monica.keepass.ActiveVaultStartState
import takagi.ru.monica.keepass.ActiveVaultWriteResult
import takagi.ru.monica.keepass.ActiveVaultMutation

/**
 * KDX-07 startup state machine.
 *
 * Every fixture is invented and generated through the real codec. The runtime
 * wraps the production authority, so lock/lease/revision behaviour under test
 * is the production behaviour rather than a test double.
 */
class ActiveVaultStartCoordinatorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun coordinator(runtime: Kdx07Runtime): ActiveVaultStartCoordinator =
        ActiveVaultStartCoordinator(runtime)

    private fun password(secret: String = Kdx07Runtime.PASSWORD): ActiveVaultCredential =
        ActiveVaultCredential.Password(secret)

    @Test
    fun `fresh install with no registration shows the no vault state`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        runtime.databases.clear()
        val start = coordinator(runtime)

        val state = start.refresh()

        assertEquals(ActiveVaultStartState.NoVault, state)
        assertNull(start.selectedDatabase())
        assertEquals(0, runtime.openCalls.size)
    }

    @Test
    fun `refresh selects the registered database without opening it`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)

        val state = start.refresh()

        assertTrue(state is ActiveVaultStartState.Ready)
        val ready = state as ActiveVaultStartState.Ready
        assertEquals(Kdx07Runtime.ACTIVE_ID, ready.database.databaseId)
        assertEquals(2, ready.databases.size)
        assertEquals(0, runtime.openCalls.size)
        assertFalse(runtime.authority.hasLiveSession())
    }

    @Test
    fun `successful open emits opened and publishes a live home surface`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()

        val state = start.open(password())

        assertTrue(state is ActiveVaultStartState.Opened)
        assertEquals(Kdx07Runtime.ACTIVE_ID, (state as ActiveVaultStartState.Opened).database.databaseId)
        assertTrue(runtime.authority.hasLiveSession())

        val home = ActiveVaultHomeReadCoordinator(
            hasLiveSession = { runtime.authority.hasLiveSession() },
            requestLease = {
                runtime.mainLease()?.let { ActiveVaultLeaseResult.Granted(it) }
                    ?: ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked)
            },
            createReader = { ActiveVaultContentReader(runtime.authority) },
            databaseName = { "KDX07 active" },
            readOnly = { runtime.session?.readOnly == true },
        )
        val active = home.sync()
        assertTrue(active is ActiveVaultHomeReadState.Active)
        val activeState = active as ActiveVaultHomeReadState.Active
        val rows = (home.passwordRows() as ActiveVaultReadResult.Success).value
        assertTrue(rows.any { it.title == Kdx07Runtime.ACTIVE_TITLE })
        assertFalse(activeState.readOnly)
        assertEquals(
            Kdx07Runtime.ACTIVE_ID,
            (start.consumeOpened() as ActiveVaultStartState.Ready).database.databaseId,
        )
    }

    @Test
    fun `wrong password fails closed without a session or content`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()

        val state = start.open(password("kdx07-wrong-password"))

        assertTrue(state is ActiveVaultStartState.OpenFailed)
        assertEquals(
            ActiveVaultFailure.InvalidCredential,
            (state as ActiveVaultStartState.OpenFailed).failure,
        )
        assertFalse(runtime.authority.hasLiveSession())
        assertNull(runtime.mainLease())
        assertEquals(1, runtime.openCalls.size)
    }

    @Test
    fun `failed attempt allows immediate retry with correct credential without dismissing failure`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()

        val failed = start.open(password("kdx07-wrong-password"))
        assertTrue(failed is ActiveVaultStartState.OpenFailed)

        val retried = start.open(password())
        assertTrue(retried is ActiveVaultStartState.Opened)
        assertEquals(2, runtime.openCalls.size)
        assertTrue(runtime.authority.hasLiveSession())
    }

    @Test
    fun `open with failing postSync revokes session and publishes locked failure`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()

        val failed = start.open(password(), postSync = { false })
        assertTrue(failed is ActiveVaultStartState.OpenFailed)
        assertEquals(ActiveVaultFailure.Locked, (failed as ActiveVaultStartState.OpenFailed).failure)
        assertFalse(runtime.authority.hasLiveSession())
    }

    @Test
    fun `explicit cancellation stays locked and is not reported as a failure`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()

        val state = start.open(ActiveVaultCredential.Cancelled)

        assertTrue(state is ActiveVaultStartState.Ready)
        assertFalse(runtime.authority.hasLiveSession())
        assertNull(runtime.mainLease())
    }

    @Test
    fun `cancelling an in flight open discards the late result and revokes it`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()
        var observed: ActiveVaultStartState? = null
        runtime.onOpenStarted = {
            // The authority publishes during this callback; the coordinator must
            // revoke it because the attempt was superseded.
            observed = start.cancelOpen()
        }

        val state = start.open(password())

        assertTrue(observed is ActiveVaultStartState.Ready)
        assertTrue(state is ActiveVaultStartState.Ready)
        assertFalse(runtime.authority.hasLiveSession())
        assertNull(runtime.session)
        assertTrue(runtime.lockCalls >= 2)
        assertEquals(0, start.state.value.let {
            if (it is ActiveVaultStartState.Opened) 1 else 0
        })
    }

    @Test
    fun `credential building failure is reported without calling the authority`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()

        val state = start.failCredential(ActiveVaultFailure.CredentialSourceUnavailable)

        assertTrue(state is ActiveVaultStartState.Unavailable)
        assertEquals(0, runtime.openCalls.size)
        assertFalse(runtime.authority.hasLiveSession())
        assertTrue(start.dismissFailure() is ActiveVaultStartState.Ready)
    }

    @Test
    fun `lost uri permission blocks the open and asks for re-selection`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        runtime.setAccess(Kdx07Runtime.ACTIVE_ID, ActiveVaultStartSourceAccess.PERMISSION_LOST)
        val start = coordinator(runtime)

        val state = start.refresh()

        assertTrue(state is ActiveVaultStartState.Unavailable)
        val unavailable = state as ActiveVaultStartState.Unavailable
        assertEquals(ActiveVaultStartSourceAccess.PERMISSION_LOST, unavailable.database.sourceAccess)
        assertEquals(ActiveVaultFailure.SourceUnavailable, unavailable.failure)
        // No open attempt is made against an unusable source.
        start.open(password())
        assertEquals(0, runtime.openCalls.size)
        assertFalse(runtime.authority.hasLiveSession())
    }

    @Test
    fun `missing source is reported as unavailable`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        runtime.setAccess(Kdx07Runtime.ACTIVE_ID, ActiveVaultStartSourceAccess.UNAVAILABLE)
        val start = coordinator(runtime)

        val state = start.refresh()

        assertTrue(state is ActiveVaultStartState.Unavailable)
        assertEquals(0, runtime.openCalls.size)
    }

    @Test
    fun `switching locks the previous session and invalidates its lease`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()
        start.open(password())
        val oldLease = runtime.mainLease()!!
        assertTrue(runtime.authority.list(oldLease) is ActiveVaultReadResult.Success)

        val state = start.switchTo(Kdx07Runtime.OTHER_ID)

        assertTrue(state is ActiveVaultStartState.Ready)
        assertEquals(Kdx07Runtime.OTHER_ID, (state as ActiveVaultStartState.Ready).database.databaseId)
        assertFalse(runtime.authority.hasLiveSession())
        val oldRead = runtime.authority.list(oldLease)
        assertTrue(oldRead is ActiveVaultReadResult.Failure)
        assertEquals(ActiveVaultFailure.Locked, (oldRead as ActiveVaultReadResult.Failure).failure)
        assertNull(runtime.mainLease())
        assertTrue(runtime.lockCalls >= 1)
    }

    @Test
    fun `a failed open after a switch keeps the old session unusable`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()
        start.open(password())
        val oldLease = runtime.mainLease()!!

        start.switchTo(Kdx07Runtime.OTHER_ID)
        val state = start.open(password("kdx07-wrong-password"))

        assertTrue(state is ActiveVaultStartState.OpenFailed)
        assertFalse(runtime.authority.hasLiveSession())
        assertNull(runtime.mainLease())
        assertTrue(runtime.authority.list(oldLease) is ActiveVaultReadResult.Failure)
        // Only registration metadata is carried; no row or credential survives.
        val failed = state as ActiveVaultStartState.OpenFailed
        assertEquals(Kdx07Runtime.OTHER_ID, failed.database.databaseId)
        assertFalse(failed.toString().contains(Kdx07Runtime.PASSWORD))
    }

    @Test
    fun `read only source opens but rejects writes and leaves the file unchanged`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        runtime.setReadOnly(Kdx07Runtime.OTHER_ID, true)
        val start = coordinator(runtime)
        start.refresh()
        start.switchTo(Kdx07Runtime.OTHER_ID)
        val before = runtime.otherFile.readBytes().copyOf()

        val state = start.open(password(Kdx07Runtime.OTHER_PASSWORD))

        assertTrue(state is ActiveVaultStartState.Opened)
        assertTrue(runtime.session?.readOnly == true)
        val lease = runtime.mainLease()!!
        val write = runtime.authority.write(lease, ActiveVaultMutation.Add("KDX07_DENIED"))
        assertTrue(write is ActiveVaultWriteResult.Aborted)
        assertEquals(ActiveVaultFailure.ReadOnly, (write as ActiveVaultWriteResult.Aborted).failure)
        assertTrue(before.contentEquals(runtime.otherFile.readBytes()))
    }

    @Test
    fun `late failure report revokes a published session`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()
        start.open(password())
        assertTrue(runtime.authority.hasLiveSession())

        val state = start.reportFailure(ActiveVaultFailure.CorruptedSource)

        assertTrue(state is ActiveVaultStartState.OpenFailed)
        assertFalse(runtime.authority.hasLiveSession())
        assertNull(runtime.session)
        assertNull(runtime.mainLease())
    }

    @Test
    fun `startup states never carry credential material`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        val ready = start.refresh()
        val failed = start.open(password("kdx07-wrong-password"))

        listOf(ready, failed, start.state.value).forEach { state ->
            val text = state.toString()
            assertFalse(text.contains(Kdx07Runtime.PASSWORD))
            assertFalse(text.contains("kdx07-wrong-password"))
        }
        val database = (ready as ActiveVaultStartState.Ready).database
        assertEquals(
            setOf("databaseId", "name", "readOnly", "requiresKeyFile", "sourceAccess"),
            ActiveVaultStartDatabase::class.java.declaredFields
                .map { it.name }
                .filterNot { it.startsWith("\$") }
                .toSet(),
        )
        assertFalse(database.name.contains(Kdx07Runtime.PASSWORD))
    }

    @Test
    fun `reset returns to no vault`() {
        val runtime = Kdx07Runtime(temporaryFolder)
        val start = coordinator(runtime)
        start.refresh()

        assertEquals(ActiveVaultStartState.NoVault, start.resetForTesting())
        assertNull(start.selectedDatabase())
    }
}
