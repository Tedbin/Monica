package takagi.ru.monica.ui.password

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.PasswordEntry

class PasswordDetailDeleteModuleTest {
    private val entry = PasswordEntry(
        id = 42L,
        title = "Synthetic account",
        username = "user@example.invalid",
        password = "ciphertext",
        website = "https://example.invalid"
    )

    @Test
    fun skipVerificationWinsOverBiometricAvailability() {
        val module = module()

        assertEquals(
            PasswordDetailDeleteVerificationMethod.BYPASS,
            module.verificationMethod(
                PasswordDetailDeletePolicy(
                    skipIdentityVerification = true,
                    biometricEnabled = true,
                    biometricAvailable = true,
                    activityAvailable = true
                )
            )
        )
    }

    @Test
    fun unavailableBiometricSelectsMasterPassword() {
        val module = module()

        assertEquals(
            PasswordDetailDeleteVerificationMethod.MASTER_PASSWORD,
            module.verificationMethod(
                PasswordDetailDeletePolicy(
                    skipIdentityVerification = false,
                    biometricEnabled = true,
                    biometricAvailable = false,
                    activityAvailable = true
                )
            )
        )
    }

    @Test
    fun invalidMasterPasswordDoesNotCallDeleteExecutor() = runBlocking {
        var deleteCalls = 0
        val module = PasswordDetailDeleteModule(
            verifyMasterPassword = { false },
            executeDelete = {
                deleteCalls++
                PasswordDetailDeleteOutcome.Deleted
            }
        )

        val outcome = module.confirmWithMasterPassword(verifiedPolicy(), entry, "wrong")

        assertEquals(
            PasswordDetailDeleteOutcome.Rejected(PasswordDetailDeleteFailure.INVALID_MASTER_PASSWORD),
            outcome
        )
        assertEquals(0, deleteCalls)
    }

    @Test
    fun callerCannotBypassIdentityVerificationWhenPolicyRequiresIt() = runBlocking {
        var deleteCalls = 0
        val module = PasswordDetailDeleteModule(
            verifyMasterPassword = { true },
            executeDelete = {
                deleteCalls++
                PasswordDetailDeleteOutcome.Deleted
            }
        )

        val outcome = module.confirmWithoutVerification(verifiedPolicy(), entry)

        assertEquals(
            PasswordDetailDeleteOutcome.Rejected(
                PasswordDetailDeleteFailure.IDENTITY_VERIFICATION_REQUIRED
            ),
            outcome
        )
        assertEquals(0, deleteCalls)
    }

    @Test
    fun successfulVerificationWaitsForAndReturnsDeleteOutcome() = runBlocking {
        var deleteCalls = 0
        val module = PasswordDetailDeleteModule(
            verifyMasterPassword = { it == "correct" },
            executeDelete = {
                deleteCalls++
                PasswordDetailDeleteOutcome.Rejected(PasswordDetailDeleteFailure.DELETE_REJECTED)
            }
        )

        val outcome = module.confirmWithMasterPassword(verifiedPolicy(), entry, "correct")

        assertEquals(
            PasswordDetailDeleteOutcome.Rejected(PasswordDetailDeleteFailure.DELETE_REJECTED),
            outcome
        )
        assertEquals(1, deleteCalls)
    }

    @Test
    fun biometricSuccessUsesTheSameDeleteExecutor() = runBlocking {
        var deletedId = 0L
        val module = PasswordDetailDeleteModule(
            verifyMasterPassword = { true },
            executeDelete = {
                deletedId = it.id
                PasswordDetailDeleteOutcome.Deleted
            }
        )

        val outcome = module.confirmAfterBiometric(biometricPolicy(), entry)

        assertEquals(PasswordDetailDeleteOutcome.Deleted, outcome)
        assertEquals(entry.id, deletedId)
        assertTrue(deletedId > 0L)
        assertFalse(outcome is PasswordDetailDeleteOutcome.Rejected)
    }

    private fun module() = PasswordDetailDeleteModule(
        verifyMasterPassword = { true },
        executeDelete = { PasswordDetailDeleteOutcome.Deleted }
    )

    private fun verifiedPolicy() = PasswordDetailDeletePolicy(
        skipIdentityVerification = false,
        biometricEnabled = false,
        biometricAvailable = false,
        activityAvailable = false
    )

    private fun biometricPolicy() = PasswordDetailDeletePolicy(
        skipIdentityVerification = false,
        biometricEnabled = true,
        biometricAvailable = true,
        activityAvailable = true
    )
}
