package takagi.ru.monica.ui.lock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultAutoPromptGateTest {

    @Test
    fun automaticAttemptIsOneShotWithinOneLockSession() {
        val gate = VaultAutoPromptGate()
        gate.reset()

        assertTrue(gate.shouldPrompt(7L))
        gate.markPrompted(7L, auto = true)
        assertFalse(gate.shouldPrompt(7L))
    }

    @Test
    fun transientPlatformCancellationAllowsOneBoundedRetry() {
        val gate = VaultAutoPromptGate()
        gate.reset()

        gate.markPrompted(7L, auto = true)
        gate.allowTransientRetry(7L, auto = true)
        assertTrue(gate.shouldPrompt(7L))

        gate.markPrompted(7L, auto = true)
        gate.allowTransientRetry(7L, auto = true)
        assertFalse(gate.shouldPrompt(7L))
    }

    @Test
    fun manualPromptOrUserCancellationStaysConsumed() {
        val gate = VaultAutoPromptGate()
        gate.reset()

        gate.markPrompted(7L, auto = false)
        gate.allowTransientRetry(7L, auto = false)

        assertFalse(gate.shouldPrompt(7L))
    }

    @Test
    fun resetStartsANewLockSession() {
        val gate = VaultAutoPromptGate()
        gate.reset()
        gate.markPrompted(7L, auto = true)
        val firstEpoch = gate.currentEpoch()

        gate.reset()

        assertTrue(gate.currentEpoch() > firstEpoch)
        assertTrue(gate.shouldPrompt(7L))
    }
}
