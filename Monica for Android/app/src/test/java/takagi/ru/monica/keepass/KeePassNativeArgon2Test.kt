package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.PreparedKey
import app.keemobile.kotpass.database.header.KdfParameters
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.rustcore.RustKeePassArgon2Core

class KeePassNativeArgon2Test {

    @Test
    fun `RustKeePassArgon2Core rejects non-positive or invalid work parameters`() {
        val password = ByteArray(16) { 1 }
        val salt = ByteArray(16) { 2 }

        // Negative or zero iterations
        assertNull(RustKeePassArgon2Core.derive(0, 0x13, password, salt, null, null, 0L, 1, 1024L, 32))
        assertNull(RustKeePassArgon2Core.derive(0, 0x13, password, salt, null, null, -1L, 1, 1024L, 32))

        // Negative or zero parallelism
        assertNull(RustKeePassArgon2Core.derive(0, 0x13, password, salt, null, null, 1L, 0, 1024L, 32))
        assertNull(RustKeePassArgon2Core.derive(0, 0x13, password, salt, null, null, 1L, -1, 1024L, 32))

        // Non-positive memory
        assertNull(RustKeePassArgon2Core.derive(0, 0x13, password, salt, null, null, 1L, 1, 0L, 32))
        assertNull(RustKeePassArgon2Core.derive(0, 0x13, password, salt, null, null, 1L, 1, -1024L, 32))

        // Non-positive output length
        assertNull(RustKeePassArgon2Core.derive(0, 0x13, password, salt, null, null, 1L, 1, 1024L, 0))
        assertNull(RustKeePassArgon2Core.derive(0, 0x13, password, salt, null, null, 1L, 1, 1024L, -1))

        // Unsupported variant (1 is Argon2i, which is not supported in KDBX KDF)
        assertNull(RustKeePassArgon2Core.derive(1, 0x13, password, salt, null, null, 1L, 1, 1024L, 32))
        assertNull(RustKeePassArgon2Core.derive(99, 0x13, password, salt, null, null, 1L, 1, 1024L, 32))
    }

    @Test
    fun `Argon2 key derivation computes valid 32-byte keys for Argon2d and Argon2id`() {
        val credentials = Credentials.from(EncryptedValue.fromString("benchmark-password"))
        val salt = ByteArray(32) { (it + 1).toByte() }.toByteString()

        // Argon2d v13
        val dParams = KdfParameters.Argon2(
            variant = KdfParameters.Argon2.Variant.Argon2d,
            salt = salt,
            parallelism = 1U,
            memory = 1UL * 1024UL * 1024UL,
            iterations = 1UL,
            version = 0x13U,
            secretKey = null,
            associatedData = null,
        )
        val dKey = PreparedKey.prepare(dParams, credentials).consumeOnce(credentials).second
        assertEquals(32, dKey.size)
        assertTrue(dKey.any { it != 0.toByte() })

        // Argon2id v13
        val idParams = KdfParameters.Argon2(
            variant = KdfParameters.Argon2.Variant.Argon2id,
            salt = salt,
            parallelism = 1U,
            memory = 1UL * 1024UL * 1024UL,
            iterations = 1UL,
            version = 0x13U,
            secretKey = null,
            associatedData = null,
        )
        val idKey = PreparedKey.prepare(idParams, credentials).consumeOnce(credentials).second
        assertEquals(32, idKey.size)
        assertTrue(idKey.any { it != 0.toByte() })

        // Argon2d and Argon2id produce different outputs
        assertTrue(!dKey.contentEquals(idKey))
    }

    @Test
    fun `Argon2 with secret and associated data computes deterministic digest`() {
        val credentials = Credentials.from(EncryptedValue.fromString("test-password"))
        val salt = "test-salt-16bytes-padded".toByteArray().toByteString()
        val secret = "my-secret-key".toByteArray().toByteString()
        val ad = "associated-metadata".toByteArray().toByteString()

        val paramsWithSecret = KdfParameters.Argon2(
            variant = KdfParameters.Argon2.Variant.Argon2id,
            salt = salt,
            parallelism = 1U,
            memory = 1UL * 1024UL * 1024UL,
            iterations = 1UL,
            version = 0x13U,
            secretKey = secret,
            associatedData = ad,
        )

        val key1 = PreparedKey.prepare(paramsWithSecret, credentials).consumeOnce(credentials).second
        val key2 = PreparedKey.prepare(paramsWithSecret, credentials).consumeOnce(credentials).second
        assertArrayEquals(key1, key2)

        val paramsWithoutSecret = KdfParameters.Argon2(
            variant = KdfParameters.Argon2.Variant.Argon2id,
            salt = salt,
            parallelism = 1U,
            memory = 1UL * 1024UL * 1024UL,
            iterations = 1UL,
            version = 0x13U,
            secretKey = null,
            associatedData = null,
        )
        val keyWithoutSecret = PreparedKey.prepare(paramsWithoutSecret, credentials).consumeOnce(credentials).second
        assertTrue(!key1.contentEquals(keyWithoutSecret))
    }
}
