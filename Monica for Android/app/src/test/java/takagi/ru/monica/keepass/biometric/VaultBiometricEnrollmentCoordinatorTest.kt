package takagi.ru.monica.keepass.biometric

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import takagi.ru.monica.R
import takagi.ru.monica.keepass.LockedVaultSession

@RunWith(RobolectricTestRunner::class)
class VaultBiometricEnrollmentCoordinatorTest {

    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun captureContext_withoutActiveSession_fails() = runBlocking {
        val result = VaultBiometricEnrollmentCoordinator.captureContext(
            context = context,
            vault = LockedVaultSession,
        )
        assertTrue(result.isFailure)
    }

    @Test
    fun verifyCredential_withoutActiveSession_returnsSessionLocked() = runBlocking {
        val fakeContext = EnrollmentContext(
            requestId = "req-1",
            databaseId = 999L,
            sessionId = "sess-1",
            sourceId = "source-1",
            sourceRevision = "rev-1",
            lockGeneration = 1L,
            databaseName = "TestDb",
            usesKeyFile = false,
        )

        val result = VaultBiometricEnrollmentCoordinator.verifyCredential(
            context = context,
            expected = fakeContext,
            password = "test",
            vault = LockedVaultSession,
        )

        assertTrue(result is EnrollmentVerificationResult.Failed)
        assertEquals(EnrollmentFailure.SessionLocked, (result as EnrollmentVerificationResult.Failed).failure)
    }

    @Test
    fun getErrorMessage_mapsAllFailuresToNonEmptyStrings() {
        val failures = listOf(
            EnrollmentFailure.InvalidCredential,
            EnrollmentFailure.SourceInaccessible,
            EnrollmentFailure.KeyFileMissing,
            EnrollmentFailure.SessionLocked,
            EnrollmentFailure.SourceChanged,
            EnrollmentFailure.ResourceOrIoError("network error"),
            EnrollmentFailure.KeystoreOrPersistenceError("keystore error"),
            EnrollmentFailure.KeyFileOnlyNotSupported,
            EnrollmentFailure.BiometricCancelled,
            EnrollmentFailure.BiometricError("sensor dirty"),
        )

        for (failure in failures) {
            val message = VaultBiometricEnrollmentCoordinator.getErrorMessage(context, failure)
            assertNotNull(message)
            assertTrue(message.isNotBlank())
        }
    }
}
