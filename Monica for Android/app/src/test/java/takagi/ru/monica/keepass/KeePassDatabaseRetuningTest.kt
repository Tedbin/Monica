package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.CustomDataValue
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.Meta
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import takagi.ru.monica.data.KeePassCipherAlgorithm

class KeePassDatabaseRetuningTest {
    @Test
    fun `wrong composite credential fails before candidate construction`() {
        val original = fixture(KdfParameters.Aes(1UL, ByteArray(32).toByteString()))
        val encoded = ByteArrayOutputStream()
        original.encode(
            encoded,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )
        var candidateBuilt = false
        val failure = runCatching {
            val authenticatedBase = KeePassDatabase.decode(
                ByteArrayInputStream(encoded.toByteArray()),
                Credentials.from(EncryptedValue.fromString("wrong password")),
                cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
            )
            candidateBuilt = true
            KeePassDatabaseSettingsEditor.retune(
                authenticatedBase,
                request(
                    profile = KdfParameters.Aes(1UL, ByteArray(32).toByteString()).workProfile(),
                    cipher = KeePassCipherAlgorithm.AES,
                    credentials = authenticatedBase.credentials,
                ),
            )
        }.exceptionOrNull()

        assertNotNull(failure)
        assertFalse(candidateBuilt)
    }

    @Test
    fun `retuning applies only the explicit profile and rotates encryption entropy`() {
        val original = fixture(
            KdfParameters.Argon2(
                variant = KdfParameters.Argon2.Variant.Argon2d,
                salt = ByteArray(32) { 1 }.toByteString(),
                parallelism = 2U,
                memory = 1UL * 1024UL * 1024UL,
                iterations = 1UL,
                version = 0x10U,
                secretKey = byteArrayOf(1, 2, 3).toByteString(),
                associatedData = byteArrayOf(4, 5, 6).toByteString(),
            ),
        )
        val request = KeePassDatabaseRetuningRequest(
            baseRevision = KeePassSourceRevision("base", 100),
            cipherAlgorithm = KeePassCipherAlgorithm.CHACHA20,
            targetKdfWorkProfile = KdfParameters.Argon2(
                variant = KdfParameters.Argon2.Variant.Argon2id,
                salt = ByteArray(32) { 9 }.toByteString(),
                parallelism = 4U,
                memory = 2UL * 1024UL * 1024UL,
                iterations = 3UL,
                version = 0x13U,
                secretKey = byteArrayOf(7, 8).toByteString(),
                associatedData = byteArrayOf(6, 5).toByteString(),
            ).workProfile(),
            credentials = original.credentials,
        )

        val candidate = KeePassDatabaseSettingsEditor.retune(
            database = original,
            request = request,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )

        KeePassDatabaseSettingsEditor.verifyRetunedCandidate(original, candidate, request)
        assertEquals(original.content.copy(meta = original.content.meta.copy(headerHash = null)), candidate.content.copy(meta = candidate.content.meta.copy(headerHash = null)))
        assertNotEquals(original.header.masterSeed, candidate.header.masterSeed)
        assertNotEquals(original.header.encryptionIV, candidate.header.encryptionIV)
        assertTrue(candidate is KeePassDatabase.Ver4x)
        assertNotEquals(original.header.cipherId, candidate.header.cipherId)

        val encoded = ByteArrayOutputStream()
        candidate.encode(
            encoded,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )
        val decoded = KeePassDatabase.decode(
            ByteArrayInputStream(encoded.toByteArray()),
            request.credentials,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )
        val encodedBase = ByteArrayOutputStream()
        original.encode(
            encodedBase,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )
        val decodedBase = KeePassDatabase.decode(
            ByteArrayInputStream(encodedBase.toByteArray()),
            original.credentials,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )
        KeePassDatabaseSettingsEditor.verifyRetunedCandidate(decodedBase, decoded, request)
    }

