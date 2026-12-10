package app.keemobile.kotpass.database

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.cryptography.format.BaseCiphers
import app.keemobile.kotpass.cryptography.format.TwofishCipher
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.database.header.KdfParameters.Argon2.Variant.Argon2d
import app.keemobile.kotpass.errors.CryptoError
import app.keemobile.kotpass.models.Meta
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KdbxArgon2SecretAssociatedDataTest {
    @Test
    fun `KDBX Argon2 secret and associated data retain exact header bytes`() {
        val original = argon2Parameters()

        val encoded = original.writeToByteString()
        val decoded = KdfParameters.readFrom(encoded)

        assertEquals(original, decoded)
        assertEquals(encoded, decoded.writeToByteString())
        val decodedArgon2 = decoded as KdfParameters.Argon2
        assertEquals(original.workProfile(), decodedArgon2.workProfile())
        assertEquals("task04d-secret".encodeToByteArray().toByteString(), decodedArgon2.secretKey)
        assertEquals("task04d-associated-data".encodeToByteArray().toByteString(), decodedArgon2.associatedData)
    }

    @Test
    fun `KDBX with non-empty secret and associated data preserves profile and cipher`() {
        val credentials = Credentials.from(EncryptedValue.fromString("task04d-password"))
        val base = KeePassDatabase.Ver4x.create(
            rootName = "TASK-04D",
            meta = Meta(name = "TASK-04D secret AD"),
            credentials = credentials,
        )
        val database = base.copy(
            header = base.header.copy(
                cipherId = TwofishCipher.uuid,
                kdfParameters = argon2Parameters(),
            ),
        )
        val encoded = ByteArrayOutputStream()
        database.encode(
            encoded,
            cipherProviders = listOf(BaseCiphers.Aes, BaseCiphers.ChaCha20, TwofishCipher),
        )

        val reopened = KeePassDatabase.decode(
            ByteArrayInputStream(encoded.toByteArray()),
            credentials,
            cipherProviders = listOf(BaseCiphers.Aes, BaseCiphers.ChaCha20, TwofishCipher),
        )
        val reopenedVer4 = reopened as KeePassDatabase.Ver4x
        val kdf = reopenedVer4.header.kdfParameters as KdfParameters.Argon2

        assertEquals(TwofishCipher.uuid, reopenedVer4.header.cipherId)
        assertEquals(argon2Parameters().workProfile(), kdf.workProfile())
        assertEquals("task04d-secret".encodeToByteArray().toByteString(), kdf.secretKey)
        assertEquals("task04d-associated-data".encodeToByteArray().toByteString(), kdf.associatedData)
    }

    @Test
    fun `wrong credential fails closed without a decoded success`() {
        val credentials = Credentials.from(EncryptedValue.fromString("task04d-password"))
        val base = KeePassDatabase.Ver4x.create(
            rootName = "TASK-04D",
            meta = Meta(name = "TASK-04D failure"),
            credentials = credentials,
        )
        val database = base.copy(
            header = base.header.copy(kdfParameters = argon2Parameters()),
        )
        val encoded = ByteArrayOutputStream()
        database.encode(encoded, cipherProviders = BaseCiphers.entries.toList())

        val result = runCatching {
            KeePassDatabase.decode(
                ByteArrayInputStream(encoded.toByteArray()),
                Credentials.from(EncryptedValue.fromString("wrong")),
                cipherProviders = BaseCiphers.entries.toList(),
            )
        }

        assertTrue(result.isFailure)
        assertFalse(result.isSuccess)
        assertEquals(null, result.getOrNull())
        assertNotNull(result.exceptionOrNull())
        assertTrue(result.exceptionOrNull() is CryptoError.InvalidKey)
    }

    private fun argon2Parameters() = KdfParameters.Argon2(
        variant = Argon2d,
        salt = ByteArray(32) { (it + 1).toByte() }.toByteString(),
        parallelism = 2U,
        memory = 1UL * 1024UL * 1024UL,
        iterations = 1UL,
        version = 0x13U,
        secretKey = "task04d-secret".encodeToByteArray().toByteString(),
        associatedData = "task04d-associated-data".encodeToByteArray().toByteString(),
    )

}
