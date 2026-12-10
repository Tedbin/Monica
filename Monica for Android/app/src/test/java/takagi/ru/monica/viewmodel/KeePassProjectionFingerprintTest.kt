package takagi.ru.monica.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeePassProjectionFingerprintTest {

    @Test
    fun `identical secrets produce the same digest`() {
        assertEquals(
            keePassProjectionFingerprint("secret", "JBSWY3DPEHPK3PXP"),
            keePassProjectionFingerprint("secret", "JBSWY3DPEHPK3PXP")
        )
    }

    @Test
    fun `changed password changes the digest`() {
        assertNotEquals(
            keePassProjectionFingerprint("original", ""),
            keePassProjectionFingerprint("rotated", "")
        )
    }

    @Test
    fun `changed authenticator key changes the digest`() {
        assertNotEquals(
            keePassProjectionFingerprint("secret", "JBSWY3DPEHPK3PXP"),
            keePassProjectionFingerprint("secret", "GEZDGNBVGY3TQOJQ")
        )
    }

    @Test
    fun `field boundary cannot be shifted between secret and key`() {
        assertNotEquals(
            keePassProjectionFingerprint("ab", "c"),
            keePassProjectionFingerprint("a", "bc")
        )
    }

    @Test
    fun `digest is a stable lowercase sha256 hex string`() {
        val digest = keePassProjectionFingerprint("secret", "key")
        assertEquals(64, digest.length)
        assertTrue(digest.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `current ciphertext schemes stay on the fast path`() {
        assertTrue(isKeePassProjectionCiphertextCurrent("", masterPasswordSet = true))
        assertTrue(isKeePassProjectionCiphertextCurrent("MDK|payload", masterPasswordSet = true))
        assertTrue(isKeePassProjectionCiphertextCurrent("C2|payload", masterPasswordSet = false))
    }

    @Test
    fun `legacy and C2-with-master schemes fall back to the full write path`() {
        assertTrue(!isKeePassProjectionCiphertextCurrent("C2|payload", masterPasswordSet = true))
        assertTrue(!isKeePassProjectionCiphertextCurrent("V2|payload", masterPasswordSet = false))
    }
}
