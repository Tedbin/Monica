package takagi.ru.monica.keepass

import app.keemobile.kotpass.models.EntryValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.utils.KeePassCustomFieldData

class ActiveVaultPasswordEditorRoundTripTest {

    @Test
    fun createDraftEncodesMultiUrlCustomFieldsAndOtp() {
        val createDraft = ActiveVaultCreateDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Test Service",
            userName = "alice",
            password = "secret-password",
            url = "https://example.com",
            additionalUrls = listOf("https://sub.example.com", "https://alt.org"),
            notes = "important notes",
            customFields = listOf(
                KeePassCustomFieldData("SecurityQuestion", "MyAnswer", isProtected = false),
                KeePassCustomFieldData("PinCode", "9876", isProtected = true),
            ),
            otp = ActiveVaultOtpDraft(secret = "JBSWY3DPEHPK3PXP", issuer = "TestService", accountName = "alice"),
        )

        val verificationDraft = createDraft.toContentVerificationDraft()
        assertEquals(createDraft.title, verificationDraft.title)
        assertEquals(createDraft.userName, verificationDraft.userName)
        assertEquals(createDraft.password, verificationDraft.password)
        assertEquals(createDraft.url, verificationDraft.url)
        assertEquals(createDraft.additionalUrls, verificationDraft.additionalUrls)
        assertEquals(createDraft.customFields, verificationDraft.customFields)
        assertEquals(createDraft.otp, verificationDraft.otp)

        val fields = ActiveVaultContentFields.createFields(createDraft).toMap()
        assertEquals("Test Service", fields["Title"]?.content)
        assertEquals("alice", fields["UserName"]?.content)
        assertEquals("secret-password", fields["Password"]?.content)
        assertEquals("https://example.com", fields["URL"]?.content)
        assertEquals("https://sub.example.com", fields["KP2A_URL"]?.content)
        assertEquals("https://alt.org", fields["KP2A_URL_1"]?.content)
        assertEquals("important notes", fields["Notes"]?.content)

        assertEquals("MyAnswer", fields["SecurityQuestion"]?.content)
        assertTrue(fields["PinCode"] is EntryValue.Encrypted)
        assertEquals("9876", fields["PinCode"]?.content)

