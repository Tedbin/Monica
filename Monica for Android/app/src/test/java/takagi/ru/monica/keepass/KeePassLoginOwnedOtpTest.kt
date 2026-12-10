package takagi.ru.monica.keepass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.model.OtpType
import takagi.ru.monica.data.model.TotpData
import java.io.File
import java.util.Date

class KeePassLoginOwnedOtpTest {

    @Test
    fun standardLoginTotpFieldsWritesOnlyProtectedOtpUri() {
        val standardTotp = TotpData(
            secret = "JBSWY3DPEHPK3PXP",
            issuer = "GitHub",
            accountName = "alice",
            period = 30,
            digits = 6,
            algorithm = "SHA1",
            otpType = OtpType.TOTP
        )

        val fields = KeePassTotpCodec.toStandardLoginTotpFields(standardTotp, "GitHub")

        // Must write exactly the single protected 'otp' field for KeePassXC interoperability
        assertEquals(1, fields.size)
        val otpValue = fields["otp"]
        assertNotNull("Should contain 'otp' field", otpValue)
        assertTrue("otp value must be an otpauth URI", otpValue!!.startsWith("otpauth://totp/"))
        assertTrue("otp value must contain secret", otpValue.contains("secret=JBSWY3DPEHPK3PXP"))
        assertFalse("Must not write legacy TOTP Settings to prevent KeePassXC priority conflict", fields.containsKey("TOTP Settings"))
        assertFalse("Must not write legacy TOTP Seed", fields.containsKey("TOTP Seed"))
    }

    @Test
    fun standardLoginTotpFieldsPreservesParameters() {
        val customTotp = TotpData(
            secret = "JBSWY3DPEHPK3PXP",
            issuer = "CustomService",
            accountName = "bob",
            period = 60,
            digits = 8,
            algorithm = "SHA256",
            otpType = OtpType.TOTP
        )

        val fields = KeePassTotpCodec.toStandardLoginTotpFields(customTotp, "CustomService")
        val otpValue = fields["otp"]
        assertNotNull(otpValue)
        assertTrue(otpValue!!.contains("period=60"))
        assertTrue(otpValue.contains("digits=8"))
        assertTrue(otpValue.contains("algorithm=SHA256"))

        val parsed = KeePassTotpCodec.parse(KeePassTotpCodec.Fields(otp = otpValue))
        assertNotNull(parsed)
        assertEquals("JBSWY3DPEHPK3PXP", parsed!!.secret)
        assertEquals(60, parsed.period)
        assertEquals(8, parsed.digits)
        assertEquals("SHA256", parsed.algorithm)
    }

    @Test
    fun nonStandardOtpFallsBackToKeePassFields() {
        val steamOtp = TotpData(
            secret = "JBSWY3DPEHPK3PXP",
            issuer = "Steam",
            accountName = "gamer",
            otpType = OtpType.STEAM
        )

        val fields = KeePassTotpCodec.toStandardLoginTotpFields(steamOtp, "Steam")
        // Non-standard formats may emit additional legacy fields
        assertTrue(fields.isNotEmpty())
    }

    @Test
    fun otpIntentDistinguishesKeepReplaceDelete() {
        val totp = TotpData(secret = "JBSWY3DPEHPK3PXP")
        val keep: KeePassOtpMutationIntent = KeePassOtpMutationIntent.Keep
        val replace: KeePassOtpMutationIntent = KeePassOtpMutationIntent.Replace(totp)
        val delete: KeePassOtpMutationIntent = KeePassOtpMutationIntent.Delete

        assertTrue(keep is KeePassOtpMutationIntent.Keep)
        assertTrue(replace is KeePassOtpMutationIntent.Replace)
        assertEquals(totp, (replace as KeePassOtpMutationIntent.Replace).totpData)
        assertTrue(delete is KeePassOtpMutationIntent.Delete)
    }

    @Test
    fun totpViewModelPreservesCustomFieldsOnOtpUpdate() {
        val file = projectFile("app/src/main/java/takagi/ru/monica/viewmodel/TotpViewModel.kt")
        val content = file.readText()
        val updateFunc = content.substringAfter("private suspend fun updatePasswordAuthenticatorKeyForStorage(")
            .substringBefore("private fun parseStoredTotpData(")
        assertTrue(updateFunc.contains("val customFields = resolveExistingCustomFields(passwordId)"))
        assertTrue(updateFunc.contains("customFields = customFields"))
    }

    @Test
    fun unbindTotpPreservesOriginalOtpAndChecksCreationBeforeRemoval() {
        val file = projectFile("app/src/main/java/takagi/ru/monica/viewmodel/TotpViewModel.kt")
        val content = file.readText()
        val unbindFunc = content.substringAfter("fun unbindTotpFromPassword(passwordId: Long, secret: String? = null) {")
            .substringBefore("private suspend fun removeOtherBoundTotpsForPassword(")
        assertTrue("Must use secret when password authenticatorKey is blank",
            unbindFunc.contains("decryptStoredSensitiveValue(secret)")
        )
        assertTrue("Must check createdId before removing original OTP",
            unbindFunc.contains("if (createdId == null)") &&
                unbindFunc.contains("aborting removal of original OTP")
        )
        assertTrue("Must sync updated standalone target to KeePass",
            unbindFunc.contains("keepassSecureItemUpdateExecutor.syncUpdatedItem")
        )
    }

    @Test
    fun saveTotpAcrossTargetsHonorsNegativeIdBindingChanges() {
        val file = projectFile("app/src/main/java/takagi/ru/monica/viewmodel/TotpViewModel.kt")
        val content = file.readText()
        val negativeIdBranch = content.substringAfter("if (id != null && id < 0) {")
            .substringBefore("val saved = try {")
        assertTrue("Must check for unbinding when boundPasswordId == null",
            negativeIdBranch.contains("boundPasswordId == null")
        )
        assertTrue("Must create standalone item when unbinding",
            negativeIdBranch.contains("standaloneData = totpData.copy(boundPasswordId = null)")
        )
        assertTrue("Must handle rebinding to different password",
            negativeIdBranch.contains("newPassword = passwordRepository.getPasswordEntryById(boundPasswordId)")
        )
    }

    private fun projectFile(path: String): File {
        var dir = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (
            dir.parentFile != null &&
            !File(dir, "settings.gradle").exists() &&
            !File(dir, "settings.gradle.kts").exists()
        ) {
            dir = dir.parentFile!!.canonicalFile
        }
        return File(dir, path)
    }
}
