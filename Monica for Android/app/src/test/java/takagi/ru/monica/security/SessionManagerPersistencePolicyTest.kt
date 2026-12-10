package takagi.ru.monica.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionManagerPersistencePolicyTest {

    @Test
    fun activityTimestampUpdatesAtMostOncePerSecond() {
        assertFalse(
            shouldRefreshSessionActivity(
                lastActivityElapsedRealtime = 100_000L,
                nowElapsedRealtime = 100_999L,
            )
        )
        assertTrue(
            shouldRefreshSessionActivity(
                lastActivityElapsedRealtime = 100_000L,
                nowElapsedRealtime = 101_000L,
            )
        )
        assertTrue(
            shouldRefreshSessionActivity(
                lastActivityElapsedRealtime = 100_000L,
                nowElapsedRealtime = 99_000L,
            )
        )
    }

    @Test
    fun activityPersistenceIsLimitedToOneWritePerWindow() {
        assertFalse(
            shouldPersistSessionRefresh(
                lastPersistElapsedRealtime = 100_000L,
                nowElapsedRealtime = 114_999L,
            )
        )
        assertTrue(
            shouldPersistSessionRefresh(
                lastPersistElapsedRealtime = 100_000L,
                nowElapsedRealtime = 115_000L,
            )
        )
        assertTrue(
            shouldPersistSessionRefresh(
                lastPersistElapsedRealtime = 0L,
                nowElapsedRealtime = 1L,
            )
        )
    }

    @Test
    fun neverExpireHasNoTimeLimitWithinCurrentTaskAndProcess() {
        assertTrue(
            isPersistedSessionWithinTimeout(
                autoLockMinutes = -1,
                unlockElapsedRealtime = 900_000L,
                nowElapsedRealtime = 910_000L,
                unlockWallTime = 1_000_000L,
                nowWallTime = 1_010_000L,
            )
        )
    }

    @Test
    fun neverExpireFailsClosedAfterDeviceRestart() {
        assertFalse(
            isPersistedSessionWithinTimeout(
                autoLockMinutes = -1,
                unlockElapsedRealtime = 900_000L,
                nowElapsedRealtime = 10_000L,
                unlockWallTime = 1_000_000L,
                nowWallTime = 2_000_000L,
            )
        )
    }

    @Test
    fun finiteSessionFailsClosedAfterDeviceRestartOrClockRollback() {
        assertFalse(
            isPersistedSessionWithinTimeout(
                autoLockMinutes = 5,
                unlockElapsedRealtime = 900_000L,
                nowElapsedRealtime = 10_000L,
                unlockWallTime = 1_000_000L,
                nowWallTime = 1_030_000L,
            )
        )
        assertFalse(
            isPersistedSessionWithinTimeout(
                autoLockMinutes = 5,
                unlockElapsedRealtime = 100_000L,
                nowElapsedRealtime = 130_000L,
                unlockWallTime = 2_000_000L,
                nowWallTime = 1_000_000L,
            )
        )
    }

    @Test
    fun finiteSessionUsesTheMoreConservativeClockDelta() {
        assertTrue(
            isPersistedSessionWithinTimeout(
                autoLockMinutes = 5,
                unlockElapsedRealtime = 100_000L,
                nowElapsedRealtime = 220_000L,
                unlockWallTime = 1_000_000L,
                nowWallTime = 1_120_000L,
            )
        )
        assertFalse(
            isPersistedSessionWithinTimeout(
                autoLockMinutes = 5,
                unlockElapsedRealtime = 100_000L,
                nowElapsedRealtime = 220_000L,
                unlockWallTime = 1_000_000L,
                nowWallTime = 1_400_000L,
            )
        )
    }

    @Test
    fun computeRemainingSessionMillisReturnsAccurateRemainingTime() {
        // 5 minutes = 300_000 ms. 120_000 ms elapsed -> 180_000 ms remaining
        val remaining = computeRemainingSessionMillis(
            autoLockMinutes = 5,
            unlockElapsedRealtime = 100_000L,
            nowElapsedRealtime = 220_000L,
            unlockWallTime = 1_000_000L,
            nowWallTime = 1_120_000L,
        )
        assertEquals(180_000L, remaining)
    }

    @Test
    fun computeRemainingSessionMillisReturnsZeroWhenExpired() {
        // 5 minutes = 300_000 ms. 400_000 ms elapsed -> 0 ms remaining
        val remaining = computeRemainingSessionMillis(
            autoLockMinutes = 5,
            unlockElapsedRealtime = 100_000L,
            nowElapsedRealtime = 220_000L,
            unlockWallTime = 1_000_000L,
            nowWallTime = 1_500_000L,
        )
        assertEquals(0L, remaining)
    }

    @Test
    fun computeRemainingSessionMillisSpecialTimeouts() {
        // Never lock (-1) -> -1L
        assertEquals(
            -1L,
            computeRemainingSessionMillis(
                autoLockMinutes = -1,
                unlockElapsedRealtime = 100_000L,
                nowElapsedRealtime = 220_000L,
                unlockWallTime = 1_000_000L,
                nowWallTime = 1_120_000L,
            )
        )
        // Immediate lock (0) -> 0L
        assertEquals(
            0L,
            computeRemainingSessionMillis(
                autoLockMinutes = 0,
                unlockElapsedRealtime = 100_000L,
                nowElapsedRealtime = 101_000L,
                unlockWallTime = 1_000_000L,
                nowWallTime = 1_001_000L,
            )
        )
    }
}
