package takagi.ru.monica.passkey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.PasskeyEntry
import java.io.File

class PasskeyBatchProtectTest {

    private val samplePasskey = PasskeyEntry(
        credentialId = "test_cred_id_1",
        rpId = "example.com",
        rpName = "Example",
        userId = "user_123",
        userName = "alice",
        userDisplayName = "Alice",
        publicKey = "public_key_hex",
        privateKeyAlias = "monica-passkey-key-ref-v1:storage_key_abc"
    )

    @Test
    fun isProtectedReferenceIdentifiesReferencePrefix() {
        assertTrue(PasskeyPrivateKeyStore.isProtectedReference("monica-passkey-key-ref-v1:abc"))
        assertFalse(PasskeyPrivateKeyStore.isProtectedReference("raw-pkcs8-base64"))
        assertFalse(PasskeyPrivateKeyStore.isProtectedReference(""))
        assertFalse(PasskeyPrivateKeyStore.isProtectedReference(null))
    }

    @Test
    fun keePassKdbxServiceUsesIsReadablePasskeyEntryWithoutSideEffects() {
        val serviceFile = File("src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt")
        assertTrue("KeePassKdbxService.kt source file must exist", serviceFile.exists())
        val content = serviceFile.readText()

        assertTrue(
            "analyzePasswordEntry must use isReadablePasskeyEntry instead of entryToPasskey",
            content.contains("isReadablePasskeyEntry(entry, groupPath, groupUuid, resolutionContext)")
        )

        assertTrue(
            "readPasskeyEntries must use batch protectPasskeys",
            content.contains("PasskeyPrivateKeyStore.protectPasskeys(context, data)")
        )
    }

    @Test
    fun passwordViewModelGuardsKeePassHistoryOwnership() {
        val vmFile = File("src/main/java/takagi/ru/monica/viewmodel/PasswordViewModel.kt")
        assertTrue("PasswordViewModel.kt source file must exist", vmFile.exists())
        val content = vmFile.readText()

        assertTrue(
            "saveKeePassHistory must canonically replace password history",
            content.contains("repository.replacePasswordHistory(entryId, canonicalEntries, PASSWORD_HISTORY_LIMIT)")
        )

        assertTrue(
            "updatePasswordEntryInternal must only save Room history snapshot for Monica local entries",
            content.contains("val isMonicaLocal = entryToUpdate.keepassDatabaseId == null && entryToUpdate.bitwardenVaultId == null && entryToUpdate.mdbxDatabaseId == null") &&
                content.contains("if (isMonicaLocal && oldEntry != null && oldPassword.isNotBlank() && oldPassword != newPassword)")
        )
    }
}