    @Test
    fun `retuning supports every required KDF work profile`() {
        val profiles = listOf(
            KdfParameters.Aes(1UL, ByteArray(32).toByteString()).workProfile(),
            KdfParameters.Argon2(
                variant = KdfParameters.Argon2.Variant.Argon2d,
                salt = ByteArray(32).toByteString(),
                parallelism = 1U,
                memory = 1UL * 1024UL * 1024UL,
                iterations = 1UL,
                version = 0x10U,
                secretKey = null,
                associatedData = null,
            ).workProfile(),
            KdfParameters.Argon2(
                variant = KdfParameters.Argon2.Variant.Argon2d,
                salt = ByteArray(32).toByteString(),
                parallelism = 1U,
                memory = 1UL * 1024UL * 1024UL,
                iterations = 1UL,
                version = 0x13U,
                secretKey = null,
                associatedData = null,
            ).workProfile(),
            KdfParameters.Argon2(
                variant = KdfParameters.Argon2.Variant.Argon2id,
                salt = ByteArray(32).toByteString(),
                parallelism = 1U,
                memory = 1UL * 1024UL * 1024UL,
                iterations = 1UL,
                version = 0x13U,
                secretKey = byteArrayOf(1, 2).toByteString(),
                associatedData = byteArrayOf(3, 4).toByteString(),
            ).workProfile(),
        )

        profiles.forEach { profile ->
            val original = fixture(
                KdfParameters.Aes(1UL, ByteArray(32) { 7 }.toByteString()),
            )
            val request = request(profile, KeePassCipherAlgorithm.AES, original.credentials)
            val candidate = KeePassDatabaseSettingsEditor.retune(original, request)
            KeePassDatabaseSettingsEditor.verifyRetunedCandidate(original, candidate, request)
            assertEquals(profile, KeePassDatabaseSettingsEditor.workProfile(candidate))
        }
    }

    @Test
    fun `retuning rejects an unsupported Argon2 version before candidate construction`() {
        val profile = KdfParameters.Argon2(
            variant = KdfParameters.Argon2.Variant.Argon2d,
            salt = ByteArray(32).toByteString(),
            parallelism = 1U,
            memory = 1UL * 1024UL * 1024UL,
            iterations = 1UL,
            version = 0x12U,
            secretKey = null,
            associatedData = null,
        ).workProfile()
        val original = fixture(KdfParameters.Aes(1UL, ByteArray(32).toByteString()))

        try {
            KeePassDatabaseSettingsEditor.retune(
                original,
                request(profile, KeePassCipherAlgorithm.AES, original.credentials),
            )
            throw AssertionError("Expected unsupported Argon2 version to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("unsupported", ignoreCase = true))
        }
    }

    @Test
    fun `retuning with new credentials encodes candidate with new credentials and decodes with new credentials`() {
        val original = fixture(KdfParameters.Aes(1UL, ByteArray(32).toByteString()))
        val newCredentials = Credentials.from(EncryptedValue.fromString("new-master-password"))
        val request = request(
            profile = KdfParameters.Aes(2UL, ByteArray(32) { 5 }.toByteString()).workProfile(),
            cipher = KeePassCipherAlgorithm.AES,
            credentials = newCredentials,
        )
        val candidate = KeePassDatabaseSettingsEditor.retune(
            database = original,
            request = request,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )
        assertEquals(newCredentials, candidate.credentials)

        val encoded = ByteArrayOutputStream()
        candidate.encode(
            encoded,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )

        val decodedWithNew = KeePassDatabase.decode(
            ByteArrayInputStream(encoded.toByteArray()),
            newCredentials,
            cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
        )
        KeePassDatabaseSettingsEditor.verifyRetunedCandidate(original, decodedWithNew, request)

        val failureWithOld = runCatching {
            KeePassDatabase.decode(
                ByteArrayInputStream(encoded.toByteArray()),
                original.credentials,
                cipherProviders = takagi.ru.monica.utils.KeePassCodecSupport.cipherProviders,
            )
        }.exceptionOrNull()
        assertNotNull(failureWithOld)
    }

    private fun request(
        profile: app.keemobile.kotpass.database.header.KdfWorkProfile,
        cipher: KeePassCipherAlgorithm,
        credentials: Credentials,
    ) = KeePassDatabaseRetuningRequest(
        baseRevision = KeePassSourceRevision("base", 100),
        cipherAlgorithm = cipher,
        targetKdfWorkProfile = profile,
        credentials = credentials,
    )

    private fun fixture(kdf: KdfParameters): KeePassDatabase.Ver4x {
        val database = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(
                name = "Retune fixture",
                customData = mapOf("opaque" to CustomDataValue("preserve")),
            ),
            credentials = Credentials.from(EncryptedValue.fromString("password")),
        )
        return database.copy(
            header = database.header.copy(kdfParameters = kdf),
            content = database.content.copy(
                group = database.content.group.copy(
                    entries = listOf(
                        Entry(
                            fields = EntryFields.of(
                                "Title" to EntryValue.Plain("keep"),
                                "Secret" to EntryValue.Encrypted(EncryptedValue.fromString("opaque")),
                            ),
                            uuid = entryUuid,
                        ),
                    ),
                ),
            ),
        )
    }

    private companion object {
        val entryUuid: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001")
    }
}
