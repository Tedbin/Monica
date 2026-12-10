package takagi.ru.monica.keepass.kdx06a

import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultContentReader
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultHomeReadCoordinator
import takagi.ru.monica.keepass.ActiveVaultHomeReadState
import takagi.ru.monica.keepass.ActiveVaultLease
import takagi.ru.monica.keepass.ActiveVaultLeaseResult
import takagi.ru.monica.keepass.ActiveVaultPresentationIdentity
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

class ActiveVaultHomeReadCoordinatorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `live session publishes metadata and detail then lock clears both`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        var lease: ActiveVaultLease = Kdx06aSupport.open(authority, file)
        val lockCalls = AtomicInteger()
        val coordinator = ActiveVaultHomeReadCoordinator(
            hasLiveSession = { authority.hasLiveSession() },
            requestLease = { ActiveVaultLeaseResult.Granted(lease) },
            createReader = { ActiveVaultContentReader(authority) },
            databaseName = { "KDX06A coordinator fixture" },
            lockRuntime = { lockCalls.incrementAndGet(); authority.lock() },
        )

        val active = coordinator.sync()
        assertTrue(active is ActiveVaultHomeReadState.Active)
        val rows = Kdx06aSupport.success(coordinator.passwordRows())
        assertEquals(listOf(Kdx05aFixture.PASSWORD_TITLE), rows.map { it.title })
        val handle = ActiveVaultPresentationIdentity.handleFor(
            Kdx06aSupport.key(Kdx05aFixture.PASSWORD_TITLE)
        )
        val detail = Kdx06aSupport.success(coordinator.detailView(handle))
        assertEquals(Kdx05aFixture.PASSWORD_SECRET, detail.entry.password)

        coordinator.lock()

        assertEquals(1, lockCalls.get())
        assertTrue(coordinator.state.value is ActiveVaultHomeReadState.Locked)
        Kdx06aSupport.assertFailure(ActiveVaultFailure.Locked, coordinator.passwordRows())
        Kdx06aSupport.assertFailure(ActiveVaultFailure.Locked, coordinator.detailView(handle))
        assertTrue(coordinator.sync() is ActiveVaultHomeReadState.Locked)
        assertEquals(ActiveVaultFailure.Locked, (coordinator.sync() as ActiveVaultHomeReadState.Locked).failure)
    }

    @Test
    fun `read session from a previous authority session is rebuilt without revoking the new session`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        var lease: ActiveVaultLease = Kdx06aSupport.open(authority, file)
        val lockCalls = AtomicInteger()
        val coordinator = ActiveVaultHomeReadCoordinator(
            hasLiveSession = { authority.hasLiveSession() },
            requestLease = { ActiveVaultLeaseResult.Granted(lease) },
            createReader = { ActiveVaultContentReader(authority) },
            databaseName = { "KDX06A coordinator fixture" },
            lockRuntime = { lockCalls.incrementAndGet(); authority.lock() },
            liveSessionId = { lease.sessionId },
        )

        assertTrue(coordinator.sync() is ActiveVaultHomeReadState.Active)

        // Simulate exiting with Back and reopening the same vault in the same
        // process: the old read session still holds a lease from the previous
        // authority generation.
        authority.lock()
        lease = Kdx06aSupport.open(authority, file)

        val reopened = coordinator.sync()
        assertTrue(reopened is ActiveVaultHomeReadState.Active)
        assertEquals(
            listOf(Kdx05aFixture.PASSWORD_TITLE),
            Kdx06aSupport.success(coordinator.passwordRows()).map { it.title },
        )
        assertEquals(0, lockCalls.get())
    }

    @Test
    fun `process restart has no session and never falls back to Room content`() {
        val lockCalls = AtomicInteger()
        val coordinator = ActiveVaultHomeReadCoordinator(
            hasLiveSession = { false },
            requestLease = { ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked) },
            createReader = { null },
            lockRuntime = { lockCalls.incrementAndGet() },
        )

        assertEquals(ActiveVaultHomeReadState.Inactive, coordinator.sync())
        assertTrue(coordinator.passwordRows().isEmptyFailure())
        assertTrue(coordinator.detailView(-2L).isEmptyFailure())

        // A stale presentation handle from a previous process cannot revive
        // content, and the coordinator never substitutes a Room list.
        assertEquals(ActiveVaultHomeReadState.Inactive, coordinator.sync())
        assertEquals(0, lockCalls.get())
    }

    @Test
    fun `failed explicit open records a locked state without content`() {
        val coordinator = ActiveVaultHomeReadCoordinator(
            hasLiveSession = { false },
            requestLease = { ActiveVaultLeaseResult.Failed(ActiveVaultFailure.Locked) },
            createReader = { null },
        )

        val state = coordinator.failOpen(ActiveVaultFailure.InvalidCredential)
        assertEquals(
            ActiveVaultFailure.InvalidCredential,
            (state as ActiveVaultHomeReadState.Locked).failure,
        )
        Kdx06aSupport.assertFailure(
            ActiveVaultFailure.InvalidCredential,
            coordinator.passwordRows(),
        )
        Kdx06aSupport.assertFailure(ActiveVaultFailure.InvalidCredential, coordinator.detailView(-2L))
    }

    @Test
    fun `exit revokes the runtime session and returns to inactive`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        val lease = Kdx06aSupport.open(authority, file)
        val lockCalls = AtomicInteger()
        val coordinator = ActiveVaultHomeReadCoordinator(
            hasLiveSession = { authority.hasLiveSession() },
            requestLease = { ActiveVaultLeaseResult.Granted(lease) },
            createReader = { ActiveVaultContentReader(authority) },
            lockRuntime = { lockCalls.incrementAndGet(); authority.lock() },
        )
        coordinator.sync()
        assertTrue(authority.hasLiveSession())

        assertEquals(ActiveVaultHomeReadState.Inactive, coordinator.exit())
        assertEquals(1, lockCalls.get())
        assertFalse(authority.hasLiveSession())
        assertEquals(ActiveVaultHomeReadState.Inactive, coordinator.sync())
    }

    @Test
    fun `a new session after lock is adopted only from the runtime`() {
        val authority = ActiveVaultAccessAuthority()
        val file = Kdx05aFixture.writeActive(temporaryFolder)
        var lease = Kdx06aSupport.open(authority, file)
        val coordinator = ActiveVaultHomeReadCoordinator(
            hasLiveSession = { authority.hasLiveSession() },
            requestLease = { ActiveVaultLeaseResult.Granted(lease) },
            createReader = { ActiveVaultContentReader(authority) },
            lockRuntime = { authority.lock() },
        )
        assertTrue(coordinator.sync() is ActiveVaultHomeReadState.Active)

        coordinator.lock()
        lease = Kdx06aSupport.open(authority, file)

        val reopened = coordinator.sync()
        assertTrue(reopened is ActiveVaultHomeReadState.Active)
        assertTrue(Kdx06aSupport.success(coordinator.passwordRows()).isNotEmpty())
    }

    private fun ActiveVaultHomeReadState.isEmptyFailure(): Boolean =
        this is ActiveVaultHomeReadState.Locked ||
            this == ActiveVaultHomeReadState.Inactive

    private fun <T> takagi.ru.monica.keepass.ActiveVaultReadResult<T>.isEmptyFailure(): Boolean =
        this is takagi.ru.monica.keepass.ActiveVaultReadResult.Failure
}
