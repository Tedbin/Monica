package takagi.ru.monica.rustcore

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RustKeePassArgon2InstrumentedTest {
    @Test
    fun argon2dV13WithSecretAndAssociatedDataMatchesKotpassKnownAnswer() {
        val expected = hexToBytes("512b391b6f1162975371d30919734294f868e3be3984f3c1a13a4db9fabe4acb")
        val result = RustKeePassArgon2Core.derive(
            variant = 0,
            version = 0x13,
            password = ByteArray(32) { 1 },
            salt = ByteArray(16) { 2 },
            secretKey = ByteArray(8) { 3 },
            associatedData = ByteArray(12) { 4 },
            iterations = 3,
            parallelism = 4,
            memoryBytes = 32L * 1024,
            outputLength = 32,
        )

        assertNotNull("Rust Argon2 JNI returned null", result)
        assertArrayEquals(expected, result)
    }

    private fun hexToBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { index ->
        hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
}
