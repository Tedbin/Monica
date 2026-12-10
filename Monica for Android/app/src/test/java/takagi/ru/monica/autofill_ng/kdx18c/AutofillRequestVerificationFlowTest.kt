package takagi.ru.monica.autofill_ng.kdx18c

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillCredentialResult
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillFailure
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillMatchConfig
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillSessionManager
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillStartResult
import takagi.ru.monica.autofill_ng.kdx09.Kdx09Harness
import takagi.ru.monica.keepass.ActiveVaultCredential
import takagi.ru.monica.keepass.ActiveVaultVerificationResult
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

/**
 * End-to-end JVM flow of a KDBX credential check followed by the existing
 * request-scoped authentication and publication gates.
 */
class AutofillRequestVerificationFlowTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun manager(harness: Kdx09Harness) =
        ActiveVaultAutofillSessionManager(harness.access, clock = harness.clock)

    private fun begin(
        manager: ActiveVaultAutofillSessionManager,
    ): ActiveVaultAutofillStartResult.Started =
        manager.begin(
            packageName = "com.example.app",
            webDomain = null,
            appDisplayName = null,
            fieldSignatureKey = null,
            config = ActiveVaultAutofillMatchConfig(),
        ) as ActiveVaultAutofillStartResult.Started

    private fun verifyCorrect(harness: Kdx09Harness) {
        assertTrue(
            harness.authority.verifyCredential(
                harness.session,
                ActiveVaultCredential.Password(Kdx05aFixture.PASSWORD),
            ) is ActiveVaultVerificationResult.Verified
        )
    }

    @Test
    fun wrongCredentialLeavesTheRequestUnauthenticatedAndRetryable() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)

        val wrong = harness.authority.verifyCredential(
            harness.session,
            ActiveVaultCredential.Password("wrong-password"),
        )
        assertTrue(wrong is ActiveVaultVerificationResult.Failed)

        assertEquals(1, manager.candidates(started.token).size)
        val rejected = manager.resolveCredential(
            started.token,
            started.candidates.single().identity,
        )
        assertEquals(
            ActiveVaultAutofillFailure.NotAuthenticated,
            (rejected as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
    }

    @Test
    fun correctCredentialReusesTheLiveSessionAndPublishesOnce() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)

        val verified = harness.authority.verifyCredential(
            harness.session,
            ActiveVaultCredential.Password(Kdx05aFixture.PASSWORD),
        ) as ActiveVaultVerificationResult.Verified
        assertEquals(harness.session.sessionId, verified.session.sessionId)
        assertTrue(harness.authority.hasLiveSession())

        assertNull(manager.markAuthenticated(started.token))
        val resolved = manager.resolveCredential(
            started.token,
            started.candidates.single().identity,
        ) as ActiveVaultAutofillCredentialResult.Resolved
        assertEquals(Kdx05aFixture.PASSWORD_SECRET, resolved.credential.password)
        assertNull(manager.finishCredentialPublication(started.token))
        assertEquals(0, manager.pendingCountForTesting())

        assertEquals(
            ActiveVaultAutofillFailure.UnknownRequest,
            (manager.resolveCredential(started.token, started.candidates.single().identity)
                as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
    }

    @Test
    fun cancelAfterVerificationDiscardsTheRequest() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        verifyCorrect(harness)

        manager.discard(started.token)

        assertEquals(0, manager.pendingCountForTesting())
        assertTrue(manager.candidates(started.token).isEmpty())
        assertEquals(
            ActiveVaultAutofillFailure.UnknownRequest,
            manager.markAuthenticated(started.token),
        )
    }

    @Test
    fun timeoutAfterVerificationFailsClosed() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        verifyCorrect(harness)

        harness.clock.advanceBy(ActiveVaultAutofillSessionManager.DEFAULT_REQUEST_TTL_MILLIS + 1)

        assertEquals(
            ActiveVaultAutofillFailure.Expired,
            manager.markAuthenticated(started.token),
        )
        assertEquals(0, manager.pendingCountForTesting())
    }

    @Test
    fun lockAfterVerificationFailsClosed() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        verifyCorrect(harness)

        harness.lock()

        assertEquals(
            ActiveVaultAutofillFailure.Locked,
            manager.markAuthenticated(started.token),
        )
    }

    @Test
    fun switchAfterVerificationFailsClosed() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        verifyCorrect(harness)

        harness.open()

        assertEquals(
            ActiveVaultAutofillFailure.Locked,
            manager.markAuthenticated(started.token),
        )
    }

    @Test
    fun sourceRevisionChangeAfterVerificationFailsClosed() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        verifyCorrect(harness)

        harness.appendExternalRevision()

        assertEquals(
            ActiveVaultAutofillFailure.SourceChanged,
            manager.markAuthenticated(started.token),
        )
    }

    @Test
    fun lateResultAfterLockIsNotPublished() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        verifyCorrect(harness)
        assertNull(manager.markAuthenticated(started.token))
        assertTrue(
            manager.resolveCredential(started.token, started.candidates.single().identity)
                is ActiveVaultAutofillCredentialResult.Resolved
        )

        harness.lock()

        assertEquals(
            ActiveVaultAutofillFailure.Locked,
            manager.finishCredentialPublication(started.token),
        )
        assertEquals(0, manager.pendingCountForTesting())
    }
}
