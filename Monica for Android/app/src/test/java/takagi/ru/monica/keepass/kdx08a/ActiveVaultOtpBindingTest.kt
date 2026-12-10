package takagi.ru.monica.keepass.kdx08a

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultContentReadViewModel
import takagi.ru.monica.keepass.ActiveVaultContentSurface
import takagi.ru.monica.keepass.ActiveVaultContentWriteUiState
import takagi.ru.monica.keepass.ActiveVaultHomeReadCoordinator
import takagi.ru.monica.keepass.ActiveVaultOtpDraft
import takagi.ru.monica.keepass.ActiveVaultOtpProjection
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.ActiveVaultPresentationIdentity
import takagi.ru.monica.keepass.ActiveVaultWritableKind
import takagi.ru.monica.keepass.VaultContentWrite
import takagi.ru.monica.keepass.VaultWriteIntent
import takagi.ru.monica.keepass.VaultWriteOutcome

@OptIn(ExperimentalCoroutinesApi::class)
class ActiveVaultOtpBindingTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(harness: Kdx08aHarness): ActiveVaultContentReadViewModel {
        val read = ActiveVaultHomeReadCoordinator(
            hasLiveSession = { harness.session != null },
            requestLease = { harness.requestHomeLease() },
            createReader = { harness.reader },
            databaseName = { "test.kdbx" },
            liveSessionId = { harness.session?.sessionId },
        )
        read.sync()
        val write = object : VaultContentWrite {
            override suspend fun create(intent: VaultWriteIntent.Create): VaultWriteOutcome {
                val entry = intent as VaultWriteIntent.Create.Entry
                val outcome = harness.create(entry.draft)
                if (outcome is VaultWriteOutcome.Committed) read.sync()
                return outcome
            }

            override suspend fun update(intent: VaultWriteIntent.Update): VaultWriteOutcome {
                val outcome = when (intent) {
                    is VaultWriteIntent.Update.Entry -> harness.update(intent.uiKey, intent.draft)
                    is VaultWriteIntent.Update.OtpBinding -> harness.commitOtpBinding(
                        targetUiKey = intent.targetUiKey,
                        sourceUiKey = intent.sourceUiKey,
                        draft = intent.draft,
                    )
                    else -> error("Unexpected update intent: $intent")
                }
                if (outcome is VaultWriteOutcome.Committed) read.sync()
                return outcome
            }

            override suspend fun delete(intent: VaultWriteIntent.Delete): VaultWriteOutcome {
                val entry = intent as VaultWriteIntent.Delete.Entry
                val outcome = harness.delete(entry.uiKey, entry.kind)
                if (outcome is VaultWriteOutcome.Committed) read.sync()
                return outcome
            }
        }
        return ActiveVaultContentReadViewModel(
            initialSurface = ActiveVaultContentSurface.OTP,
            read = read,
            write = write,
        )
    }

    @Test
    fun bindStandaloneTotpToPasswordMovesOtpAndRemovesStandalone() = runBlocking {
        val harness = Kdx08aHarness(folder)
        val viewModel = createViewModel(harness)
        val passwordRow = harness.rows(ActiveVaultContentKind.PASSWORD).first()
        val totpRow = harness.rows(ActiveVaultContentKind.TOTP).first()

        viewModel.openDetailForEdit(totpRow.uiKey)
        val editing = awaitEditing(viewModel)
        assertNull(editing.draft.boundPasswordId)

        val draft = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.TOTP,
            title = editing.draft.title,
            userName = editing.draft.userName,
            notes = editing.draft.notes,
            groupPath = editing.draft.groupPath.ifBlank { null },
            otp = ActiveVaultOtpDraft(
                secret = Kdx08aFixture.NEW_OTP_SECRET,
                issuer = editing.draft.issuer,
                accountName = editing.draft.userName,
            ),
        )
        val commitsBefore = harness.port.commits
        val outcome = awaitSave(
            viewModel = viewModel,
            draft = draft,
            uiKey = totpRow.uiKey,
            boundPasswordId = ActiveVaultPresentationIdentity.handleFor(passwordRow.uiKey),
        )
        assertTrue(outcome is VaultWriteOutcome.Committed)
        assertEquals(1, harness.port.commits - commitsBefore)

        val updatedPassword = harness.entry(passwordRow.uiKey)
        val otpOnPassword = ActiveVaultOtpProjection.totpData(updatedPassword)
        assertNotNull(otpOnPassword)
        assertEquals(Kdx08aFixture.NEW_OTP_SECRET, otpOnPassword?.secret)
        assertFalse(harness.rows(ActiveVaultContentKind.TOTP).any { it.uiKey == totpRow.uiKey })
    }

    @Test
    fun unbindPasswordOwnedTotpCreatesStandaloneAndClearsPasswordOtp() = runBlocking {
        val harness = Kdx08aHarness(folder)
        val passwordRow = harness.rows(ActiveVaultContentKind.PASSWORD).first()
        val originalPassword = harness.entry(passwordRow.uiKey).password
        // Seed OTP onto the password entry first.
        val seeded = harness.update(
            passwordRow.uiKey,
            ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.TOTP,
                title = passwordRow.title,
                otp = ActiveVaultOtpDraft(
                    secret = Kdx08aFixture.NEW_OTP_SECRET,
                    issuer = "SeededIssuer",
                    accountName = "seeded@example.com",
                ),
            ),
        )
        assertTrue(seeded is VaultWriteOutcome.Committed)

        val viewModel = createViewModel(harness)
        viewModel.openDetailForEdit(passwordRow.uiKey)
        val editing = awaitEditing(viewModel)
        assertEquals(
            ActiveVaultPresentationIdentity.handleFor(passwordRow.uiKey),
            editing.draft.boundPasswordId,
        )

        val draft = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.TOTP,
            title = Kdx08aFixture.NEW_OTP_TITLE,
            userName = "seeded@example.com",
            otp = ActiveVaultOtpDraft(
                secret = Kdx08aFixture.NEW_OTP_SECRET,
                issuer = "SeededIssuer",
                accountName = "seeded@example.com",
            ),
        )
        val commitsBefore = harness.port.commits
        val outcome = awaitSave(
            viewModel = viewModel,
            draft = draft,
            uiKey = passwordRow.uiKey,
            boundPasswordId = null,
        )
        assertTrue(outcome is VaultWriteOutcome.Committed)
        assertEquals(1, harness.port.commits - commitsBefore)

        // Password entry keeps its password, but no longer has OTP.
        val afterPassword = harness.entry(passwordRow.uiKey)
        assertEquals(originalPassword, afterPassword.password)
        assertNull(ActiveVaultOtpProjection.totpData(afterPassword))

        // Standalone TOTP entry was created with the secret.
        val createdStandalone = harness.rows(ActiveVaultContentKind.TOTP)
            .single { it.title == Kdx08aFixture.NEW_OTP_TITLE }
        assertEquals(
            Kdx08aFixture.NEW_OTP_SECRET,
            ActiveVaultOtpProjection.totpData(harness.entry(createdStandalone.uiKey))?.secret,
        )
    }

    @Test
    fun rebindPasswordOwnedTotpToAnotherPasswordMovesOtpAndPreservesBothPasswords() = runBlocking {
        val harness = Kdx08aHarness(folder)
        val firstPasswordRow = harness.rows(ActiveVaultContentKind.PASSWORD).first()
        val createdSecond = harness.create(
            ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.PASSWORD,
                title = "SecondPassword",
                userName = "second@example.com",
                password = "second-secret-value",
            ),
        )
        assertTrue(createdSecond is VaultWriteOutcome.Committed)
        val secondPasswordUiKey = (createdSecond as VaultWriteOutcome.Committed).contentId!!.uiKey

        val seeded = harness.update(
            firstPasswordRow.uiKey,
            ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.TOTP,
                title = firstPasswordRow.title,
                otp = ActiveVaultOtpDraft(
                    secret = Kdx08aFixture.NEW_OTP_SECRET,
                    issuer = "MoveIssuer",
                ),
            ),
        )
        assertTrue(seeded is VaultWriteOutcome.Committed)

        val viewModel = createViewModel(harness)
        viewModel.openDetailForEdit(firstPasswordRow.uiKey)
        awaitEditing(viewModel)

        val commitsBefore = harness.port.commits
        val outcome = awaitSave(
            viewModel = viewModel,
            draft = ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.TOTP,
                title = firstPasswordRow.title,
                otp = ActiveVaultOtpDraft(
                    secret = Kdx08aFixture.UPDATED_OTP_SECRET,
                    issuer = "MoveIssuer",
                ),
            ),
            uiKey = firstPasswordRow.uiKey,
            boundPasswordId = ActiveVaultPresentationIdentity.handleFor(secondPasswordUiKey),
        )
        assertTrue(outcome is VaultWriteOutcome.Committed)
        assertEquals(1, harness.port.commits - commitsBefore)

        assertNull(ActiveVaultOtpProjection.totpData(harness.entry(firstPasswordRow.uiKey)))
        val secondEntry = harness.entry(secondPasswordUiKey)
        assertEquals("second-secret-value", secondEntry.password)
        assertEquals(
            Kdx08aFixture.UPDATED_OTP_SECRET,
            ActiveVaultOtpProjection.totpData(secondEntry)?.secret,
        )
    }

    private suspend fun awaitEditing(
        viewModel: ActiveVaultContentReadViewModel,
    ): ActiveVaultContentWriteUiState.Editing {
        repeat(50) {
            val current = viewModel.writeState.value
            if (current is ActiveVaultContentWriteUiState.Editing) return current
            kotlinx.coroutines.delay(20)
        }
        error("Timed out waiting for Editing state; actual=${viewModel.writeState.value}")
    }

    private suspend fun awaitSave(
        viewModel: ActiveVaultContentReadViewModel,
        draft: ActiveVaultPasswordDraft,
        uiKey: String?,
        boundPasswordId: Long?,
    ): VaultWriteOutcome {
        val deferred = CompletableDeferred<VaultWriteOutcome>()
        viewModel.saveFromOriginalEditor(
            draft = draft,
            uiKey = uiKey,
            boundPasswordId = boundPasswordId,
        ) { outcome ->
            deferred.complete(outcome)
        }
        return deferred.await()
    }
}
