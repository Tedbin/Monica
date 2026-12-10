package takagi.ru.monica.keepass.kdx04

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLifecycleCoordinator
import takagi.ru.monica.keepass.ActiveVaultLifecycleSignal
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultSession

/**
 * KDX-04-C production wiring contract.
 *
 * The background timeout now comes from the user's auto-lock setting, so zero
 * (lock immediately) and negative (never lock on background) are distinct from
 * the constructor default. The wiring log is bounded because lifecycle
 * callbacks fire for the lifetime of the process.
 */
class ActiveVaultLifecycleProviderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `zero background timeout revokes immediately and unlock does not restore`() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 60_000L,
            backgroundTimeoutMillis = 60_000L,
            backgroundTimeoutProvider = { 0L },
        )
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        val session = openPassword(authority, 301L)
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))
        assertTrue(authority.hasLiveSession())

        coordinator.onApplicationBackgrounded()

        assertFalse(authority.hasLiveSession())
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(session, Kdx04.caller()),
        )

        now += 1L
        coordinator.onApplicationForegrounded()
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
    }

    @Test
    fun `zero background timeout revokes a live IME lease when the main activity backgrounds`() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 60_000L,
            backgroundTimeoutMillis = 60_000L,
            backgroundTimeoutProvider = { 0L },
        )
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        val session = openPassword(authority, 305L)
        val lease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session = session,
                requestId = "zero-main-background",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller(),
                ttlMillis = 60_000L,
            ),
        )

        coordinator.onApplicationBackgrounded(fromVaultUnlockActivity = false)

        assertFalse(authority.hasLiveSession())
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
    }

    @Test
    fun `vault unlock activity keeps the IME handoff lease bounded by its own ttl`() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 60_000L,
            backgroundTimeoutMillis = 60_000L,
            backgroundTimeoutProvider = { 0L },
        )
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        val session = openPassword(authority, 306L)
        val lease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session = session,
                requestId = "zero-unlock-handoff",
                purpose = ActiveVaultPurpose.IME,
                caller = Kdx04.caller(),
                ttlMillis = 60_000L,
            ),
        )

        coordinator.onApplicationBackgrounded(fromVaultUnlockActivity = true)

        assertTrue(authority.hasLiveSession())
        Kdx04.assertSuccess(authority.list(lease))

        now += 60_001L
        Kdx04.assertReadFailure(ActiveVaultFailure.Expired, authority.list(lease))
        assertFalse(authority.hasLiveSession())
    }

    @Test
    fun `negative background timeout never expires the session`() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 2 * 60 * 60 * 1_000L,
            backgroundTimeoutMillis = 1_000L,
            backgroundTimeoutProvider = { -1L },
        )
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        val session = openPassword(authority, 302L)
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))

        coordinator.onApplicationBackgrounded()
        now += 30_000L

        Kdx04.assertSuccess(authority.list(lease))
        assertTrue(authority.hasLiveSession())
        coordinator.onApplicationForegrounded()
        Kdx04.assertSuccess(authority.list(lease))
    }

    @Test
    fun `provider overrides the constructor background timeout`() {
        var now = 5_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 60_000L,
            backgroundTimeoutMillis = 1L,
            backgroundTimeoutProvider = { 2_000L },
        )
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        val session = openPassword(authority, 303L)
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))

        coordinator.onApplicationBackgrounded()
        now += 1_999L
        Kdx04.assertSuccess(authority.list(lease))
        now += 1L
        Kdx04.assertReadFailure(ActiveVaultFailure.Expired, authority.list(lease))
        assertFalse(authority.hasLiveSession())
    }

    @Test
    fun `explicit lock clears the live session indicator`() {
        val authority = ActiveVaultAccessAuthority()
        val session = openPassword(authority, 304L)
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))
        assertTrue(authority.hasLiveSession())
        authority.lock()
        assertFalse(authority.hasLiveSession())
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
    }

    @Test
    fun `wiring log stays bounded while keeping the newest signals`() {
        val authority = ActiveVaultAccessAuthority()
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { 0L })

        repeat(300) {
            coordinator.onScreenUnlocked()
            coordinator.onScreenLocked()
        }

        val points = coordinator.wiringPoints()
        assertEquals(128, points.size)
        assertTrue(points.all { it.signal == ActiveVaultLifecycleSignal.SCREEN_LOCKED ||
            it.signal == ActiveVaultLifecycleSignal.SCREEN_UNLOCKED })
        assertEquals(ActiveVaultLifecycleSignal.SCREEN_LOCKED, points.last().signal)
    }

    private fun openPassword(
        authority: ActiveVaultAccessAuthority,
        databaseId: Long,
    ): ActiveVaultSession {
        val path = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        return Kdx04.assertOpened(
            authority.open(
                Kdx04.request(
                    databaseId = databaseId,
                    path = path,
                    credential = ActiveVaultCredential.Password(Kdx04.PASSWORD),
                ),
            ),
        )
    }
}
