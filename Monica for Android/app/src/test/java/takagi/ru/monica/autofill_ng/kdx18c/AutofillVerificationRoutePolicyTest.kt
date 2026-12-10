package takagi.ru.monica.autofill_ng.kdx18c

import org.junit.Assert.assertEquals
import org.junit.Test
import takagi.ru.monica.autofill_ng.auth.AutofillVerificationRoute
import takagi.ru.monica.autofill_ng.auth.AutofillVerificationRoutePolicy

class AutofillVerificationRoutePolicyTest {

    private fun route(
        biometricEnabled: Boolean = false,
        strongBiometricAvailable: Boolean = false,
        masterPasswordSet: Boolean = false,
        activeVaultCredentialAvailable: Boolean = false,
    ): AutofillVerificationRoute = AutofillVerificationRoutePolicy.resolve(
        biometricEnabled = biometricEnabled,
        strongBiometricAvailable = strongBiometricAvailable,
        masterPasswordSet = masterPasswordSet,
        activeVaultCredentialAvailable = activeVaultCredentialAvailable,
    )

    @Test
    fun configuredStrongBiometricsKeepPrecedence() {
        assertEquals(
            AutofillVerificationRoute.BIOMETRIC,
            route(
                biometricEnabled = true,
                strongBiometricAvailable = true,
                masterPasswordSet = true,
                activeVaultCredentialAvailable = true,
            ),
        )
    }

    @Test
    fun existingMonicaMasterPasswordIsNotReplaced() {
        assertEquals(
            AutofillVerificationRoute.MASTER_PASSWORD,
            route(
                masterPasswordSet = true,
                activeVaultCredentialAvailable = true,
            ),
        )
    }

    @Test
    fun biometricEnabledButUnavailableFallsBackToMasterPassword() {
        assertEquals(
            AutofillVerificationRoute.MASTER_PASSWORD,
            route(
                biometricEnabled = true,
                masterPasswordSet = true,
                activeVaultCredentialAvailable = true,
            ),
        )
    }

    @Test
    fun newSingleKdbxConfigurationUsesTheDatabaseCredential() {
        assertEquals(
            AutofillVerificationRoute.ACTIVE_VAULT_CREDENTIAL,
            route(activeVaultCredentialAvailable = true),
        )
    }

    @Test
    fun unconfiguredVaultWithoutAnActiveVaultStillFailsClosed() {
        assertEquals(
            AutofillVerificationRoute.UNAVAILABLE,
            route(),
        )
    }
}
