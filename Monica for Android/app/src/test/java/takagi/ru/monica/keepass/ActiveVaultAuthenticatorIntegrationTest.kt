package takagi.ru.monica.keepass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.util.TotpGenerator

class ActiveVaultAuthenticatorIntegrationTest {

    @Test
    fun filterAuthenticatorIncludesBothStandaloneTotpAndLoginOwnedOtp() {
        val databaseId = 100L
        val rowStandaloneTotp = ActiveVaultContentIndexRow(
            id = ActiveVaultContentId.of(databaseId, "11111111-1111-1111-1111-111111111111")!!,
            kind = ActiveVaultContentKind.TOTP,
            title = "GitHub 2FA",
            subtitle = "alice",
            groupPath = "Root/2FA",
            isFavorite = false,
            fieldLabels = emptyList(),
            otpAvailable = true,
        )
        val rowLoginWithOtp = ActiveVaultContentIndexRow(
            id = ActiveVaultContentId.of(databaseId, "22222222-2222-2222-2222-222222222222")!!,
            kind = ActiveVaultContentKind.PASSWORD,
            title = "Google Account",
            subtitle = "bob@gmail.com",
            groupPath = "Root/Logins",
            isFavorite = true,
            fieldLabels = listOf("Password", "otp"),
            otpAvailable = true,
        )
        val rowLoginWithoutOtp = ActiveVaultContentIndexRow(
            id = ActiveVaultContentId.of(databaseId, "33333333-3333-3333-3333-333333333333")!!,
            kind = ActiveVaultContentKind.PASSWORD,
            title = "Personal Blog",
            subtitle = "admin",
            groupPath = "Root/Logins",
            isFavorite = false,
            fieldLabels = listOf("Password"),
            otpAvailable = false,
        )

        val index = ActiveVaultContentIndex(
            leaseId = "lease-1",
            sessionId = "session-1",
            databaseId = databaseId,
            sourceId = "source-1",
            sourceRevision = "rev-1",
            lockGeneration = 1L,
            rows = listOf(rowStandaloneTotp, rowLoginWithOtp, rowLoginWithoutOtp),
        )

        val authenticatorRows = index.filterAuthenticator()
        assertEquals(2, authenticatorRows.size)
        assertTrue(authenticatorRows.any { it.title == "GitHub 2FA" })
        assertTrue(authenticatorRows.any { it.title == "Google Account" })
        assertFalse(authenticatorRows.any { it.title == "Personal Blog" })
    }

    @Test
    fun steamOtpGeneratesFiveCharacters() {
        val steamTotp = TotpData(
            secret = "JBSWY3DPEHPK3PXP",
            issuer = "Steam",
            accountName = "gamer123",
            period = 30,
            digits = 5,
            algorithm = "SHA1",
            otpType = OtpType.STEAM,
        )

        val code = TotpGenerator.generateOtp(steamTotp, currentSeconds = 1700000000L)
        assertNotNull(code)
        assertEquals(5, code.length)
        // Steam code must contain only valid characters (Steam alphanumeric)
        assertTrue(code.all { it in "23456789BCDFGHJKMNPQRTVWXY" })
    }

    @Test
    fun regularTotpGeneratesSixDigits() {
        val standardTotp = TotpData(
            secret = "JBSWY3DPEHPK3PXP",
            issuer = "GitHub",
            accountName = "alice",
            period = 30,
            digits = 6,
            algorithm = "SHA1",
            otpType = OtpType.TOTP,
        )

        val code = TotpGenerator.generateOtp(standardTotp, currentSeconds = 1700000000L)
        assertNotNull(code)
        assertEquals(6, code.length)
        assertTrue(code.all { it.isDigit() })
    }

    @Test
    fun removeFieldsForPasswordWithClearOtpRemovesOtpFields() {
        val draftWithClear = ActiveVaultPasswordDraft(
            kind = ActiveVaultWritableKind.PASSWORD,
            title = "Google",
            userName = "bob",
            clearOtp = true,
        )
        val removed = ActiveVaultContentFields.removeFieldsFor(draftWithClear)
        assertTrue(removed.contains("otp"))
        assertTrue(removed.contains("MonicaTotpData"))
        assertTrue(removed.contains("TimeOtp-Secret-Base32"))
    }
}
