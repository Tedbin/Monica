package takagi.ru.monica.keepass.kdx04

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultLifecycleCoordinator
import takagi.ru.monica.keepass.ActiveVaultLifecycleSignal
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultReadResult
import takagi.ru.monica.keepass.ActiveVaultSession

/**
 * KDX-04-B module-level lifecycle contract.
 *
 * Screen lock, background timeout, task removal, process restart, late
 * publication and cross-vault request reuse are driven through the same public
 * entry points the future platform wiring will call. No test inspects private
 * fields or helper call counts.
 */
class ActiveVaultLifecycleTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `screen lock revokes session leases and unlock does not restore them`() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(clock = { now })
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        val session = openPassword(authority, databaseId = 91L)
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))
        Kdx04.assertSuccess(authority.list(lease))

        coordinator.onScreenLocked()

        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.detail(lease, Kdx04.entryUuid("KDX02_ACTIVE_ALPHA")),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(session, Kdx04.caller()),
        )
        val lockedPoint = coordinator.wiringPoints().single()
        assertEquals(ActiveVaultLifecycleSignal.SCREEN_LOCKED, lockedPoint.signal)
        assertTrue(lockedPoint.hook.contains("ACTION_SCREEN_OFF"))

        coordinator.onScreenUnlocked()
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(lease))
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(session, Kdx04.caller()),
        )
        assertEquals(
            listOf(
                ActiveVaultLifecycleSignal.SCREEN_LOCKED,
                ActiveVaultLifecycleSignal.SCREEN_UNLOCKED,
            ),
            coordinator.wiringPoints().map { it.signal },
        )

        val reopened = openPassword(authority, databaseId = 92L)
        assertNotEquals(session.lockGeneration, reopened.lockGeneration)
        val reopenedLease = Kdx04.assertGranted(
            authority.requestMainLease(reopened, Kdx04.caller()),
        )
        assertEquals(
            listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"),
            Kdx04.assertSuccess(authority.list(reopenedLease)).map { it.title },
        )
    }

    @Test
    fun `background timeout expires sessions leases and requests at the deadline`() {
        var now = 10_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 60_000L,
            backgroundTimeoutMillis = 5_000L,
        )
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        val session = openPassword(authority, databaseId = 93L)
        val mainLease = Kdx04.assertGranted(
            authority.requestMainLease(session, Kdx04.caller()),
        )
        val requestLease = Kdx04.assertGranted(
            authority.requestScopedLease(
                session,
                requestId = "request-background-timeout",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller("autofill"),
            ),
        )
        Kdx04.assertSuccess(authority.list(mainLease))
        Kdx04.assertSuccess(authority.list(requestLease))

        coordinator.onApplicationBackgrounded()
        now += 4_999L
        Kdx04.assertSuccess(authority.list(mainLease))
        Kdx04.assertSuccess(authority.list(requestLease))

        now += 1L
        Kdx04.assertReadFailure(ActiveVaultFailure.Expired, authority.list(mainLease))
        Kdx04.assertReadFailure(ActiveVaultFailure.Expired, authority.list(requestLease))
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Expired,
            authority.requestMainLease(session, Kdx04.caller()),
        )
        Kdx04.assertEndFailure(
            ActiveVaultFailure.Expired,
            authority.completeRequest(requestLease),
        )

        coordinator.onApplicationForegrounded()
        Kdx04.assertReadFailure(ActiveVaultFailure.Expired, authority.list(mainLease))
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Expired,
            authority.requestMainLease(session, Kdx04.caller()),
        )
        assertEquals(
            listOf(
                ActiveVaultLifecycleSignal.APPLICATION_BACKGROUNDED,
                ActiveVaultLifecycleSignal.APPLICATION_FOREGROUNDED,
            ),
            coordinator.wiringPoints().map { it.signal },
        )

        val reopened = openPassword(authority, databaseId = 94L)
        Kdx04.assertSuccess(
            authority.list(
                Kdx04.assertGranted(authority.requestMainLease(reopened, Kdx04.caller())),
            ),
        )
    }

    @Test
    fun `foreground within the window keeps the session and re-arms correctly`() {
        var now = 0L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 60_000L,
            backgroundTimeoutMillis = 10_000L,
        )
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        val session = openPassword(authority, databaseId = 95L)
        val lease = Kdx04.assertGranted(authority.requestMainLease(session, Kdx04.caller()))

        now = 1_000L
        coordinator.onApplicationBackgrounded()
        now = 5_000L
        coordinator.onApplicationForegrounded()
        Kdx04.assertSuccess(authority.list(lease))

        now = 9_000L
        coordinator.onApplicationBackgrounded()
        now = 18_999L
        Kdx04.assertSuccess(authority.list(lease))
        now = 19_000L
        Kdx04.assertReadFailure(ActiveVaultFailure.Expired, authority.list(lease))
    }

    @Test
    fun `main task removal and process restart hooks revoke and are recorded`() {
        val removalAuthority = ActiveVaultAccessAuthority()
        val removalCoordinator = ActiveVaultLifecycleCoordinator(removalAuthority)
        val removalSession = openPassword(removalAuthority, databaseId = 96L)
        val removalLease = Kdx04.assertGranted(
            removalAuthority.requestMainLease(removalSession, Kdx04.caller()),
        )
        removalCoordinator.onMainTaskRemoved()
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, removalAuthority.list(removalLease))
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            removalAuthority.requestMainLease(removalSession, Kdx04.caller()),
        )
        val removalPoint = removalCoordinator.wiringPoints().single()
        assertEquals(ActiveVaultLifecycleSignal.MAIN_TASK_REMOVED, removalPoint.signal)
        assertTrue(removalPoint.hook.contains("onTaskRemoved"))

        val restartAuthority = ActiveVaultAccessAuthority()
        val restartCoordinator = ActiveVaultLifecycleCoordinator(restartAuthority)
        val restartSession = openPassword(restartAuthority, databaseId = 97L)
        val restartLease = Kdx04.assertGranted(
            restartAuthority.requestMainLease(restartSession, Kdx04.caller()),
        )
        restartCoordinator.onProcessRestarted()
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, restartAuthority.list(restartLease))
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            restartAuthority.requestMainLease(restartSession, Kdx04.caller()),
        )
        assertEquals(
            ActiveVaultLifecycleSignal.PROCESS_RESTARTED,
            restartCoordinator.wiringPoints().single().signal,
        )
    }

    @Test
    fun `late read publication after screen lock never overwrites the new vault result`() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(clock = { now })
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        val passwordPath = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val otherPath = Kdx04.writeFixture(temporaryFolder, "other-registered.kdbx")

        val firstSession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(101L, passwordPath, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )
        val firstLease = Kdx04.assertGranted(
            authority.requestMainLease(firstSession, Kdx04.caller()),
        )
        var published = Kdx04.assertSuccess(authority.list(firstLease)).map { it.title }
        assertEquals(listOf("KDX02_ACTIVE_ALPHA", "KDX02_ACTIVE_BETA"), published)

        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lateResult =
            AtomicReference<ActiveVaultReadResult<List<ActiveVaultEntry>>>(null)
        val lateReader = Thread {
            lateResult.set(
                authority.list(firstLease) {
                    started.countDown()
                    release.await(15, TimeUnit.SECONDS)
                },
            )
        }
        lateReader.start()
        assertTrue("late read never reached the publish gate", started.await(15, TimeUnit.SECONDS))

        now += 1L
        coordinator.onScreenLocked()
        val secondSession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(102L, otherPath, ActiveVaultCredential.Password(Kdx04.OTHER)),
            ),
        )
        val secondLease = Kdx04.assertGranted(
            authority.requestMainLease(secondSession, Kdx04.caller()),
        )
        published = Kdx04.assertSuccess(authority.list(secondLease)).map { it.title }
        assertEquals(listOf("KDX02_OTHER_DB_ENTRY"), published)

        release.countDown()
        lateReader.join(15_000L)
        assertTrue("late reader did not finish", !lateReader.isAlive)
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, lateResult.get())
        assertEquals(listOf("KDX02_OTHER_DB_ENTRY"), published)
    }

    @Test
    fun `a new vault and a reopened vault reject old sessions leases and request ids`() {
        val authority = ActiveVaultAccessAuthority()
        val passwordPath = Kdx04.writeFixture(temporaryFolder, "password.kdbx")
        val otherPath = Kdx04.writeFixture(temporaryFolder, "other-registered.kdbx")

        val firstSession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(111L, passwordPath, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )
        val firstMainLease = Kdx04.assertGranted(
            authority.requestMainLease(firstSession, Kdx04.caller()),
        )
        val oldRequest = Kdx04.assertGranted(
            authority.requestScopedLease(
                firstSession,
                requestId = "request-across-vaults",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller("autofill"),
            ),
        )
        Kdx04.assertSuccess(authority.list(oldRequest))

        val secondSession = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(112L, otherPath, ActiveVaultCredential.Password(Kdx04.OTHER)),
            ),
        )
        val secondLease = Kdx04.assertGranted(
            authority.requestMainLease(secondSession, Kdx04.caller()),
        )
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(firstMainLease))
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(oldRequest))
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.Locked,
            authority.requestMainLease(firstSession, Kdx04.caller()),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.RequestIdReused,
            authority.requestScopedLease(
                secondSession,
                requestId = "request-across-vaults",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller("autofill"),
            ),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.Locked,
            authority.list(
                oldRequest.copy(
                    sessionId = secondSession.sessionId,
                    lockGeneration = secondSession.lockGeneration,
                    databaseId = secondSession.databaseId,
                    sourceId = secondSession.sourceId,
                    sourceRevision = secondSession.sourceRevision,
                ),
            ),
        )
        Kdx04.assertReadFailure(
            ActiveVaultFailure.UnknownLease,
            authority.list(
                oldRequest.copy(
                    leaseId = "forged-lease-id",
                    sessionId = secondSession.sessionId,
                    lockGeneration = secondSession.lockGeneration,
                ),
            ),
        )
        assertEquals(
            listOf("KDX02_OTHER_DB_ENTRY"),
            Kdx04.assertSuccess(authority.list(secondLease)).map { it.title },
        )
        val freshRequest = Kdx04.assertGranted(
            authority.requestScopedLease(
                secondSession,
                requestId = "request-new-vault",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller("autofill"),
            ),
        )
        assertEquals(
            listOf("KDX02_OTHER_DB_ENTRY"),
            Kdx04.assertSuccess(authority.list(freshRequest)).map { it.title },
        )

        authority.lock()
        val reopened = Kdx04.assertOpened(
            authority.open(
                Kdx04.request(113L, passwordPath, ActiveVaultCredential.Password(Kdx04.PASSWORD)),
            ),
        )
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(firstMainLease))
        Kdx04.assertReadFailure(ActiveVaultFailure.Locked, authority.list(freshRequest))
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.RequestIdReused,
            authority.requestScopedLease(
                reopened,
                requestId = "request-new-vault",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller("autofill"),
            ),
        )
        Kdx04.assertLeaseFailure(
            ActiveVaultFailure.RequestIdReused,
            authority.requestScopedLease(
                reopened,
                requestId = "request-across-vaults",
                purpose = ActiveVaultPurpose.AUTOFILL,
                caller = Kdx04.caller("autofill"),
            ),
        )
        Kdx04.assertSuccess(
            authority.list(
                Kdx04.assertGranted(authority.requestMainLease(reopened, Kdx04.caller())),
            ),
        )
    }

    @Test
    fun `expired lease ttl does not invalidate the whole session`() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 60_000L,
        )
        val session = openPassword(authority, databaseId = 121L)
        val shortLease = Kdx04.assertGranted(
            authority.requestMainLease(
                session = session,
                caller = Kdx04.caller(),
                ttlMillis = 1_000L,
            ),
        )
        now += 1_001L
        Kdx04.assertReadFailure(ActiveVaultFailure.Expired, authority.list(shortLease))
        val freshLease = Kdx04.assertGranted(
            authority.requestMainLease(session, Kdx04.caller()),
        )
        Kdx04.assertSuccess(authority.list(freshLease))
    }

    @Test
    fun `screen lock notifies listeners with live-session state`() {
        val authority = ActiveVaultAccessAuthority(clock = { 1_000L })
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { 1_000L })
        val observed = mutableListOf<Boolean>()
        coordinator.addScreenLockListener { observed += it }

        openPassword(authority, databaseId = 131L)
        coordinator.onScreenLocked()
        assertEquals(listOf(true), observed)

        coordinator.onScreenLocked()
        assertEquals(listOf(true, false), observed)
    }

    @Test
    fun `absolute session deadline is enforced once and reports the next deadline`() {
        var now = 1_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 5_000L,
            backgroundTimeoutMillis = 5_000L,
        )
        val reasons = mutableListOf<ActiveVaultFailure>()
        authority.addAuthorizationListener { reasons += it }
        openPassword(authority, databaseId = 141L)
        reasons.clear()

        assertEquals(6_000L, authority.nextSessionDeadlineMillis())
        now = 5_999L
        assertFalse(authority.enforceSessionDeadline())
        assertTrue(reasons.isEmpty())

        now = 6_000L
        assertTrue(authority.enforceSessionDeadline())
        assertEquals(listOf(ActiveVaultFailure.Expired), reasons)
        assertFalse(authority.hasLiveSession())
        assertFalse(authority.enforceSessionDeadline())
        assertEquals(listOf(ActiveVaultFailure.Expired), reasons)
        assertNull(authority.nextSessionDeadlineMillis())
    }

    @Test
    fun `background deadline shortens the enforced session deadline`() {
        var now = 20_000L
        val authority = ActiveVaultAccessAuthority(
            clock = { now },
            sessionTimeoutMillis = 60_000L,
            backgroundTimeoutMillis = 5_000L,
        )
        val reasons = mutableListOf<ActiveVaultFailure>()
        authority.addAuthorizationListener { reasons += it }
        val coordinator = ActiveVaultLifecycleCoordinator(authority, clock = { now })
        openPassword(authority, databaseId = 142L)
        reasons.clear()

        coordinator.onApplicationBackgrounded()
        assertEquals(25_000L, authority.nextSessionDeadlineMillis())

        now = 25_000L
        assertTrue(authority.enforceSessionDeadline())
        assertEquals(listOf(ActiveVaultFailure.Expired), reasons)
        assertFalse(authority.hasLiveSession())
        assertNull(authority.nextSessionDeadlineMillis())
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
