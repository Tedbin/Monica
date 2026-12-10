package takagi.ru.monica.keepass.kdx08b

import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultContentFields
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultCreateDraft
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.VaultWriteChange
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultWalletDraft
import takagi.ru.monica.keepass.ActiveVaultWalletProjection
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.ActiveVaultWritableKind
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture
import takagi.ru.monica.keepass.kdx08a.Kdx08aFixture
import takagi.ru.monica.keepass.kdx08a.Kdx08aHarness
import takagi.ru.monica.keepass.retryable
import takagi.ru.monica.keepass.toContentVerificationDraft

class ActiveVaultWalletWriteTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun everyWalletKindCreateUpdateDeleteRoundTripsThroughTheCommittedKdbx() = runBlocking {
        WALLET_KINDS.forEach { kind ->
            val harness = Kdx08aHarness(
                folder,
                Kdx08bFixture.writeActive(folder, "kdx08b-${kind.name.lowercase()}.kdbx"),
            )
            val created = assertSaved(harness.create(Kdx08bFixture.draftFor(kind)))
            assertEquals(VaultWriteChange.CREATED, created.change)
            val uiKey = requireNotNull(created.contentId).uiKey
            val createdTitle = createdTitleFor(kind)

            assertTrue(
                "${kind.name} list missing after create",
                harness.rows(Kdx08bFixture.contentKind(kind)).any { it.title == createdTitle },
            )
            assertDetailContains(harness, uiKey, createdPrimaryValue(kind))

            val updatedDraft = updatedDraftFor(kind)
            val updated = assertSaved(harness.update(uiKey, updatedDraft))
            assertEquals(VaultWriteChange.UPDATED, updated.change)
            assertEquals(
                updatedDraft.title,
                harness.entry(uiKey).title,
            )
            assertDetailContains(harness, uiKey, updatedPrimaryValue(kind))

            val deleted = assertSaved(harness.delete(uiKey, kind))
            assertEquals(VaultWriteChange.DELETED, deleted.change)
            assertNull(deleted.contentId)
            assertFalse(
                "${kind.name} still listed after delete",
                harness.rows(Kdx08bFixture.contentKind(kind)).any { it.title == updatedDraft.title },
            )
        }
    }

    @Test
    fun createVerificationDraftKeepsEveryWalletPayload() {
        WALLET_KINDS.forEach { kind ->
            val passwordDraft = Kdx08bFixture.draftFor(kind)
            val createDraft = ActiveVaultCreateDraft(
                kind = kind,
                title = passwordDraft.title,
                notes = passwordDraft.notes,
                secureItem = passwordDraft.secureItem,
            )
            val committed = Kdx08bFixture.createdEntry(createDraft)
            assertTrue(
                "${kind.name} read-back lost its wallet payload",
                ActiveVaultContentFields.verify(
                    committed,
                    createDraft.toContentVerificationDraft(),
                ),
            )
        }
    }

    @Test
    fun walletCreateSurvivesReopeningTheKdbx() = runBlocking {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        val created = assertSaved(harness.create(Kdx08bFixture.bankCardDraft()))
        val uiKey = requireNotNull(created.contentId).uiKey

        val reopened = Kdx08aHarness(folder, harness.file)
        val row = reopened.rows(ActiveVaultContentKind.BANK_CARD)
            .singleOrNull { it.title == Kdx08bFixture.NEW_BANK_CARD_TITLE }
        assertNotNull("Created bank card missing after reopen", row)
        assertDetailContains(reopened, uiKey, Kdx08bFixture.NEW_BANK_CARD_NUMBER)
        assertDetailContains(reopened, uiKey, Kdx08bFixture.NEW_BANK_CARD_CVV)
    }

    @Test
    fun readOnlySourceRejectsEveryWalletWriteBeforeThePortAndKeepsTheFile() = runBlocking {
        val file = Kdx08bFixture.writeActive(folder)
        val harness = Kdx08aHarness(folder, file, readOnly = true)
        val before = Kdx08bFixture.sha256(file)

        WALLET_KINDS.forEach { kind ->
            val created = harness.create(Kdx08bFixture.draftFor(kind))
            assertRejected(created, ActiveVaultWriteIdentityFailure.ReadOnly)
            val updated = harness.update(
                Kdx08aFixture.key(Kdx08bFixture.activeTitleFor(kind)),
                Kdx08bFixture.draftFor(kind),
            )
            assertRejected(updated, ActiveVaultWriteIdentityFailure.ReadOnly)
            val deleted = harness.delete(
                Kdx08aFixture.key(Kdx08bFixture.activeTitleFor(kind)),
                kind,
            )
            assertRejected(deleted, ActiveVaultWriteIdentityFailure.ReadOnly)
        }

        assertEquals(0, harness.port.createAttempts)
        assertEquals(0, harness.port.updateAttempts)
        assertEquals(0, harness.port.deleteAttempts)
        assertEquals(before, Kdx08bFixture.sha256(file))
    }

    @Test
    fun lockedAndSourceChangedWalletWritesFailClosedBeforeThePort() = runBlocking {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        val before = Kdx08bFixture.sha256(harness.file)
        harness.authority.lock()
        assertRejected(
            harness.create(Kdx08bFixture.bankCardDraft()),
            ActiveVaultWriteIdentityFailure.Locked,
        )
        assertEquals(0, harness.port.createAttempts)
        assertEquals(before, Kdx08bFixture.sha256(harness.file))

        val other = Kdx08aHarness(
            folder,
            Kdx08bFixture.writeActive(folder, "kdx08b-revision.kdbx"),
        )
        Files.write(other.file.toPath(), byteArrayOf(9, 9), StandardOpenOption.APPEND)
        val changedBefore = Kdx08bFixture.sha256(other.file)
        assertRejected(
            other.create(Kdx08bFixture.documentDraft()),
            ActiveVaultWriteIdentityFailure.SourceChanged,
        )
        assertEquals(0, other.port.createAttempts)
        assertEquals(changedBefore, Kdx08bFixture.sha256(other.file))
    }

    @Test
    fun walletKindMismatchAndLegacyIdentitiesAreRejected() = runBlocking {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        val bankCardKey = Kdx08aFixture.key(Kdx08bFixture.BANK_CARD_TITLE)

        assertRejected(
            harness.update(bankCardKey, Kdx08bFixture.documentDraft()),
            ActiveVaultWriteIdentityFailure.InvalidRequest,
        )
        assertRejected(
            harness.delete(bankCardKey, ActiveVaultWritableKind.DOCUMENT),
            ActiveVaultWriteIdentityFailure.InvalidRequest,
        )

        listOf("42", "room:42", "local:42").forEach { legacy ->
            assertRejected(
                harness.update(legacy, Kdx08bFixture.bankCardDraft()),
                ActiveVaultWriteIdentityFailure.InvalidRequest,
            )
        }

        assertRejected(
            harness.update(
                Kdx08aFixture.key(
                    Kdx08bFixture.BANK_CARD_TITLE,
                    databaseId = Kdx08bFixture.OTHER_DATABASE_ID,
                ),
                Kdx08bFixture.bankCardDraft(),
            ),
            ActiveVaultWriteIdentityFailure.CrossVaultRejected,
        )
        assertEquals(0, harness.port.updateAttempts)
        assertEquals(0, harness.port.deleteAttempts)
    }

    @Test
    fun invalidWalletDraftsAreRejectedBeforeThePort() = runBlocking {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))

        assertRejected(
            harness.create(
                ActiveVaultPasswordDraft(
                    kind = ActiveVaultWritableKind.BANK_CARD,
                    title = "KDX08B_EMPTY_CARD",
                    secureItem = ActiveVaultWalletDraft(
                        ActiveVaultWritableKind.BANK_CARD,
                        "",
                    ),
                )
            ),
            ActiveVaultWriteIdentityFailure.InvalidRequest,
        )

        val invalidDocument = ActiveVaultContentFields.buildWalletJson(
            kind = ActiveVaultWritableKind.DOCUMENT,
            baseJson = null,
            values = mapOf(
                "documentType" to "NOT_A_DOCUMENT_TYPE",
                "documentNumber" to "KDX08B_X",
            ),
        )
        assertRejected(
            harness.create(
                Kdx08bFixture.draft(
                    kind = ActiveVaultWritableKind.DOCUMENT,
                    title = "KDX08B_INVALID_DOCUMENT",
                    notes = "",
                    json = invalidDocument,
                )
            ),
            ActiveVaultWriteIdentityFailure.InvalidRequest,
        )

        assertRejected(
            harness.create(
                ActiveVaultPasswordDraft(
                    kind = ActiveVaultWritableKind.BILLING_ADDRESS,
                    title = "KDX08B_EMPTY_ADDRESS",
                    secureItem = ActiveVaultWalletDraft(
                        ActiveVaultWritableKind.BILLING_ADDRESS,
                        ActiveVaultContentFields.buildWalletJson(
                            ActiveVaultWritableKind.BILLING_ADDRESS,
                            null,
                            emptyMap(),
                        ),
                    ),
                )
            ),
            ActiveVaultWriteIdentityFailure.InvalidRequest,
        )

        assertRejected(
            harness.create(
                ActiveVaultPasswordDraft(
                    kind = ActiveVaultWritableKind.BANK_CARD,
                    title = "KDX08B_WRONG_ITEM_KIND",
                    secureItem = ActiveVaultWalletDraft(
                        ActiveVaultWritableKind.DOCUMENT,
                        Kdx08bFixture.documentJson(),
                    ),
                )
            ),
            ActiveVaultWriteIdentityFailure.InvalidRequest,
        )

        assertEquals(0, harness.port.createAttempts)
    }

    @Test
    fun bankCardEditRemovesClearedFieldsAndPreservesUnlistedCustomFields() = runBlocking {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        val uiKey = Kdx08aFixture.key(Kdx08bFixture.BANK_CARD_TITLE)
        val before = harness.entry(uiKey)
        assertTrue(before.customFields[ActiveVaultContentFields.FIELD_BRAND] == Kdx08bFixture.BANK_CARD_BRAND)
        assertTrue(before.customFields[ActiveVaultContentFields.FIELD_NICKNAME] == Kdx08bFixture.BANK_CARD_NICKNAME)

        val draft = Kdx08bFixture.draft(
            kind = ActiveVaultWritableKind.BANK_CARD,
            title = Kdx08bFixture.BANK_CARD_TITLE,
            notes = Kdx08bFixture.BANK_CARD_NOTE,
            json = Kdx08bFixture.bankCardJson(brand = "", nickname = ""),
        )
        assertSaved(harness.update(uiKey, draft))

        val after = harness.entry(uiKey)
        assertFalse(after.customFields.containsKey(ActiveVaultContentFields.FIELD_BRAND))
        assertFalse(after.customFields.containsKey(ActiveVaultContentFields.FIELD_NICKNAME))
        assertEquals(Kdx08bFixture.BANK_CARD_NUMBER, after.customFields[ActiveVaultContentFields.FIELD_CARD_NUMBER])
        assertDetailContains(harness, uiKey, Kdx08bFixture.BANK_CARD_NUMBER)
    }

    @Test
    fun passwordNotesAndBoundNoteIdSurviveWalletWrites() = runBlocking {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeWithLegacyBinding(folder))
        val passwordKey = Kdx08aFixture.key(Kdx05aFixture.PASSWORD_TITLE)

        val created = assertSaved(harness.create(Kdx08bFixture.addressDraft()))
        val walletKey = requireNotNull(created.contentId).uiKey
        assertSaved(
            harness.update(
                walletKey,
                Kdx08bFixture.addressDraft(
                    title = "KDX08B_UPDATED_ADDRESS",
                    street = "KDX08B_UPDATED_STREET",
                ),
            )
        )
        assertSaved(harness.delete(walletKey, ActiveVaultWritableKind.BILLING_ADDRESS))

        val password = harness.entry(passwordKey)
        assertEquals(Kdx05aFixture.PASSWORD_NOTE, password.notes)
        assertEquals(
            Kdx08bFixture.LEGACY_BOUND_NOTE_VALUE,
            password.customFields[Kdx08bFixture.LEGACY_BOUND_NOTE_FIELD],
        )
    }

    @Test
    fun transientWalletWriteFailureIsRetryableWithoutReusingAnIdentity() = runBlocking {
        val harness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        harness.port.failNextWith = IllegalStateException("KDX08B_INJECTED_FAILURE")

        val first = assertRejected(
            harness.create(Kdx08bFixture.bankCardDraft()),
            ActiveVaultWriteIdentityFailure.WriteFailed,
        )
        assertTrue(first.retryable)
        assertEquals(1, harness.port.createAttempts)
        assertNull(harness.port.lastCreatedUuid)

        val saved = assertSaved(harness.create(Kdx08bFixture.bankCardDraft()))
        assertNotNull(saved.contentId)
        assertEquals(1, harness.port.commits)
    }

    @Test
    fun walletReadBackFailureRequiresRecoveryAndIsNotRetryable() = runBlocking {
        val createHarness = Kdx08aHarness(folder, Kdx08bFixture.writeActive(folder))
        createHarness.port.failNextReadBack = true
        val rejectedCreate = assertRejected(
            createHarness.create(Kdx08bFixture.bankCardDraft()),
            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
        )
        assertFalse(rejectedCreate.retryable)

        val updateHarness = Kdx08aHarness(
            folder,
            Kdx08bFixture.writeActive(folder, "kdx08b-readback.kdbx"),
        )
        updateHarness.port.dropTitleOnUpdate = true
        val rejectedUpdate = assertRejected(
            updateHarness.update(
                Kdx08aFixture.key(Kdx08bFixture.BANK_CARD_TITLE),
                Kdx08bFixture.bankCardDraft(),
            ),
            ActiveVaultWriteIdentityFailure.DurableNeedsRecovery,
        )
        assertFalse(rejectedUpdate.retryable)
    }

    private fun assertDetailContains(
        harness: Kdx08aHarness,
        uiKey: String,
        expected: String,
    ) {
        val view = ActiveVaultWalletProjection.view(harness.entry(uiKey))
        assertNotNull("Wallet detail projection missing for $uiKey", view)
        assertTrue(
            "Wallet detail missing $expected",
            view!!.fields.any { it.value == expected },
        )
    }

    private fun createdTitleFor(kind: ActiveVaultWritableKind): String = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> Kdx08bFixture.NEW_BANK_CARD_TITLE
        ActiveVaultWritableKind.DOCUMENT -> Kdx08bFixture.NEW_DOCUMENT_TITLE
        ActiveVaultWritableKind.BILLING_ADDRESS -> Kdx08bFixture.NEW_ADDRESS_TITLE
        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> Kdx08bFixture.NEW_PAYMENT_TITLE
        else -> error("Not a wallet kind: $kind")
    }

    private fun createdPrimaryValue(kind: ActiveVaultWritableKind): String = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> Kdx08bFixture.NEW_BANK_CARD_NUMBER
        ActiveVaultWritableKind.DOCUMENT -> Kdx08bFixture.NEW_DOCUMENT_NUMBER
        ActiveVaultWritableKind.BILLING_ADDRESS -> Kdx08bFixture.NEW_ADDRESS_STREET
        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> Kdx08bFixture.NEW_PAYMENT_PROVIDER
        else -> error("Not a wallet kind: $kind")
    }

    private fun updatedDraftFor(kind: ActiveVaultWritableKind): ActiveVaultPasswordDraft = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> Kdx08bFixture.bankCardDraft(
            title = "KDX08B_UPDATED_BANK_CARD",
            cardNumber = "5555000011112222",
            cvv = "822",
        )
        ActiveVaultWritableKind.DOCUMENT -> Kdx08bFixture.documentDraft(
            title = "KDX08B_UPDATED_DOCUMENT",
            documentNumber = "KDX08B_UPDATED_DOC_888",
        )
        ActiveVaultWritableKind.BILLING_ADDRESS -> Kdx08bFixture.addressDraft(
            title = "KDX08B_UPDATED_ADDRESS",
            street = "KDX08B_UPDATED_STREET_88",
        )
        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> Kdx08bFixture.paymentDraft(
            title = "KDX08B_UPDATED_PAYMENT",
            provider = "KDX08B_UPDATED_PROVIDER",
        )
        else -> error("Not a wallet kind: $kind")
    }

    private fun updatedPrimaryValue(kind: ActiveVaultWritableKind): String = when (kind) {
        ActiveVaultWritableKind.BANK_CARD -> "5555000011112222"
        ActiveVaultWritableKind.DOCUMENT -> "KDX08B_UPDATED_DOC_888"
        ActiveVaultWritableKind.BILLING_ADDRESS -> "KDX08B_UPDATED_STREET_88"
        ActiveVaultWritableKind.PAYMENT_ACCOUNT -> "KDX08B_UPDATED_PROVIDER"
        else -> error("Not a wallet kind: $kind")
    }

    private fun assertSaved(
        result: VaultWriteOutcome,
    ): VaultWriteOutcome.Committed =
        result as? VaultWriteOutcome.Committed
            ?: error("Expected Saved, got $result")

    private fun assertRejected(
        result: VaultWriteOutcome,
        failure: ActiveVaultWriteIdentityFailure,
    ): VaultWriteOutcome.Rejected {
        val rejected = result as? VaultWriteOutcome.Rejected
            ?: error("Expected Rejected($failure), got $result")
        assertEquals(failure, rejected.failure)
        assertEquals(failure.retryable, rejected.retryable)
        return rejected
    }

    private companion object {
        val WALLET_KINDS = listOf(
            ActiveVaultWritableKind.BANK_CARD,
            ActiveVaultWritableKind.DOCUMENT,
            ActiveVaultWritableKind.BILLING_ADDRESS,
            ActiveVaultWritableKind.PAYMENT_ACCOUNT,
        )
    }
}
