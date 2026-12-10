package takagi.ru.monica.keepass.kdx08a

import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.keepass.ActiveVaultContentFields
import takagi.ru.monica.keepass.ActiveVaultContentKind
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultOtpCode
import takagi.ru.monica.keepass.ActiveVaultOtpDraft
import takagi.ru.monica.keepass.ActiveVaultOtpProjection
import takagi.ru.monica.keepass.ActiveVaultPasswordDraft
import takagi.ru.monica.keepass.VaultWriteChange
import takagi.ru.monica.keepass.VaultWriteOutcome
import takagi.ru.monica.keepass.ActiveVaultPresentationIdentity
import takagi.ru.monica.keepass.ActiveVaultWriteIdentityFailure
import takagi.ru.monica.keepass.ActiveVaultWritableKind
import takagi.ru.monica.utils.KeePassCustomFieldData

class ActiveVaultContentWriteTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun noteCreateUpdateDeleteRoundTripThroughTheCommittedKdbx() = runBlocking {
        val harness = Kdx08aHarness(folder)

        val created = harness.create(Kdx08aFixture.noteDraft())
        assertTrue(created is VaultWriteOutcome.Committed)
        val identity = (created as VaultWriteOutcome.Committed).contentId
        assertEquals(VaultWriteChange.CREATED, created.change)
        assertTrue(identity != null)

        val uiKey = identity!!.uiKey
        assertTrue(harness.rows(ActiveVaultContentKind.NOTE).any { it.title == Kdx08aFixture.NEW_NOTE_TITLE })
        assertEquals(Kdx08aFixture.NEW_NOTE_BODY, harness.entry(uiKey).notes)

        val updated = harness.update(
            uiKey,
            Kdx08aFixture.noteDraft(
                title = Kdx08aFixture.UPDATED_NOTE_TITLE,
                body = Kdx08aFixture.UPDATED_NOTE_BODY,
            ),
        )
        assertTrue(updated is VaultWriteOutcome.Committed)
        val updatedEntry = harness.entry(uiKey)
        assertEquals(Kdx08aFixture.UPDATED_NOTE_TITLE, updatedEntry.title)
        assertEquals(
            Kdx08aFixture.UPDATED_NOTE_BODY,
            takagi.ru.monica.keepass.ActiveVaultContentFields.noteBody(updatedEntry),
        )

