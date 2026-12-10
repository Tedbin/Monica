package takagi.ru.monica.autofill_ng.kdx09

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillCredentialResult
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillFailure
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillMatchConfig
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillSessionManager
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillStartResult
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

class ActiveVaultAutofillRequestTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun manager(harness: Kdx09Harness) =
        ActiveVaultAutofillSessionManager(harness.access, clock = harness.clock)

    private fun begin(
        manager: ActiveVaultAutofillSessionManager,
        packageName: String = "com.example.app",
        webDomain: String? = null,
    ): ActiveVaultAutofillStartResult.Started =
        manager.begin(
            packageName = packageName,
            webDomain = webDomain,
            appDisplayName = null,
            fieldSignatureKey = null,
            config = ActiveVaultAutofillMatchConfig(),
        ) as ActiveVaultAutofillStartResult.Started

    @Test
    fun credentialsAreNotReadableBeforeAuthentication() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        val identity = started.candidates.single().identity

        assertEquals(1, manager.candidates(started.token).size)
        assertNull(manager.confirmPublish(started.token))
        val rejected = manager.resolveCredential(started.token, identity)
        assertTrue(rejected is ActiveVaultAutofillCredentialResult.Rejected)
        assertEquals(
            ActiveVaultAutofillFailure.NotAuthenticated,
            (rejected as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )

        assertNull(manager.markAuthenticated(started.token))
        val resolved = manager.resolveCredential(started.token, identity)
        assertTrue(resolved is ActiveVaultAutofillCredentialResult.Resolved)
        val credential = (resolved as ActiveVaultAutofillCredentialResult.Resolved).credential
        assertEquals(Kdx05aFixture.PASSWORD_USER, credential.userName)
        assertEquals(Kdx05aFixture.PASSWORD_SECRET, credential.password)
        assertEquals(Kdx05aFixture.TOTP_SEED, credential.totpData?.secret)
        assertFalse(credential.toString().contains(Kdx05aFixture.TOTP_SEED))
        assertNull(manager.finishCredentialPublication(started.token))
        assertEquals(0, manager.pendingCountForTesting())
        // Single-use: the same token cannot release a second credential.
        assertEquals(
            ActiveVaultAutofillFailure.UnknownRequest,
            (manager.resolveCredential(started.token, identity)
                as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
    }

    @Test
    fun lockInvalidatesOldRequestAndLease() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        assertNull(manager.markAuthenticated(started.token))

        harness.lock()

        assertEquals(
            ActiveVaultAutofillFailure.Locked,
            (manager.resolveCredential(started.token, started.candidates.single().identity)
                as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
    }

    @Test
    fun vaultSwitchInvalidatesOldRequest() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        assertNull(manager.markAuthenticated(started.token))

        harness.open()

        assertEquals(
            ActiveVaultAutofillFailure.Locked,
            (manager.resolveCredential(started.token, started.candidates.single().identity)
                as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
    }

    @Test
    fun sourceRevisionChangeInvalidatesOldRequest() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        assertNull(manager.markAuthenticated(started.token))

        harness.appendExternalRevision()

        assertEquals(
            ActiveVaultAutofillFailure.SourceChanged,
            (manager.resolveCredential(started.token, started.candidates.single().identity)
                as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
    }

    @Test
    fun processRestartLeavesNoUsableToken() {
        val harness = Kdx09Harness(folder)
        val first = manager(harness)
        val started = begin(first)
        assertNull(first.markAuthenticated(started.token))

        // A new process starts with an empty in-memory registry.
        val restarted = manager(harness)
        assertEquals(
            ActiveVaultAutofillFailure.UnknownRequest,
            (restarted.resolveCredential(started.token, started.candidates.single().identity)
                as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
    }

    @Test
    fun newerRequestSupersedesOlderRequestInSameScope() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val first = begin(manager)
        assertNull(manager.markAuthenticated(first.token))
        val second = begin(manager)

        assertEquals(
            ActiveVaultAutofillFailure.Superseded,
            (manager.resolveCredential(first.token, first.candidates.single().identity)
                as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
        assertEquals(1, manager.candidates(second.token).size)
    }

    @Test
    fun requestExpiresAfterItsTtl() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        assertNull(manager.markAuthenticated(started.token))

        harness.clock.advanceBy(ActiveVaultAutofillSessionManager.DEFAULT_REQUEST_TTL_MILLIS + 1)

        assertEquals(
            ActiveVaultAutofillFailure.Expired,
            (manager.resolveCredential(started.token, started.candidates.single().identity)
                as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
    }

    @Test
    fun legacyNumericAndAliasIdentitiesAndEmbeddedChildrenAreRejected() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        assertNull(manager.markAuthenticated(started.token))
        val passwordUuid = Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE)
        val embedded = requireNotNull(
            ActiveVaultContentId.of(
                Kdx05aFixture.DATABASE_ID,
                passwordUuid,
                "embedded-wallet:bank_card",
            )
        ).uiKey

        listOf("42", "room:42", "local:42", embedded, "kdbx:7:not-a-uuid").forEach { identity ->
            val result = manager.resolveCredential(started.token, identity)
            assertEquals(
                "identity=$identity",
                ActiveVaultAutofillFailure.InvalidIdentity,
                (result as ActiveVaultAutofillCredentialResult.Rejected).failure,
            )
        }

        val crossVault = "kdbx:8:$passwordUuid"
        assertEquals(
            ActiveVaultAutofillFailure.CrossVaultRejected,
            (manager.resolveCredential(started.token, crossVault)
                as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
        val unknownNativeUuid = "kdbx:7:${java.util.UUID.randomUUID()}"
        assertEquals(
            ActiveVaultAutofillFailure.InvalidIdentity,
            (manager.resolveCredential(started.token, unknownNativeUuid)
                as ActiveVaultAutofillCredentialResult.Rejected).failure,
        )
    }

    @Test
    fun lockInvalidatesTheResponseBeforePublication() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        assertNull(manager.confirmPublish(started.token))

        harness.lock()

        assertEquals(ActiveVaultAutofillFailure.Locked, manager.confirmPublish(started.token))
        assertTrue(manager.candidates(started.token).isEmpty())
        assertEquals(0, manager.pendingCountForTesting())
    }

    @Test
    fun publishRevalidationUsesTheSameLiveLease() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        val started = begin(manager)
        assertNull(manager.markAuthenticated(started.token))
        val resolved = manager.resolveCredential(
            started.token,
            started.candidates.single().identity,
        ) as ActiveVaultAutofillCredentialResult.Resolved
        assertEquals(Kdx05aFixture.PASSWORD_SECRET, resolved.credential.password)
        assertNotNull(resolved.credential.totpData)

        harness.appendExternalRevision()
        assertEquals(
            ActiveVaultAutofillFailure.SourceChanged,
            manager.finishCredentialPublication(started.token),
        )
    }

    @Test
    fun twoStageAutofillLockedBeginAndUnlockLifecycle() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        harness.lock()

        val lockedResult = manager.begin(
            packageName = "com.example.app",
            webDomain = null,
            appDisplayName = null,
            fieldSignatureKey = null,
            config = ActiveVaultAutofillMatchConfig(),
        )
        assertTrue(lockedResult is ActiveVaultAutofillStartResult.Locked)
        val token = (lockedResult as ActiveVaultAutofillStartResult.Locked).token
        assertTrue(token.isNotBlank())
        assertTrue(manager.isRequestValid(token))
        assertTrue(manager.candidates(token).isEmpty())

        // Unlock database
        harness.open()

        val afterUnlock = manager.matchAfterUnlock(token)
        assertTrue(afterUnlock is ActiveVaultAutofillStartResult.Started)
        val started = afterUnlock as ActiveVaultAutofillStartResult.Started
        assertEquals(1, started.candidates.size)
        val identity = started.candidates.single().identity

        assertEquals(1, manager.candidates(token).size)
        assertNull(manager.markAuthenticated(token))

        val resolved = manager.resolveCredential(token, identity)
        assertTrue(resolved is ActiveVaultAutofillCredentialResult.Resolved)
        val credential = (resolved as ActiveVaultAutofillCredentialResult.Resolved).credential
        assertEquals(Kdx05aFixture.PASSWORD_USER, credential.userName)
        assertEquals(Kdx05aFixture.PASSWORD_SECRET, credential.password)

        assertNull(manager.finishCredentialPublication(token))
        assertEquals(0, manager.pendingCountForTesting())
    }

    @Test
    fun recycledEntriesAreExcludedAfterUnlockMatching() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        harness.lock()

        val lockedResult = manager.begin(
            packageName = "com.example.app",
            webDomain = "login.example.invalid",
            appDisplayName = null,
            fieldSignatureKey = null,
            config = ActiveVaultAutofillMatchConfig(),
        ) as ActiveVaultAutofillStartResult.Locked

        harness.movePasswordToRecycleBin()
        harness.open()

        val afterUnlock = manager.matchAfterUnlock(lockedResult.token)
        assertTrue(afterUnlock is ActiveVaultAutofillStartResult.Started)
        val started = afterUnlock as ActiveVaultAutofillStartResult.Started
        assertTrue(started.candidates.isEmpty())
        assertTrue(started.matched.isEmpty())
        assertTrue(manager.candidates(lockedResult.token).isEmpty())
    }

    @Test
    fun twoStageAutofillCancellationAndExpiration() {
        val harness = Kdx09Harness(folder)
        val manager = manager(harness)
        harness.lock()

        val lockedResult = manager.begin(
            packageName = "com.example.app",
            webDomain = null,
            appDisplayName = null,
            fieldSignatureKey = null,
            config = ActiveVaultAutofillMatchConfig(),
        )
        val token = (lockedResult as ActiveVaultAutofillStartResult.Locked).token
        assertTrue(manager.isRequestValid(token))

        // Discard cancels request
        manager.discard(token)
        assertFalse(manager.isRequestValid(token))

        // New locked request that times out
        val timeoutResult = manager.begin(
            packageName = "com.example.app",
            webDomain = null,
            appDisplayName = null,
            fieldSignatureKey = null,
            config = ActiveVaultAutofillMatchConfig(),
        )
        val timeoutToken = (timeoutResult as ActiveVaultAutofillStartResult.Locked).token
        harness.clock.advanceBy(ActiveVaultAutofillSessionManager.DEFAULT_REQUEST_TTL_MILLIS + 10)

        assertFalse(manager.isRequestValid(timeoutToken))
        harness.open()
        val expiredMatch = manager.matchAfterUnlock(timeoutToken)
        assertTrue(expiredMatch is ActiveVaultAutofillStartResult.Failed)
        assertEquals(
            ActiveVaultAutofillFailure.Expired,
            (expiredMatch as ActiveVaultAutofillStartResult.Failed).failure,
        )
    }
}
