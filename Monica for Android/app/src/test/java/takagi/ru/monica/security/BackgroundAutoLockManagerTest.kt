package takagi.ru.monica.security

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundAutoLockManagerTest {

    private var lockCallCount = 0
    private var isUnlocked = true
    private var isExpired = false
    private var remainingMillis = 300_000L // 5 minutes default
    private var timeoutMinutes = 5

    @Before
    fun setUp() {
        lockCallCount = 0
        isUnlocked = true
        isExpired = false
        remainingMillis = 300_000L
        timeoutMinutes = 5
    }

    @After
    fun tearDown() {
        BackgroundAutoLockManager.resetForTesting()
    }

    private fun configureManager(scope: TestScope, dispatcher: CoroutineDispatcher) {
        BackgroundAutoLockManager.configureForTesting(
            testScope = scope,
            testDispatcher = dispatcher,
            customLockAction = {
                lockCallCount++
                isUnlocked = false
            },
            customIsUnlockedProvider = { isUnlocked },
            customIsExpiredProvider = { isExpired },
            customRemainingMillisProvider = { remainingMillis },
            customTimeoutMinutesProvider = { timeoutMinutes },
        )
    }

    @Test
    fun immediateLockOnBackgroundWhenAutoLockIsZeroOrNegative() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        timeoutMinutes = 0
        BackgroundAutoLockManager.onAppBackgrounded()

        assertEquals(1, lockCallCount)
        assertFalse(isUnlocked)
        assertFalse(BackgroundAutoLockManager.hasScheduledLock())
    }

    @Test
    fun delayedLockFiresAfterTimeout() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        timeoutMinutes = 5
        remainingMillis = 300_000L
        BackgroundAutoLockManager.onAppBackgrounded()

        assertTrue(BackgroundAutoLockManager.hasScheduledLock())
        assertEquals(0, lockCallCount)

        // Advance past 299s
        advanceTimeBy(299_000L)
        runCurrent()
        assertEquals(0, lockCallCount)
        assertTrue(isUnlocked)

        // Advance past 300s
        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(1, lockCallCount)
        assertFalse(isUnlocked)
    }

    @Test
    fun foregroundCancelsPendingDelayedLock() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        timeoutMinutes = 5
        remainingMillis = 300_000L
        BackgroundAutoLockManager.onAppBackgrounded()
        assertTrue(BackgroundAutoLockManager.hasScheduledLock())

        // User opens app at 100s
        advanceTimeBy(100_000L)
        runCurrent()
        BackgroundAutoLockManager.onAppForegrounded()

        assertFalse(BackgroundAutoLockManager.hasScheduledLock())
        assertTrue(BackgroundAutoLockManager.isForeground())

        // Time elapses past original timeout
        advanceTimeBy(300_000L)
        runCurrent()
        assertEquals(0, lockCallCount)
        assertTrue(isUnlocked)
    }

    @Test
    fun foregroundAfterExpiredSessionLocksImmediately() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        isExpired = true
        BackgroundAutoLockManager.onAppForegrounded()

        assertEquals(1, lockCallCount)
        assertFalse(isUnlocked)
    }

    @Test
    fun neverLockDoesNotScheduleOrLock() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        timeoutMinutes = -1
        BackgroundAutoLockManager.onAppBackgrounded()

        assertFalse(BackgroundAutoLockManager.hasScheduledLock())
        assertEquals(0, lockCallCount)
        assertTrue(isUnlocked)
    }

    @Test
    fun timeoutChangeWhileInBackgroundReschedules() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        timeoutMinutes = 10
        remainingMillis = 600_000L
        BackgroundAutoLockManager.onAppBackgrounded()

        // User changes timeout to 2 minutes
        remainingMillis = 120_000L
        BackgroundAutoLockManager.onAutoLockTimeoutChanged(2)

        advanceTimeBy(119_000L)
        runCurrent()
        assertEquals(0, lockCallCount)

        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(1, lockCallCount)
        assertFalse(isUnlocked)
    }

    @Test
    fun timeoutChangeToImmediateWhileInBackgroundLocksImmediately() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        timeoutMinutes = 5
        remainingMillis = 300_000L
        BackgroundAutoLockManager.onAppBackgrounded()
        assertTrue(BackgroundAutoLockManager.hasScheduledLock())

        // Change to immediate
        BackgroundAutoLockManager.onAutoLockTimeoutChanged(0)
        assertEquals(1, lockCallCount)
        assertFalse(BackgroundAutoLockManager.hasScheduledLock())
        assertFalse(isUnlocked)
    }

    @Test
    fun timeoutChangeToNeverWhileInBackgroundCancelsSchedule() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        timeoutMinutes = 5
        remainingMillis = 300_000L
        BackgroundAutoLockManager.onAppBackgrounded()
        assertTrue(BackgroundAutoLockManager.hasScheduledLock())

        // Change to never
        BackgroundAutoLockManager.onAutoLockTimeoutChanged(-1)
        assertFalse(BackgroundAutoLockManager.hasScheduledLock())
        assertEquals(0, lockCallCount)
    }

    @Test
    fun sessionLockedCancelsScheduledLock() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        timeoutMinutes = 5
        remainingMillis = 300_000L
        BackgroundAutoLockManager.onAppBackgrounded()
        assertTrue(BackgroundAutoLockManager.hasScheduledLock())

        BackgroundAutoLockManager.onSessionLocked()
        assertFalse(BackgroundAutoLockManager.hasScheduledLock())
    }

    @Test
    fun sessionUnlockedWhileInBackgroundSchedulesLock() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        timeoutMinutes = 5
        remainingMillis = 300_000L
        isUnlocked = true

        assertFalse(BackgroundAutoLockManager.isForeground())
        assertFalse(BackgroundAutoLockManager.hasScheduledLock())

        BackgroundAutoLockManager.onSessionUnlocked()

        assertTrue(BackgroundAutoLockManager.hasScheduledLock())
        assertEquals(0, lockCallCount)

        advanceTimeBy(300_001L)
        runCurrent()

        assertEquals(1, lockCallCount)
        assertFalse(isUnlocked)
    }

    @Test
    fun sessionUnlockedWhileInForegroundDoesNotScheduleBackgroundLock() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        BackgroundAutoLockManager.onAppForegrounded()
        assertTrue(BackgroundAutoLockManager.isForeground())

        BackgroundAutoLockManager.onSessionUnlocked()
        assertFalse(BackgroundAutoLockManager.hasScheduledLock())
    }

    @Test
    fun sessionUnlockedWhileInBackgroundWithZeroTimeoutLocksImmediately() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        configureManager(this, testDispatcher)

        timeoutMinutes = 0
        isUnlocked = true

        BackgroundAutoLockManager.onSessionUnlocked()

        assertEquals(1, lockCallCount)
        assertFalse(BackgroundAutoLockManager.hasScheduledLock())
        assertFalse(isUnlocked)
    }
}
