package takagi.ru.monica.autofill_ng

import org.junit.Assert.*
import org.junit.Test
class AutofillSaveContextPolicyTest {
    private val target = AutofillSaveOrigin("browser.test", "https", "login.example.test")
    private fun step(purpose: AutofillFormPurpose, account: String = "", hasAccount: Boolean = account.isNotEmpty(),
                     scope: AutofillSaveOrigin = target) = AutofillSaveContextPolicy.Snapshot(scope, purpose, hasAccount, account)

    @Test fun relatedAndroidContextsSupplyTheAccountWithoutGlobalMemory() {
        assertEquals("alice", AutofillSaveContextPolicy.username(listOf(step(AutofillFormPurpose.USERNAME_STEP,"alice"),
            step(AutofillFormPurpose.PASSWORD_STEP), step(AutofillFormPurpose.PASSWORD_STEP))))
        assertEquals("", AutofillSaveContextPolicy.username(listOf(step(AutofillFormPurpose.PASSWORD_STEP))))
    }
    @Test fun explicitEmptyAccountAndNewPasswordNeverReuseEarlierAccount() {
        for (last in listOf(step(AutofillFormPurpose.PASSWORD_STEP, hasAccount = true),
            step(AutofillFormPurpose.RESET_PASSWORD), step(AutofillFormPurpose.CHANGE_PASSWORD))) {
            assertEquals("",AutofillSaveContextPolicy.username(listOf(step(AutofillFormPurpose.USERNAME_STEP,"alice"),last)))
        }
    }
    @Test fun accountCannotCrossAppHostSchemeOrAnUnrelatedIntermediateForm() {
        for (other in listOf(target.copy(packageName="other.test"),target.copy(host="evil.test"),
            target.copy(scheme="http"),target.copy(host=null))) {
            assertEquals("",AutofillSaveContextPolicy.username(listOf(step(AutofillFormPurpose.USERNAME_STEP,"alice",scope=other),step(AutofillFormPurpose.PASSWORD_STEP))))
        }
        assertEquals("",AutofillSaveContextPolicy.username(listOf(step(AutofillFormPurpose.USERNAME_STEP,"alice"),
            step(AutofillFormPurpose.UNKNOWN), step(AutofillFormPurpose.PASSWORD_STEP))))
    }

    @Test fun latestAccountWinsAndRecoveryStopsAtTheBoundedHistory() {
        assertEquals("bob", AutofillSaveContextPolicy.username(listOf(
            step(AutofillFormPurpose.USERNAME_STEP, "alice"), step(AutofillFormPurpose.USERNAME_STEP, "bob"),
            step(AutofillFormPurpose.PASSWORD_STEP))))
        for (distance in 1..10) {
            val contexts = listOf(step(AutofillFormPurpose.USERNAME_STEP, "alice")) +
                List(distance) { step(AutofillFormPurpose.PASSWORD_STEP) }
            assertEquals("distance=$distance", if (distance <= 7) "alice" else "", AutofillSaveContextPolicy.username(contexts))
        }
    }

}
