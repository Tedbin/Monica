package takagi.ru.monica.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.PasswordEntry

class SecurityAnalysisPurePasskeyExclusionTest {

    private fun entry(
        id: Long,
        title: String,
        password: String,
        passkeyBindings: String = "[]"
    ): PasswordEntry = PasswordEntry(
        id = id,
        title = title,
        website = "https://github.com",
        username = "alice",
        password = password,
        passkeyBindings = passkeyBindings
    )

    @Test
    fun `pure passkey is detected and excluded from analysis`() {
        val purePasskey = entry(1L, "GitHub [Passkey]", "")
        assertTrue(purePasskey.isPurePasskeyEntry { it })

        val passwords = listOf(purePasskey)
        val eligible = passwords.filterNot { it.isPurePasskeyEntry { p -> p } }
        assertTrue(eligible.isEmpty())
    }

    @Test
    fun `passkey login with real password is not excluded from analysis`() {
        val passkeyWithPassword = entry(2L, "GitHub [Passkey]", "StrongPass123!")
        assertFalse(passkeyWithPassword.isPurePasskeyEntry { it })

        val passwords = listOf(passkeyWithPassword)
        val eligible = passwords.filterNot { it.isPurePasskeyEntry { p -> p } }
        assertEquals(1, eligible.size)
        assertEquals(2L, eligible.single().id)
    }

    @Test
    fun `regular login with only passkey bindings is not excluded from analysis`() {
        val loginWithBindings = entry(
            3L,
            "GitHub",
            "StrongPass123!",
            passkeyBindings = """[{"credentialId":"cred-1","rpId":"github.com"}]"""
        )
        assertFalse(loginWithBindings.isPurePasskeyEntry { it })

        val passwords = listOf(loginWithBindings)
        val eligible = passwords.filterNot { it.isPurePasskeyEntry { p -> p } }
        assertEquals(1, eligible.size)
        assertEquals(3L, eligible.single().id)
    }

    @Test
    fun `regular login with empty password is not excluded so it gets flagged as weak`() {
        val emptyPasswordLogin = entry(4L, "GitHub", "")
        assertFalse(emptyPasswordLogin.isPurePasskeyEntry { it })

        val passwords = listOf(emptyPasswordLogin)
        val eligible = passwords.filterNot { it.isPurePasskeyEntry { p -> p } }
        assertEquals(1, eligible.size)
        assertEquals(4L, eligible.single().id)
    }

    @Test
    fun `mixed entries only exclude pure passkeys`() {
        val purePasskey = entry(1L, "GitHub [Passkey]", "")
        val passkeyWithPassword = entry(2L, "GitHub [Passkey]", "StrongPass123!")
        val loginWithBindings = entry(3L, "GitHub", "StrongPass123!", """[{"credentialId":"cred-1"}]""")
        val emptyPasswordLogin = entry(4L, "GitHub", "")

        val all = listOf(purePasskey, passkeyWithPassword, loginWithBindings, emptyPasswordLogin)
        val eligible = all.filterNot { it.isPurePasskeyEntry { p -> p } }

        assertEquals(listOf(2L, 3L, 4L), eligible.map { it.id })
    }
}