        assertNotNull(fields["otp"])
        assertTrue(fields["otp"]?.content?.contains("JBSWY3DPEHPK3PXP") == true)
    }

    @Test
    fun updateDraftPreservesUneditedCustomFieldsAndHandlesRemovals() {
        val updateDraft = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Updated Service",
            userName = "alice_new",
            password = "new-secret-password",
            url = "https://example.com",
            additionalUrls = listOf("https://backup.example.com"),
            customFields = listOf(
                KeePassCustomFieldData("NewField", "NewValue", isProtected = false),
            ),
            removedCustomFields = setOf("OldFieldToDelete"),
            clearOtp = true,
        )

        val removeFields = ActiveVaultContentFields.removeFieldsFor(updateDraft)
        assertTrue(removeFields.contains("OldFieldToDelete"))
        assertTrue(removeFields.contains("otp"))
        assertTrue(removeFields.contains("MonicaTotpData"))
        // Unedited fields like boundNoteId must NEVER be in removeFields!
        assertFalse(removeFields.contains("boundNoteId"))
        assertFalse(removeFields.contains("MonicaNoteBinding"))

        val updatedFields = ActiveVaultContentFields.updateFields(updateDraft)
        assertEquals("Updated Service", updatedFields["Title"]?.content)
        assertEquals("alice_new", updatedFields["UserName"]?.content)
        assertEquals("new-secret-password", updatedFields["Password"]?.content)
        assertEquals("https://example.com", updatedFields["URL"]?.content)
        assertEquals("https://backup.example.com", updatedFields["KP2A_URL"]?.content)
        assertEquals("NewValue", updatedFields["NewField"]?.content)
    }

    @Test
    fun verificationRoundTripSucceedsAndDetectsMismatches() {
        val draft = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "My Login",
            userName = "user1",
            password = "pass1",
            url = "https://site.com",
            additionalUrls = listOf("https://site2.com"),
            notes = "my note",
            customFields = listOf(
                KeePassCustomFieldData("ApiKey", "xyz-123", isProtected = false),
            ),
            removedCustomFields = setOf("OldKey"),
        )

        val validEntry = ActiveVaultEntry(
            databaseId = 1L,
            uuid = "11111111-1111-1111-1111-111111111111",
            title = "My Login",
            userName = "user1",
            password = "pass1",
            url = "https://site.com",
            notes = "my note",
            customFields = mapOf(
                "KP2A_URL" to "https://site2.com",
                "ApiKey" to "xyz-123",
                "boundNoteId" to "legacy-note-uuid", // unedited field preserved!
            ),
            groupPath = "Root",
        )

        assertTrue(ActiveVaultContentFields.verify(validEntry, draft))

        // Fails if removed custom field is still present
        val entryWithOldKey = validEntry.copy(
            customFields = validEntry.customFields + ("OldKey" to "some-value")
        )
        assertFalse(ActiveVaultContentFields.verify(entryWithOldKey, draft))

        // Fails if custom field value differs
        val entryWithWrongField = validEntry.copy(
            customFields = validEntry.customFields + ("ApiKey" to "wrong-value")
        )
        assertFalse(ActiveVaultContentFields.verify(entryWithWrongField, draft))

        // Fails if additional URL is missing
        val entryWithMissingUrl = validEntry.copy(
            customFields = validEntry.customFields - "KP2A_URL"
        )
        assertFalse(ActiveVaultContentFields.verify(entryWithMissingUrl, draft))
    }

    @Test
    fun otpConfigurationSurvivesPasswordEditRoundTrip() {
        val data = TotpData(
            secret = "JBSWY3DPEHPK3PXP",
            issuer = "Issuer",
            accountName = "alice",
            period = 60,
            digits = 8,
            algorithm = "SHA256",
            otpType = OtpType.TOTP,
            counter = 0L,
            link = "",
        )
        val draft = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Login",
            userName = "alice",
            password = "secret",
            otp = ActiveVaultOtpDraft.from(data),
        )

        assertTrue(ActiveVaultContentFields.isValidDraft(draft))
        val entry = entryOf(ActiveVaultContentFields.updateFields(draft))
        assertTrue(ActiveVaultContentFields.verify(entry, draft))

        val projected = ActiveVaultOtpProjection.totpData(entry)
        assertNotNull(projected)
        assertEquals(60, projected!!.period)
        assertEquals(8, projected.digits)
        assertEquals("SHA256", projected.algorithm)
        assertEquals(OtpType.TOTP, projected.otpType)
    }

    @Test
    fun steamOtpRoundTripKeepsTypeAndDigits() {
        val data = TotpData(
            secret = "JBSWY3DPEHPK3PXP",
            issuer = "Steam",
            accountName = "alice",
            period = 30,
            digits = 5,
            algorithm = "SHA1",
            otpType = OtpType.STEAM,
            counter = 0L,
            link = "",
        )
        val draft = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Steam",
            userName = "alice",
            password = "secret",
            otp = ActiveVaultOtpDraft.from(data),
        )

        assertTrue(ActiveVaultContentFields.isValidDraft(draft))
        val entry = entryOf(ActiveVaultContentFields.updateFields(draft))
        assertTrue(ActiveVaultContentFields.verify(entry, draft))
        val projected = ActiveVaultOtpProjection.totpData(entry)
        assertEquals(OtpType.STEAM, projected?.otpType)
        assertEquals(5, projected?.digits)
    }

    @Test
    fun protectedCustomFieldRoundTripPreservesProtection() {
        val draft = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Protected",
            customFields = listOf(
                KeePassCustomFieldData("SecretPin", "1234", isProtected = true),
                KeePassCustomFieldData("Group", "work", isProtected = false),
            ),
        )

        val entry = entryOf(ActiveVaultContentFields.updateFields(draft))
        assertTrue("SecretPin" in entry.protectedCustomFields)
        assertTrue("Group" !in entry.protectedCustomFields)
        assertTrue(ActiveVaultContentFields.verify(entry, draft))

        // A downgrade to plaintext is a visible verification failure.
        val downgraded = entry.copy(protectedCustomFields = emptySet())
        assertFalse(ActiveVaultContentFields.verify(downgraded, draft))
    }

    @Test
    fun reservedAndDuplicateCustomNamesAreRejectedBeforeWrite() {
        val base = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Entry",
        )
        fun custom(name: String) = KeePassCustomFieldData(name, "v", isProtected = false)

        assertFalse(
            ActiveVaultContentFields.isValidDraft(
                base.copy(customFields = listOf(custom("Title")))
            )
        )
        assertFalse(
            ActiveVaultContentFields.isValidDraft(
                base.copy(customFields = listOf(custom("Password")))
            )
        )
        assertFalse(
            ActiveVaultContentFields.isValidDraft(
                base.copy(customFields = listOf(custom("KP2A_URL")))
            )
        )
        assertFalse(
            ActiveVaultContentFields.isValidDraft(
                base.copy(customFields = listOf(custom("boundNoteId")))
            )
        )
        assertFalse(
            ActiveVaultContentFields.isValidDraft(
                base.copy(customFields = listOf(custom("Duplicate"), custom("Duplicate")))
            )
        )
        assertFalse(
            ActiveVaultContentFields.isValidDraft(
                base.copy(removedCustomFields = setOf("URL"))
            )
        )
        assertTrue(
            ActiveVaultContentFields.isValidDraft(
                base.copy(
                    customFields = listOf(custom("Allowed")),
                    removedCustomFields = setOf("OldAllowed"),
                )
            )
        )
    }

    @Test
    fun invalidOtpIsRejectedBeforeAnyWrite() {
        val base = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Entry",
        )
        assertFalse(
            ActiveVaultContentFields.isValidDraft(
                base.copy(otp = ActiveVaultOtpDraft(secret = ""))
            )
        )
        assertFalse(
            ActiveVaultContentFields.isValidDraft(
                base.copy(
                    otp = ActiveVaultOtpDraft(
                        secret = "JBSWY3DPEHPK3PXP",
                        algorithm = "MD5",
                    )
                )
            )
        )
        assertFalse(
            ActiveVaultContentFields.isValidDraft(
                base.copy(
                    otp = ActiveVaultOtpDraft(secret = "JBSWY3DPEHPK3PXP"),
                    clearOtp = true,
                )
            )
        )
    }

    @Test
    fun explicitOtpClearRemovesPayloadSidecarAndIsVerified() {
        val clear = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Entry",
            clearOtp = true,
        )
        val removeFields = ActiveVaultContentFields.removeFieldsFor(clear)
        assertTrue("MonicaItemData" in removeFields)
        assertTrue("MonicaTotpData" in removeFields)

        val stale = entryOf(mapOf("Title" to EntryValue.Plain("Entry")))
            .copy(customFields = mapOf("MonicaItemData" to "old-seed-payload"))
        assertFalse(ActiveVaultContentFields.verify(stale, clear))

        val cleaned = entryOf(mapOf("Title" to EntryValue.Plain("Entry")))
        assertTrue(ActiveVaultContentFields.verify(cleaned, clear))
    }

    @Test
    fun deletingLastAdditionalUrlIsDetectedByVerification() {
        val draft = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Entry",
            url = "https://primary.example",
        )

        // The last additional URL survived the write: verification must fail.
        val kp2aLeftover = entryOf(mapOf("Title" to EntryValue.Plain("Entry")))
            .copy(
                url = "https://primary.example",
                customFields = mapOf("KP2A_URL" to "https://removed.example"),
            )
        assertFalse(ActiveVaultContentFields.verify(kp2aLeftover, draft))

        val keepassDxLeftover = entryOf(mapOf("Title" to EntryValue.Plain("Entry")))
            .copy(
                url = "https://primary.example",
                customFields = mapOf("URL_1" to "https://removed.example"),
            )
        assertFalse(ActiveVaultContentFields.verify(keepassDxLeftover, draft))

        val cleaned = entryOf(mapOf("Title" to EntryValue.Plain("Entry")))
            .copy(url = "https://primary.example")
        assertTrue(ActiveVaultContentFields.verify(cleaned, draft))
    }

    @Test
    fun clearingAllUrlsIsDetectedByVerification() {
        val draft = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Entry",
            url = "",
        )
        val urlLeftover = entryOf(mapOf("Title" to EntryValue.Plain("Entry")))
            .copy(customFields = mapOf("KP2A_URL" to "https://leftover.example"))
        assertFalse(ActiveVaultContentFields.verify(urlLeftover, draft))

        val cleared = entryOf(mapOf("Title" to EntryValue.Plain("Entry")))
        assertTrue(ActiveVaultContentFields.verify(cleared, draft))
    }

    private fun entryOf(fields: Map<String, EntryValue>): ActiveVaultEntry {
        val standard = setOf("Title", "UserName", "Password", "URL", "Notes")
        return ActiveVaultEntry(
            databaseId = 1L,
            uuid = "22222222-2222-2222-2222-222222222222",
            title = fields["Title"]?.content.orEmpty(),
            userName = fields["UserName"]?.content.orEmpty(),
            password = fields["Password"]?.content.orEmpty(),
            url = fields["URL"]?.content.orEmpty(),
            notes = fields["Notes"]?.content.orEmpty(),
            customFields = fields
                .filterKeys { it !in standard }
                .mapValues { (_, value) -> value.content },
            protectedCustomFields = fields
                .filter { (name, value) -> name !in standard && value is EntryValue.Encrypted }
                .keys,
            groupPath = "Root",
        )
    }
}
