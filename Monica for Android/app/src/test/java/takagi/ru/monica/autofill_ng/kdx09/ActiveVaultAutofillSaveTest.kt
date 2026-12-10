package takagi.ru.monica.autofill_ng.kdx09

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillSaveCoordinator
import takagi.ru.monica.autofill_ng.ActiveVaultAutofillSaveOutcome
import takagi.ru.monica.autofill_ng.AutofillFormPurpose
import takagi.ru.monica.autofill_ng.AutofillSaveOrigin
import takagi.ru.monica.autofill_ng.AutofillSaveProposal
import takagi.ru.monica.keepass.ActiveVaultContentId
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultWritableKind
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx06b.Kdx06bBehavior
import takagi.ru.monica.keepass.kdx06b.Kdx06bFixture

class ActiveVaultAutofillSaveTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun proposal(
        username: String = "kdx09-save-user",
        password: String = "kdx09-save-secret",
    ) = AutofillSaveProposal(
        username = username,
        password = password,
        origin = AutofillSaveOrigin(
            packageName = "com.example.app",
            scheme = "https",
            host = "login.example.invalid",
        ),
        formPurpose = AutofillFormPurpose.LOGIN,
    )

    private fun coordinator(
        harness: Kdx09Harness,
        onWrite: ((takagi.ru.monica.keepass.ActiveVaultLease, ActiveVaultPasswordDraft) -> Unit)? = null,
    ) = ActiveVaultAutofillSaveCoordinator(
        access = harness.access,
        writePort = harness.writer(onWrite),
        clock = harness.clock,
    )

    @Test
    fun saveUsesRequestScopedLeaseAndUniqueWriterThenReadsBack() {
        val harness = Kdx09Harness(folder)
        var capturedLease: takagi.ru.monica.keepass.ActiveVaultLease? = null
        var capturedDraft: ActiveVaultPasswordDraft? = null
        val coordinator = coordinator(harness) { lease, draft ->
            capturedLease = lease
            capturedDraft = draft
        }
        val proposal = proposal()
        val token = requireNotNull(coordinator.put(proposal, "Example App"))

        val preview = requireNotNull(coordinator.preview(token))
        assertEquals("login.example.invalid", preview.title)
        assertEquals("kdx09-save-user", preview.userName)
        assertFalse(preview.toString().contains("kdx09-save-secret"))
        assertFalse(coordinator.isReadOnly(token))

        val outcome = runBlocking { coordinator.save(token) }
        assertTrue(outcome is ActiveVaultAutofillSaveOutcome.Saved)
        assertEquals(ActiveVaultPurpose.AUTOFILL, capturedLease?.purpose)

        val draft = requireNotNull(capturedDraft)
        assertEquals(ActiveVaultWritableKind.PASSWORD, draft.kind)
        assertEquals("login.example.invalid", draft.title)
        assertEquals("kdx09-save-user", draft.userName)
        assertEquals("kdx09-save-secret", draft.password)
        assertEquals("https://login.example.invalid", draft.url)
        assertEquals("", draft.notes)
        assertEquals(1, harness.writePort.createAttempts)

        // The unique writer's own read-back already verified the entry; assert
        // the committed artifact independently as well.
        val committed = Kdx06bFixture.decode(harness.file.readBytes())
        val entry = committed.content.group.entries.firstOrNull {
            it.fields["Title"]?.content == "login.example.invalid"
        }
        assertNotNull(entry)
        assertEquals("kdx09-save-user", entry!!.fields["UserName"]?.content)
        assertEquals("kdx09-save-secret", entry.fields["Password"]?.content)
        assertEquals("https://login.example.invalid", entry.fields["URL"]?.content)
    }

    @Test
    fun readOnlySourceIsRejectedBeforeTheMutationPort() {
        val harness = Kdx09Harness(folder, readOnly = true)
        var writes = 0
        val coordinator = coordinator(harness) { _, _ -> writes += 1 }
        val token = requireNotNull(coordinator.put(proposal(), "Example App"))
        assertTrue(coordinator.isReadOnly(token))
        val before = harness.sha256()

        val outcome = runBlocking { coordinator.save(token) }

        assertTrue(outcome is ActiveVaultAutofillSaveOutcome.Rejected)
        assertEquals(
            ActiveVaultWriteIdentityFailure.ReadOnly,
            (outcome as ActiveVaultAutofillSaveOutcome.Rejected).failure,
        )
        assertEquals(0, writes)
        assertEquals(0, harness.writePort.createAttempts)
        assertEquals(before, harness.sha256())
    }

    @Test
    fun lockAndSwitchRejectOldSaveRequestsBeforeThePort() {
        val harness = Kdx09Harness(folder)
        var writes = 0
        val coordinator = coordinator(harness) { _, _ -> writes += 1 }
        val token = requireNotNull(coordinator.put(proposal(), "Example App"))

        harness.lock()
        val locked = runBlocking { coordinator.save(token) } as ActiveVaultAutofillSaveOutcome.Rejected
        assertEquals(ActiveVaultWriteIdentityFailure.Locked, locked.failure)

        harness.open()
        val second = requireNotNull(coordinator.put(proposal(), "Example App"))
        harness.open()
        val switched = runBlocking { coordinator.save(second) } as ActiveVaultAutofillSaveOutcome.Rejected
        assertEquals(ActiveVaultWriteIdentityFailure.Locked, switched.failure)
        assertEquals(0, writes)
        assertEquals(0, harness.writePort.createAttempts)
    }

    @Test
    fun processRestartAndExpiryInvalidateOldSaveTokens() {
        val harness = Kdx09Harness(folder)
        val first = coordinator(harness)
        val token = requireNotNull(first.put(proposal(), "Example App"))

        // A new process starts with an empty registry.
        val restarted = coordinator(harness)
        assertEquals(
            ActiveVaultWriteIdentityFailure.Locked,
            (runBlocking { restarted.save(token) } as ActiveVaultAutofillSaveOutcome.Rejected).failure,
        )

        val expiring = coordinator(harness)
        val expiringToken = requireNotNull(expiring.put(proposal(), "Example App"))
        harness.clock.advanceBy(ActiveVaultAutofillSaveCoordinator.DEFAULT_TTL_MILLIS + 1)
        assertEquals(
            ActiveVaultWriteIdentityFailure.Locked,
            (runBlocking { expiring.save(expiringToken) } as ActiveVaultAutofillSaveOutcome.Rejected).failure,
        )
        assertEquals(0, harness.writePort.createAttempts)

        harness.lock()
        assertNull(expiring.put(proposal(), "Example App"))
    }

    @Test
    fun sourceRevisionChangeRejectsOldSaveRequest() {
        val harness = Kdx09Harness(folder)
        var writes = 0
        val coordinator = coordinator(harness) { _, _ -> writes += 1 }
        val token = requireNotNull(coordinator.put(proposal(), "Example App"))
        harness.appendExternalRevision()

        val outcome = runBlocking { coordinator.save(token) }

        assertEquals(
            ActiveVaultWriteIdentityFailure.SourceChanged,
            (outcome as ActiveVaultAutofillSaveOutcome.Rejected).failure,
        )
        assertEquals(0, writes)
    }

    @Test
    fun writerFailuresKeepTheirKdx06bClassification() {
        val harness = Kdx09Harness(folder)
        harness.writePort.behavior = Kdx06bBehavior.FailWithException
        val coordinator = coordinator(harness)
        val token = requireNotNull(coordinator.put(proposal(), "Example App"))

        val failed = runBlocking { coordinator.save(token) }

        assertEquals(
            ActiveVaultWriteIdentityFailure.WriteFailed,
            (failed as ActiveVaultAutofillSaveOutcome.Rejected).failure,
        )
        assertEquals(1, harness.writePort.createAttempts)
    }

    @Test
    fun readBackMismatchIsReportedAsDurableNeedsRecovery() {
        val harness = Kdx09Harness(folder)
        harness.writePort.behavior = Kdx06bBehavior.WrongFields
        val coordinator = coordinator(harness)
        val token = requireNotNull(coordinator.put(proposal(), "Example App"))

        val outcome = runBlocking { coordinator.save(token) }

        assertEquals(
            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
            (outcome as ActiveVaultAutofillSaveOutcome.Rejected).failure,
        )
    }

    @Test
    fun legacyIdentitiesAndKindMismatchAreRejectedBeforeMutation() {
        val harness = Kdx09Harness(folder)
        val draft = ActiveVaultPasswordDraft(
            title = "KDX09_UPDATE",
            userName = "kdx09-update-user",
            password = "kdx09-update-secret",
            url = "https://login.example.invalid",
        )
        val embedded = requireNotNull(
            ActiveVaultContentId.of(
                Kdx05aFixture.DATABASE_ID,
                Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE),
                "embedded-wallet:bank_card",
            )
        ).uiKey

        listOf("42", "room:42", "local:42", embedded).forEach { key ->
            val lease = harness.newLease()
            val result = runBlocking {
                harness.writeService.update(lease, key, draft) { _, _ -> null }
            }
            assertTrue("key=$key result=$result", result is VaultWriteOutcome.Rejected)
            assertEquals(
                ActiveVaultWriteIdentityFailure.InvalidRequest,
                (result as VaultWriteOutcome.Rejected).failure,
            )
        }
        assertEquals(0, harness.writePort.updateAttempts)

        val noteLease = harness.newLease()
        val mismatched = runBlocking {
            harness.writeService.update(noteLease, harness.noteIdentity(), draft) { _, _ -> null }
        }
        assertEquals(
            ActiveVaultWriteIdentityFailure.InvalidRequest,
            (mismatched as VaultWriteOutcome.Rejected).failure,
        )
        assertEquals(0, harness.writePort.updateAttempts)
    }
}
