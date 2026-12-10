package takagi.ru.monica.autofill_ng.kdx18c

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutofillVaultVerificationGuardTest {

    @Test
    fun selectedCandidateVerificationIsBoundToTheActiveVaultRequest() {
        val activity = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/AutofillUnlockActivity.kt"
        ).readText()

        assertTrue(activity.contains("activeVaultVerification = verification"))
        assertTrue(activity.contains("activeVaultVerification(token, selected)"))
        assertTrue(activity.contains("ActiveVaultRuntime.verifyRegisteredCredential"))
        assertTrue(activity.contains("ActiveVaultRegisteredCredentials.forRequestVerification"))
        assertTrue(activity.contains("ActiveVaultAutofillRequests.manager.candidates(token)"))
        assertFalse(activity.contains("PasswordDatabase"))
        assertFalse(activity.contains("PasswordEntry"))
    }

    @Test
    fun credentialPromptNeverPersistsOrLogsTheKdbxPassword() {
        val verification = projectFile(
            "app/src/main/java/takagi/ru/monica/autofill_ng/auth/AutofillDeviceVerification.kt"
        ).readText()

        assertTrue(verification.contains("var password by remember { mutableStateOf(\"\") }"))
        assertFalse(verification.contains("var password by rememberSaveable"))
        assertTrue(verification.contains("AutofillVerificationRoutePolicy.resolve"))
        assertTrue(verification.contains("ActiveVaultFailure.InvalidCredential"))
        assertFalse(verification.contains("Log.d("))
        assertFalse(verification.contains("Log.i("))
        assertFalse(verification.contains("Log.w("))
        assertFalse(verification.contains("putExtra"))
    }

    @Test
    fun verificationCannotMintGrantsOrReplaceTheSession() {
        val authority = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt"
        ).readText()
        val verifyBody = authority.substringAfter("fun verifyCredential(")
            .substringBefore("private sealed interface DecodeOutcome")

        assertTrue(verifyBody.contains("decodeWithCredential"))
        assertTrue(verifyBody.contains("validateSessionLocked"))
        assertFalse(verifyBody.contains("issueGrant"))
        assertFalse(verifyBody.contains("activeSession ="))
        assertFalse(verifyBody.contains("liveLeases"))

        val runtime = projectFile(
            "app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt"
        ).readText()
        val runtimeVerify = runtime.substringAfter("fun verifyRegisteredCredential(")
            .substringBefore("fun open(request:")
        assertFalse(runtimeVerify.contains("session ="))
        assertFalse(runtimeVerify.contains("sessionCredential ="))
        assertFalse(runtimeVerify.contains("grants?.issue"))
    }

    private fun projectFile(relativePath: String): File {
        var directory = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            directory.parentFile != null &&
            !File(directory, "settings.gradle").exists() &&
            !File(directory, "settings.gradle.kts").exists()
        ) {
            directory = directory.parentFile!!.canonicalFile
        }
        return File(directory, relativePath)
    }
}
