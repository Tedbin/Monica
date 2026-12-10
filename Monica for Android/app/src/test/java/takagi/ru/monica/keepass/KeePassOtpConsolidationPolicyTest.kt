package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.*
import app.keemobile.kotpass.database.modifiers.modifyParentGroup
import app.keemobile.kotpass.models.*
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.data.model.TotpData
import takagi.ru.monica.utils.KeePassCodecSupport
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class KeePassOtpConsolidationPolicyTest {
    private val otp = TotpData(secret = "JBSWY3DPEHPK3PXP")
    private fun entry(vararg extra: Pair<String, EntryValue>): Entry = Entry(uuid = java.util.UUID.randomUUID(), fields = EntryFields.of(
        "Title" to EntryValue.Plain("OTP"),
        "MonicaItemType" to EntryValue.Plain("TOTP"),
        "MonicaSecureItemId" to EntryValue.Plain("3"),
        "MonicaItemData" to EntryValue.Plain("{}"),
        "otp" to EntryValue.Encrypted(EncryptedValue.fromString("otpauth://totp/Test?secret=JBSWY3DPEHPK3PXP")),
        *extra
    ))

    @Test fun pureOtpAndMigratableMetadataCanBeRemovedButCustomFieldsAndNativeAttachmentsCannot() {
        assertFalse(KeePassOtpConsolidationPolicy.hasExtraContent(entry("MonicaImagePaths" to EntryValue.Plain("[]"))))
        assertFalse(KeePassOtpConsolidationPolicy.hasExtraContent(entry("Notes" to EntryValue.Plain("recovery"))))
        assertFalse(KeePassOtpConsolidationPolicy.hasExtraContent(entry("App Package Name" to EntryValue.Plain("com.example.app"))))
        assertFalse(KeePassOtpConsolidationPolicy.hasExtraContent(entry("URL" to EntryValue.Plain("https://example.com"))))
        assertTrue(KeePassOtpConsolidationPolicy.hasExtraContent(entry("PluginSecret" to EntryValue.Encrypted(EncryptedValue.fromString("protected")))))
        assertTrue(KeePassOtpConsolidationPolicy.hasExtraContent(entry("Password" to EntryValue.Plain("login password"))))
        val binary = BinaryData.Uncompressed(memoryProtection = false, rawContent = byteArrayOf(1, 2, 3))
        assertTrue(KeePassOtpConsolidationPolicy.hasExtraContent(entry().copy(binaries = listOf(BinaryReference(hash = binary.hash, name = "recovery")))))
    }

    @Test fun mergeNotesPreservesBothWithoutLoss() {
        assertEquals("target", KeePassOtpConsolidationPolicy.mergeNotes("target", ""))
        assertEquals("source", KeePassOtpConsolidationPolicy.mergeNotes("", "source"))
        assertEquals("target\n\nsource", KeePassOtpConsolidationPolicy.mergeNotes("target", "source"))
        assertEquals("same", KeePassOtpConsolidationPolicy.mergeNotes("same", "same"))
        assertEquals("longer source content", KeePassOtpConsolidationPolicy.mergeNotes("source", "longer source content"))
    }

    @Test fun conflictComparisonIncludesAllGenerationParameters() {
        assertTrue(KeePassOtpConsolidationPolicy.matching(otp, otp.copy(secret = "jbsw y3dp ehpk 3pxp", algorithm = "sha1")))
        assertFalse(KeePassOtpConsolidationPolicy.matching(otp, otp.copy(period = 60)))
        assertFalse(KeePassOtpConsolidationPolicy.matching(otp, otp.copy(digits = 8)))
        assertFalse(KeePassOtpConsolidationPolicy.matching(otp, otp.copy(counter = 1)))
    }

    @Test fun actualLoginAndSourcePatchesSurviveKdbxReopenWithoutLosingUnrelatedFields() {
        val credentials = Credentials.from(EncryptedValue.fromString("fixture-password"))
        val login = Entry(uuid = java.util.UUID.randomUUID(), fields = EntryFields.of(
            "Title" to EntryValue.Plain("Login"),
            "UserName" to EntryValue.Plain("alice"),
            "Password" to EntryValue.Encrypted(EncryptedValue.fromString("login-password")),
            "URL" to EntryValue.Plain("https://example.com"),
            "Notes" to EntryValue.Plain("login remarks"),
            "PluginSecret" to EntryValue.Encrypted(EncryptedValue.fromString("unknown-field")),
            "TOTP Seed" to EntryValue.Plain("OLDSECRET"),
            "TOTP Settings" to EntryValue.Plain("30;6"),
            "MonicaTotpData" to EntryValue.Plain("old sidecar")
        ))
        val source = entry("PluginExtra" to EntryValue.Plain("keep me"), "Notes" to EntryValue.Plain("recovery"))
        val updatedLogin = KeePassOtpConsolidationPolicy.loginPatch(login, otp, "Login").applyTo(login)
        val updatedSource = KeePassOtpConsolidationPolicy.sourcePatch(source, "{\"secret\":\"JBSWY3DPEHPK3PXP\",\"boundPasswordId\":null}", "recovery").applyTo(source)
        val database = KeePassDatabase.Ver4x.create("Root", Meta(name = "OTP fixture"), credentials)
            .modifyParentGroup { copy(entries = listOf(updatedLogin, updatedSource)) }
        val output = ByteArrayOutputStream()
        database.encode(output, cipherProviders = KeePassCodecSupport.cipherProviders)
        val reopened = KeePassDatabase.decode(ByteArrayInputStream(output.toByteArray()), credentials,
            cipherProviders = KeePassCodecSupport.cipherProviders)
        val nativeLogin = reopened.content.group.entries.single { it.uuid == login.uuid }
        assertEquals("login-password", nativeLogin.fields.getValue("Password").content)
        assertEquals("unknown-field", nativeLogin.fields.getValue("PluginSecret").content)
        assertEquals("login remarks", nativeLogin.fields.getValue("Notes").content)
        assertEquals("https://example.com", nativeLogin.fields.getValue("URL").content)
        assertTrue(nativeLogin.fields.getValue("otp") is EntryValue.Encrypted)
        assertFalse(nativeLogin.fields.containsKey("TOTP Seed"))
        assertFalse(nativeLogin.fields.containsKey("TOTP Settings"))
        assertFalse(nativeLogin.fields.containsKey("MonicaTotpData"))
        assertEquals(otp.secret, KeePassTotpCodec.parseFields({ nativeLogin.fields[it]?.content.orEmpty() })!!.secret)
        val nativeSource = reopened.content.group.entries.single { it.uuid == source.uuid }
        assertEquals("keep me", nativeSource.fields.getValue("PluginExtra").content)
        assertEquals("recovery", nativeSource.fields.getValue("Notes").content)
        assertTrue(nativeSource.fields.getValue("MonicaItemData").content.contains("\"boundPasswordId\":null"))
    }
}