        val deleted = harness.delete(uiKey, ActiveVaultWritableKind.NOTE)
        assertTrue(deleted is VaultWriteOutcome.Committed)
        assertEquals(VaultWriteChange.DELETED, (deleted as VaultWriteOutcome.Committed).change)
        assertNull(deleted.contentId)
        assertFalse(harness.rows(ActiveVaultContentKind.NOTE).any { it.title == Kdx08aFixture.UPDATED_NOTE_TITLE })
    }

    @Test
    fun otpCreateUpdateDeleteRoundTripAndGenerateCodes() = runBlocking {
        val harness = Kdx08aHarness(folder)

        val created = harness.create(Kdx08aFixture.otpDraft())
        assertTrue(created is VaultWriteOutcome.Committed)
        val uiKey = (created as VaultWriteOutcome.Committed).contentId!!.uiKey

        val row = harness.rows(ActiveVaultContentKind.TOTP).single { it.title == Kdx08aFixture.NEW_OTP_TITLE }
        assertEquals(Kdx08aFixture.NEW_OTP_ACCOUNT, row.subtitle)
        assertTrue(row.otpAvailable)

        val entry = harness.entry(uiKey)
        val code = ActiveVaultOtpProjection.resolve(entry, nowSeconds = 1_700_000_000L)
        assertTrue(code is ActiveVaultOtpCode.Available)
        assertFalse(harness.rows(ActiveVaultContentKind.TOTP).toString().contains(Kdx08aFixture.NEW_OTP_SECRET))

        val updated = harness.update(
            uiKey,
            Kdx08aFixture.otpDraft(
                title = Kdx08aFixture.UPDATED_OTP_TITLE,
                secret = Kdx08aFixture.UPDATED_OTP_SECRET,
            ),
        )
        assertTrue(updated is VaultWriteOutcome.Committed)
        val updatedEntry = harness.entry(uiKey)
        assertEquals(Kdx08aFixture.UPDATED_OTP_TITLE, updatedEntry.title)
        val updatedCode = ActiveVaultOtpProjection.resolve(updatedEntry, nowSeconds = 1_700_000_000L)
        assertTrue(updatedCode is ActiveVaultOtpCode.Available)
        assertFalse(updatedEntry.customFields.values.any { it.contains(Kdx08aFixture.NEW_OTP_SECRET) })

        val deleted = harness.delete(uiKey, ActiveVaultWritableKind.TOTP)
        assertTrue(deleted is VaultWriteOutcome.Committed)
        assertFalse(harness.rows(ActiveVaultContentKind.TOTP).any { it.title == Kdx08aFixture.UPDATED_OTP_TITLE })
    }

    @Test
    fun passwordWithRawOtpSecretCommitsWithoutAccountNameOrIssuer() = runBlocking {
        val harness = Kdx08aHarness(folder)
        val draft = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "KDX08A_PASSWORD_WITH_OTP",
            userName = "KDX08A_PASSWORD_WITH_OTP_USER",
            password = "kdx08a-password-with-otp",
            url = "https://example.invalid/kdx08a-otp",
            notes = "KDX08A_PASSWORD_WITH_OTP_NOTE",
            appName = "KDX08A_APP",
            appPackageName = "invalid.kdx08a.app",
            otp = ActiveVaultOtpDraft(secret = Kdx08aFixture.NEW_OTP_SECRET),
            favorite = true,
        )

        val created = harness.create(draft)
        assertTrue(
            created.toString(),
            created is VaultWriteOutcome.Committed,
        )
        val entry = harness.entry(
            (created as VaultWriteOutcome.Committed).contentId!!.uiKey
        )
        assertEquals("KDX08A_PASSWORD_WITH_OTP", entry.title)
        assertTrue(ActiveVaultContentFields.isFavorite(entry))
        assertEquals("invalid.kdx08a.app", entry.customFields["App Package Name"])
        assertTrue(
            ActiveVaultOtpProjection.resolve(entry, nowSeconds = 1_700_000_000L)
                is ActiveVaultOtpCode.Available
        )
    }

    @Test
    fun otpUpdateRemovesStaleSidecarAndLegacySecretFields() = runBlocking {
        val harness = Kdx08aHarness(folder, Kdx08aFixture.writeWithStaleOtpSidecar(folder))
        val uiKey = Kdx08aFixture.key(Kdx08aFixture.TOTP_TITLE)
        val before = harness.entry(uiKey)
        assertTrue(before.customFields.containsKey("MonicaTotpData"))

        val result = harness.update(
            uiKey,
            Kdx08aFixture.otpDraft(
                title = Kdx08aFixture.TOTP_TITLE,
                secret = Kdx08aFixture.UPDATED_OTP_SECRET,
                account = Kdx08aFixture.TOTP_USER,
                issuer = "",
            ),
        )
        assertTrue(result is VaultWriteOutcome.Committed)
        val after = harness.entry(uiKey)
        assertFalse(after.customFields.containsKey("MonicaTotpData"))
        assertFalse(after.customFields.values.any { it.contains("KDX08A_LEGACY_SIDECAR_SECRET") })
        val code = ActiveVaultOtpProjection.resolve(after, nowSeconds = 1_700_000_000L)
        assertTrue(code is ActiveVaultOtpCode.Available)
    }

    @Test
    fun hotpEntryCanBeDeletedButIsNeverConvertedIntoAFakeCode() = runBlocking {
        val harness = Kdx08aHarness(folder, Kdx08aFixture.writeWithHotpAndEmbeddedNote(folder))
        val uiKey = Kdx08aFixture.key(Kdx08aFixture.HOTP_TITLE)
        assertEquals(
            ActiveVaultOtpCode.Hotp,
            ActiveVaultOtpProjection.resolve(harness.entry(uiKey), nowSeconds = 1_700_000_000L),
        )

        val deleted = harness.delete(uiKey, ActiveVaultWritableKind.TOTP)
        assertTrue(deleted is VaultWriteOutcome.Committed)
        assertFalse(harness.rows(ActiveVaultContentKind.TOTP).any { it.title == Kdx08aFixture.HOTP_TITLE })
    }

    @Test
    fun readOnlySourceRejectsEveryWriteBeforeThePortAndKeepsTheFile() = runBlocking {
        val file = Kdx08aFixture.writeActive(folder)
        val harness = Kdx08aHarness(folder, file, readOnly = true)
        val before = Kdx08aFixture.sha256(file)

        val note = harness.create(Kdx08aFixture.noteDraft())
        assertEquals(ActiveVaultWriteIdentityFailure.ReadOnly, (note as VaultWriteOutcome.Rejected).failure)
        val otp = harness.create(Kdx08aFixture.otpDraft())
        assertEquals(ActiveVaultWriteIdentityFailure.ReadOnly, (otp as VaultWriteOutcome.Rejected).failure)
        val delete = harness.delete(Kdx08aFixture.key(Kdx08aFixture.NOTE_TITLE), ActiveVaultWritableKind.NOTE)
        assertEquals(ActiveVaultWriteIdentityFailure.ReadOnly, (delete as VaultWriteOutcome.Rejected).failure)

        assertEquals(0, harness.port.createAttempts)
        assertEquals(0, harness.port.deleteAttempts)
        assertEquals(before, Kdx08aFixture.sha256(file))
    }

    @Test
    fun lockedAndSourceChangedWritesFailClosedBeforeThePort() = runBlocking {
        val harness = Kdx08aHarness(folder)
        val before = Kdx08aFixture.sha256(harness.file)
        harness.authority.lock()
        val locked = harness.create(Kdx08aFixture.noteDraft())
        assertEquals(ActiveVaultWriteIdentityFailure.Locked, (locked as VaultWriteOutcome.Rejected).failure)
        assertEquals(0, harness.port.createAttempts)
        assertEquals(before, Kdx08aFixture.sha256(harness.file))

        val other = Kdx08aHarness(folder, Kdx08aFixture.writeActive(folder, "kdx08a-revision.kdbx"))
        Files.write(other.file.toPath(), byteArrayOf(9, 9), StandardOpenOption.APPEND)
        val changedBefore = Kdx08aFixture.sha256(other.file)
        val changed = other.create(Kdx08aFixture.noteDraft())
        assertEquals(
            ActiveVaultWriteIdentityFailure.SourceChanged,
            (changed as VaultWriteOutcome.Rejected).failure,
        )
        assertEquals(0, other.port.createAttempts)
        assertEquals(changedBefore, Kdx08aFixture.sha256(other.file))
    }

    @Test
    fun kindMismatchAndLegacyIdentitiesAreRejected() = runBlocking {
        val harness = Kdx08aHarness(folder)
        val passwordKey = Kdx08aFixture.key(takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.PASSWORD_TITLE)

        val mismatch = harness.update(passwordKey, Kdx08aFixture.noteDraft())
        assertEquals(
            ActiveVaultWriteIdentityFailure.InvalidRequest,
            (mismatch as VaultWriteOutcome.Rejected).failure,
        )

        listOf("42", "room:42", "local:42").forEach { legacy ->
            val result = harness.update(legacy, Kdx08aFixture.noteDraft())
            assertEquals(
                ActiveVaultWriteIdentityFailure.InvalidRequest,
                (result as VaultWriteOutcome.Rejected).failure,
            )
        }

        val crossVault = harness.update(
            Kdx08aFixture.key(
                takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.NOTE_TITLE,
                databaseId = Kdx08aFixture.OTHER_DATABASE_ID,
            ),
            Kdx08aFixture.noteDraft(),
        )
        assertEquals(
            ActiveVaultWriteIdentityFailure.CrossVaultRejected,
            (crossVault as VaultWriteOutcome.Rejected).failure,
        )
        assertEquals(0, harness.port.updateAttempts)
    }

    @Test
    fun passwordEditPreservesBoundNoteFieldAndNotes() = runBlocking {
        val harness = Kdx08aHarness(folder, Kdx08aFixture.writeWithLegacyBinding(folder))
        val uiKey = Kdx08aFixture.key(takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.PASSWORD_TITLE)

        val result = harness.update(
            uiKey,
            takagi.ru.monica.keepass.ActiveVaultPasswordDraft(
                kind = ActiveVaultWritableKind.PASSWORD,
                title = "KDX08A_PASSWORD_TITLE_UPDATED",
                userName = takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.PASSWORD_USER,
                password = takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.PASSWORD_SECRET,
                url = "https://example.invalid/kdx05a",
                notes = takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.PASSWORD_NOTE,
            ),
        )
        assertTrue(result is VaultWriteOutcome.Committed)
        val entry = harness.entry(uiKey)
        assertEquals("KDX08A_PASSWORD_TITLE_UPDATED", entry.title)
        assertEquals(
            Kdx08aFixture.LEGACY_BOUND_NOTE_VALUE,
            entry.customFields[Kdx08aFixture.LEGACY_BOUND_NOTE_FIELD],
        )
        assertEquals(
            takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.PASSWORD_NOTE,
            entry.notes,
        )
    }

    @Test
    fun transientWriteFailureIsRetryableWithoutAnIdentity() = runBlocking {
        val harness = Kdx08aHarness(folder)
        harness.port.failNextWith = IllegalStateException("KDX08A_INJECTED_FAILURE")

        val result = harness.create(Kdx08aFixture.otpDraft())
        assertTrue(result is VaultWriteOutcome.Rejected)
        val rejected = result as VaultWriteOutcome.Rejected
        assertEquals(ActiveVaultWriteIdentityFailure.WriteFailed, rejected.failure)
        assertTrue(rejected.retryable)
        assertEquals(1, harness.port.createAttempts)
    }

    @Test
    fun stackModeMarkersRoundTripAndCanBeCleared() = runBlocking {
        val harness = Kdx08aHarness(folder)
        val uiKey = Kdx08aFixture.key(takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.PASSWORD_TITLE)
        val manual = ActiveVaultContentFields.FIELD_MANUAL_STACK_GROUP
        val never = ActiveVaultContentFields.FIELD_NEVER_STACK

        fun draft(
            fields: List<KeePassCustomFieldData>,
            removed: Set<String>,
        ) = Kdx08aFixture.passwordDraft(
            title = takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.PASSWORD_TITLE,
        ).copy(customFields = fields, removedCustomFields = removed)

        val stacked = harness.update(
            uiKey,
            draft(listOf(KeePassCustomFieldData(manual, "kdx08a-stack", false)), setOf(never)),
        )
        assertTrue("stacked=$stacked", stacked is VaultWriteOutcome.Committed)
        var row = harness.rows(ActiveVaultContentKind.PASSWORD).single { it.uiKey == uiKey }
        assertEquals("kdx08a-stack", row.manualStackGroupId)
        assertFalse(row.neverStack)

        val optedOut = harness.update(
            uiKey,
            draft(listOf(KeePassCustomFieldData(never, "1", false)), setOf(manual)),
        )
        assertTrue(optedOut is VaultWriteOutcome.Committed)
        row = harness.rows(ActiveVaultContentKind.PASSWORD).single { it.uiKey == uiKey }
        assertTrue(row.neverStack)
        assertNull(row.manualStackGroupId)

        val automatic = harness.update(uiKey, draft(emptyList(), setOf(manual, never)))
        assertTrue(automatic is VaultWriteOutcome.Committed)
        row = harness.rows(ActiveVaultContentKind.PASSWORD).single { it.uiKey == uiKey }
        assertFalse(row.neverStack)
        assertNull(row.manualStackGroupId)
    }

    @Test
    fun otpDraftWithInvalidSecretIsRejectedBeforeThePort() = runBlocking {
        val harness = Kdx08aHarness(folder)
        val result = harness.create(Kdx08aFixture.otpDraft(secret = "not-a-valid-base32!"))
        assertEquals(
            ActiveVaultWriteIdentityFailure.InvalidRequest,
            (result as VaultWriteOutcome.Rejected).failure,
        )
        assertEquals(0, harness.port.createAttempts)
    }

    @Test
    fun appBindingsRoundTripThroughLegacyFieldsAndCanBeCleared() = runBlocking {
        val harness = Kdx08aHarness(folder)
        val uiKey = Kdx08aFixture.key(takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.PASSWORD_TITLE)
        val base = Kdx08aFixture.passwordDraft(
            title = takagi.ru.monica.keepass.kdx05a.Kdx05aFixture.PASSWORD_TITLE,
        )

        val linked = harness.update(
            uiKey,
            base.copy(
                appName = "Example App",
                appPackageName = "com.example.app",
            ),
        )
        assertTrue("linked=$linked", linked is VaultWriteOutcome.Committed)
        var row = harness.rows(ActiveVaultContentKind.PASSWORD).single { it.uiKey == uiKey }
        assertEquals("com.example.app", row.appPackageName)
        assertEquals("Example App", row.appName)

        val cleared = harness.update(uiKey, base)
        assertTrue("cleared=$cleared", cleared is VaultWriteOutcome.Committed)
        row = harness.rows(ActiveVaultContentKind.PASSWORD).single { it.uiKey == uiKey }
        assertEquals("", row.appPackageName)
        assertEquals("", row.appName)
    }
}
