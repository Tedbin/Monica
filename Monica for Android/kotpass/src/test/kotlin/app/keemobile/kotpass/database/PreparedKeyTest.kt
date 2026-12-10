package app.keemobile.kotpass.database

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.header.KdfParameters
import app.keemobile.kotpass.models.Meta
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class PreparedKeyTest {

    private fun testArgon2Parameters() = KdfParameters.Argon2(
        salt = ByteArray(32) { (it + 5).toByte() }.toByteString(),
        parallelism = 1U,
        memory = 1UL * 1024UL * 1024UL,
        iterations = 1UL,
        version = 0x13U,
        secretKey = ByteString.EMPTY,
        associatedData = ByteString.EMPTY,
        variant = KdfParameters.Argon2.Variant.Argon2d,
    )

    private fun createTestDatabase(name: String, passphrase: String = "test-passphrase"): KeePassDatabase.Ver4x {
        val credentials = Credentials.from(EncryptedValue.fromString(passphrase))
        val base = KeePassDatabase.Ver4x.create(
            rootName = "Root",
            meta = Meta(name = name),
            credentials = credentials,
        )
        return base.copy(
            header = base.header.copy(
                kdfParameters = testArgon2Parameters()
            )
        )
    }

    @Test
    fun `prepare and consumeOnce returns kdf parameters and valid key`() {
        val credentials = Credentials.from(EncryptedValue.fromString("secret-password"))
        val kdfParams = testArgon2Parameters()

        val preparedKey = PreparedKey.prepare(kdfParams, credentials)
        val (returnedParams, key) = preparedKey.consumeOnce(credentials)

        assertEquals(kdfParams, returnedParams)
        assertEquals(32, key.size)
        assertTrue(key.any { it != 0.toByte() })
    }

    @Test
    fun `consumeOnce cannot be called twice`() {
        val credentials = Credentials.from(EncryptedValue.fromString("secret-password"))
        val kdfParams = testArgon2Parameters()

        val preparedKey = PreparedKey.prepare(kdfParams, credentials)
        preparedKey.consumeOnce(credentials)

        val error = assertThrows(IllegalStateException::class.java) {
            preparedKey.consumeOnce(credentials)
        }
        assertTrue(error.message.orEmpty().contains("already been consumed or closed"))
    }

    @Test
    fun `close zeroizes key and rejects subsequent consume`() {
        val credentials = Credentials.from(EncryptedValue.fromString("secret-password"))
        val kdfParams = testArgon2Parameters()

        val preparedKey = PreparedKey.prepare(kdfParams, credentials)
        preparedKey.close()

        val error = assertThrows(IllegalStateException::class.java) {
            preparedKey.consumeOnce(credentials)
        }
        assertTrue(error.message.orEmpty().contains("already been consumed or closed"))
    }

    @Test
    fun `credentials mismatch throws SecurityException on consume`() {
        val credentials1 = Credentials.from(EncryptedValue.fromString("password-1"))
        val credentials2 = Credentials.from(EncryptedValue.fromString("password-2"))
        val kdfParams = testArgon2Parameters()

        val preparedKey = PreparedKey.prepare(kdfParams, credentials1)

        val error = assertThrows(SecurityException::class.java) {
            preparedKey.consumeOnce(credentials2)
        }
        assertTrue(error.message.orEmpty().contains("Credentials identity changed"))
    }

    @Test
    fun `encodeCandidate with preparedKey encodes database and verifies with lease`() {
        val credentials = Credentials.from(EncryptedValue.fromString("my-vault-pass"))
        val database = createTestDatabase("PrecomputedDb", "my-vault-pass")
        val kdfParams = testArgon2Parameters()

        val preparedKey = PreparedKey.prepare(kdfParams, credentials)
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output, preparedKey = preparedKey)
        val candidateBytes = output.toByteArray()
        assertTrue(candidateBytes.isNotEmpty())

        // Verify that the candidate can be reopened via lease
        val reopened = lease.reopenSameArtifact(
            input = ByteArrayInputStream(candidateBytes),
            credentials = credentials
        )
        assertNotNull(reopened)
        assertEquals("PrecomputedDb", reopened.content.meta.name)

        // Verify that standard Decoder can also open the candidate artifact directly
        val decodedDirectly = KeePassDatabase.decode(
            ByteArrayInputStream(candidateBytes),
            credentials
        )
        assertNotNull(decodedDirectly)
        assertEquals("PrecomputedDb", decodedDirectly.content.meta.name)
    }

    @Test
    fun `encodeCandidate with mismatched kdf work profile throws IllegalArgumentException and leaves key unconsumed`() {
        val credentials = Credentials.from(EncryptedValue.fromString("my-vault-pass"))
        val database = createTestDatabase("Db", "my-vault-pass")
        val differentParams = testArgon2Parameters().copy(
            memory = 2UL * 1024UL * 1024UL
        )
        val preparedKey = PreparedKey.prepare(differentParams, credentials)
        val output = ByteArrayOutputStream()

        val error = assertThrows(IllegalArgumentException::class.java) {
            database.encodeCandidate(output, preparedKey = preparedKey)
        }
        assertTrue(error.message.orEmpty().contains("does not match database header KDF profile"))

        // Key was not consumed by the rejected encode
        val (params, key) = preparedKey.consumeOnce(credentials)
        assertEquals(differentParams, params)
        assertTrue(key.any { it != 0.toByte() })
        preparedKey.close()
    }

    @Test
    fun `encodeCandidate with different salt but matching work profile succeeds`() {
        val credentials = Credentials.from(EncryptedValue.fromString("my-vault-pass"))
        val database = createTestDatabase("Db", "my-vault-pass")
        val freshSaltParams = testArgon2Parameters().copy(
            salt = ByteArray(32) { (it + 99).toByte() }.toByteString()
        )
        val preparedKey = PreparedKey.prepare(freshSaltParams, credentials)
        val output = ByteArrayOutputStream()

        val lease = database.encodeCandidate(output, preparedKey = preparedKey)
        val candidateBytes = output.toByteArray()
        assertTrue(candidateBytes.isNotEmpty())

        val reopened = lease.reopenSameArtifact(
            input = ByteArrayInputStream(candidateBytes),
            credentials = credentials
        )
        assertNotNull(reopened)
    }
}

