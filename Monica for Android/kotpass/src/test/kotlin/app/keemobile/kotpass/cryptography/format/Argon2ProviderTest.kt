package app.keemobile.kotpass.cryptography.format

import app.keemobile.kotpass.cryptography.engines.Argon2Engine
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Argon2ProviderTest {
    @After
    fun clearProvider() {
        Argon2Kdf.installProvider(null)
    }

    @Test
    fun `provider receives full KDBX Argon2 parameters`() {
        var received: List<Any?>? = null
        Argon2Kdf.installProvider { variant, version, password, salt, secret, ad, iterations, lanes, memory, outputLength ->
            received = listOf(variant, version, password, salt, secret, ad, iterations, lanes, memory, outputLength)
            ByteArray(outputLength) { 0x5a.toByte() }
        }

        val result = transform(secretKey = byteArrayOf(3), associatedData = byteArrayOf(4))

        assertArrayEquals(ByteArray(32) { 0x5a }, result)
        assertEquals(0, received?.get(0))
        assertEquals(19, received?.get(1))
        assertArrayEquals(byteArrayOf(1, 2), received?.get(2) as ByteArray)
        assertArrayEquals(byteArrayOf(9, 9), received?.get(3) as ByteArray)
        assertArrayEquals(byteArrayOf(3), received?.get(4) as ByteArray)
        assertArrayEquals(byteArrayOf(4), received?.get(5) as ByteArray)
        assertEquals(3L, received?.get(6))
        assertEquals(2, received?.get(7))
        assertEquals(32L * 1024, received?.get(8))
        assertEquals(32, received?.get(9))
    }

    @Test
    fun `null provider result falls back to Kotpass Argon2d`() {
        Argon2Kdf.installProvider { _, _, _, _, _, _, _, _, _, _ -> null }

        val result = transform(
            password = ByteArray(32) { 1 },
            salt = ByteArray(16) { 2 },
            secretKey = ByteArray(8) { 3 },
            associatedData = ByteArray(12) { 4 },
            iterations = 3u,
            parallelism = 4u,
            memoryBytes = 32uL * 1024uL,
        )

        assertArrayEquals(
            "512b391b6f1162975371d30919734294f868e3be3984f3c1a13a4db9fabe4acb".hexBytes(),
            result,
        )
    }

    @Test
    fun `fallback rejects an unknown Argon2 version instead of changing the algorithm`() {
        assertThrows(IllegalArgumentException::class.java) {
            Argon2Engine.Version.from(0x12U)
        }
    }

    private fun transform(
        password: ByteArray = byteArrayOf(1, 2),
        salt: ByteArray = byteArrayOf(9, 9),
        secretKey: ByteArray? = null,
        associatedData: ByteArray? = null,
        iterations: ULong = 3u,
        parallelism: UInt = 2u,
        memoryBytes: ULong = 32uL * 1024uL,
    ): ByteArray = Argon2Kdf.transformKey(
        variant = Argon2Engine.Variant.Argon2d,
        version = Argon2Engine.Version.Ver13,
        password = password,
        secretKey = secretKey,
        additional = associatedData,
        salt = salt,
        iterations = iterations,
        parallelism = parallelism,
        memory = memoryBytes,
    )

    private fun String.hexBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
