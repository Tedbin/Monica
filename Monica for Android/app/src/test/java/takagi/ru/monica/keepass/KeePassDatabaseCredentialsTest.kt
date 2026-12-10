package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.CustomDataValue
import app.keemobile.kotpass.models.Meta
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import takagi.ru.monica.utils.KeePassCodecSupport

class KeePassDatabaseCredentialsTest {
    @Test
    fun `password replacement rewrites native credentials and preserves content`() {
        val original = database(passwordCredentials("old-password"))
        val oldMasterSeed = original.header.masterSeed
        val replacement = passwordCredentials("new-password")

        val updated = KeePassDatabaseCredentialEditor.replace(
            database = original,
            credentials = replacement,
            nowProvider = { Instant.parse("2026-08-17T17:00:00Z") }
        )
        val bytes = encode(updated)

        val reopened = decode(bytes, replacement)
        assertEquals("Credential fixture", reopened.content.meta.name)
        assertEquals("keep-me", reopened.content.meta.customData.getValue("plugin").value)
        assertEquals(Instant.parse("2026-08-17T17:00:00Z"), reopened.content.meta.masterKeyChanged)
        assertNotEquals(oldMasterSeed, reopened.header.masterSeed)
        assertCannotDecode(bytes, passwordCredentials("old-password"))
    }

    @Test
    fun `combined password and key file replacement supports reopening`() {
        val original = database(passwordCredentials("old-password"))
        val keyFile = ByteArray(32) { index -> (index + 1).toByte() }
        val replacement = Credentials.from(EncryptedValue.fromString("new-password"), keyFile)

        val bytes = encode(KeePassDatabaseCredentialEditor.replace(original, replacement))

        assertEquals("Credential fixture", decode(bytes, replacement).content.meta.name)
        assertCannotDecode(bytes, passwordCredentials("new-password"))
        assertCannotDecode(bytes, Credentials.from(keyFile))
    }

    @Test
    fun `key-file-only replacement is valid`() {
        val original = database(passwordCredentials("old-password"))
        val keyFile = "arbitrary-key-file-content".encodeToByteArray()
        val replacement = Credentials.from(keyFile)

        val bytes = encode(KeePassDatabaseCredentialEditor.replace(original, replacement))

        assertEquals("Credential fixture", decode(bytes, replacement).content.meta.name)
        assertCannotDecode(bytes, passwordCredentials("old-password"))
    }

    @Test
    fun `service routes credential changes through the formal protocol without transition fallback`() {
        val source = projectFile(
            "app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt"
        ).readText()
        val protocol = source
            .substringAfter("internal suspend fun changeActiveVaultCredentials")
            .substringBefore("private inner class CredentialChangeGateway")
        val gateway = source
            .substringAfter("private inner class CredentialChangeGateway")
            .substringBefore("internal suspend fun openNativeSession")

        assertTrue(protocol.contains("KdbxCredentialChangeProtocol("))
        assertTrue(protocol.contains("KdbxCredentialMaterial.of(newPassword, keyFileBytes)"))
        assertTrue(!protocol.contains("credentialTransitionStore.prepare"))
        assertTrue(!protocol.contains("keyFileStore.copyBytes"))

        assertTrue(
            gateway.contains(
                "verificationMode = CandidateVerificationMode.FULL_CREDENTIAL_REOPEN"
            )
        )
        assertTrue(gateway.contains("projectionKind = KeePassWriteProjectionKind.DATABASE_METADATA"))
        assertTrue(gateway.contains("recoveryDescriptor = descriptor"))
        assertTrue(gateway.contains("dao.updateDatabase(updatedRegistration)"))
        assertTrue(!gateway.contains("cleanupUnreferencedInternalKeyFile"))
        assertTrue(!gateway.contains("keyFileStore.copyBytes"))

        val verification = source
            .substringAfter("private suspend fun verifyCandidateBeforeIntent(")
            .substringBefore("private suspend fun writeDatabaseArtifact(")
        assertTrue(
            verification.contains(
                "verificationMode == CandidateVerificationMode.FULL_CREDENTIAL_REOPEN"
            )
        )
    }

    private fun database(credentials: Credentials): KeePassDatabase {
        val base = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(
                generator = "Fixture",
                name = "Credential fixture",
                customData = mapOf("plugin" to CustomDataValue("keep-me"))
            ),
            credentials = credentials
        )
        val salt = when (val kdf = base.header.kdfParameters) {
            is KdfParameters.Aes -> kdf.seed
            is KdfParameters.Argon2 -> kdf.salt
        }
        return base.copy(
            header = base.header.copy(
                kdfParameters = KdfParameters.Aes(rounds = 100U, seed = salt)
            )
        )
    }

    private fun passwordCredentials(password: String): Credentials =
        Credentials.from(EncryptedValue.fromString(password))

    private fun encode(database: KeePassDatabase): ByteArray = ByteArrayOutputStream().use { output ->
        database.encode(output, cipherProviders = KeePassCodecSupport.cipherProviders)
        output.toByteArray()
    }

    private fun decode(bytes: ByteArray, credentials: Credentials): KeePassDatabase =
        KeePassDatabase.decode(
            ByteArrayInputStream(bytes),
            credentials,
            cipherProviders = KeePassCodecSupport.cipherProviders
        )

    private fun assertCannotDecode(bytes: ByteArray, credentials: Credentials) {
        try {
            decode(bytes, credentials)
            fail("Expected credentials to be rejected")
        } catch (error: Throwable) {
            assertTrue(error.message.orEmpty().isNotBlank() || error.cause != null)
        }
    }

    private fun projectFile(relativePath: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("Unable to find project file: $relativePath")
    }
}
