package takagi.ru.monica.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordEntryPasskeyPlaceholderTest {

    private fun entry(title: String, password: String): PasswordEntry = PasswordEntry(
        title = title,
        website = "",
        username = "",
        password = password
    )

    @Test
    fun placeholderIsDetectedWhenStoredCiphertextResolvesToEmptyPassword() {
        // Persisted rows keep the Monica ciphertext in `password`; encrypting "" still yields a
        // non-empty payload, so the column alone can never tell a placeholder from a real entry.
        val placeholder = entry("GitHub [Passkey]", "MONICA_MDK:Y2lwaGVydGV4dA==")

        assertTrue(placeholder.isPurePasskeyEntry { "" })
    }

    @Test
    fun placeholderTitleWithRealPasswordIsNotPurePasskey() {
        val real = entry("GitHub [Passkey]", "MONICA_MDK:Y2lwaGVydGV4dA==")

        assertFalse(real.isPurePasskeyEntry { "real-password" })
    }

    @Test
    fun regularTitleIsNeverPurePasskey() {
        val regular = entry("GitHub", "MONICA_MDK:Y2lwaGVydGV4dA==")

        assertFalse(regular.isPurePasskeyEntry { "" })
    }

    @Test
    fun undecodablePasswordKeepsEntryVisible() {
        val unreadable = entry("GitHub [Passkey]", "MONICA_MDK:Y2lwaGVydGV4dA==")

        assertFalse(unreadable.isPurePasskeyEntry { null })
    }

    @Test
    fun defaultResolverStillMatchesPlaintextRows() {
        assertTrue(entry("GitHub [Passkey]", "").isPurePasskeyEntry())
        assertTrue(entry("GitHub[Passkey]", "").isPurePasskeyEntry())
        assertFalse(entry("GitHub [Passkey]", "plain").isPurePasskeyEntry())
    }
}
