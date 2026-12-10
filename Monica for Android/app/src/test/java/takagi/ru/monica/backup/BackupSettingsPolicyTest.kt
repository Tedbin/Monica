package takagi.ru.monica.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupSettingsPolicyTest {
    @Test
    fun `allowlisted non-secret values survive`() {
        val sanitized = BackupSettingsPolicy.sanitize(
            linkedMapOf(
                "app.locale" to "zh-CN",
                "app.theme_mode" to "dark",
                "app.auto_lock_minutes" to "5",
            )
        )

        assertEquals(3, sanitized.size)
        assertEquals("zh-CN", sanitized["app.locale"])
        assertEquals("5", sanitized["app.auto_lock_minutes"])
    }

    @Test
    fun `unknown non-secret keys are dropped`() {
        val sanitized = BackupSettingsPolicy.sanitize(
            mapOf(
                "app.locale" to "en-US",
                "app.future_visual_tweak" to "on",
            )
        )

        assertEquals(mapOf("app.locale" to "en-US"), sanitized)
    }

    @Test
    fun `allowlisted keys whose names mention passwords remain valid scalars`() {
        val sanitized = BackupSettingsPolicy.sanitize(
            mapOf(
                "app.hide_passwords" to "true",
                "app.show_password_strength" to "false",
            )
        )

        assertEquals("true", sanitized["app.hide_passwords"])
        assertEquals("false", sanitized["app.show_password_strength"])
    }

    @Test
    fun `secret keys are rejected`() {
        val keys = listOf(
            "masterPassword",
            "vault_password",
            "sessionToken",
            "keyFileBytes",
            "webdav.credential",
            "api_key",
            "privateKey",
            "cachedMdk",
        )
        keys.forEach { key ->
            try {
                BackupSettingsPolicy.sanitize(mapOf(key to "value"))
                fail("Expected secret key rejection for $key")
            } catch (_: BackupSecretMaterialException) {
                // expected
            }
        }
    }

    @Test
    fun `secret-like values under allowlisted keys are rejected`() {
        val values = listOf(
            "A".repeat(128),
            "-----BEGIN PRIVATE KEY-----\nabc",
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcdefghijklmnop",
            "line1\nline2",
            "{\"session\":\"cached\"}",
        )
        values.forEach { value ->
            try {
                BackupSettingsPolicy.sanitize(mapOf("app.locale" to value))
                fail("Expected secret-like value rejection")
            } catch (_: BackupSecretMaterialException) {
                // expected
            }
        }
    }

    @Test
    fun `key file hint keeps only a name and clean uri`() {
        val hint = BackupKeyFileHint(
            required = true,
            displayName = "vault.key",
            uriHint = "content://com.example.provider/key/vault",
        )

        assertEquals(hint, BackupKeyFileHintPolicy.sanitize(hint))
    }

    @Test
    fun `key file hint rejects uri user info query and foreign schemes`() {
        val uris = listOf(
            "content://user:secret@provider/key",
            "content://provider/key?token=secret",
            "content://provider/key#fragment",
            "https://example.com/key",
            "not a uri",
        )
        uris.forEach { uri ->
            try {
                BackupKeyFileHintPolicy.sanitize(
                    BackupKeyFileHint(required = true, displayName = "vault.key", uriHint = uri)
                )
                fail("Expected key file hint rejection for $uri")
            } catch (_: InvalidBackupKeyFileHintException) {
                // expected
            }
        }
    }

    @Test
    fun `inconsistent key file hint is rejected`() {
        try {
            BackupKeyFileHintPolicy.sanitize(
                BackupKeyFileHint(required = false, displayName = "vault.key")
            )
            fail("Expected inconsistent hint rejection")
        } catch (_: InvalidBackupKeyFileHintException) {
            // expected
        }
    }

    @Test
    fun `no hint stays null`() {
        assertNull(BackupKeyFileHintPolicy.sanitize(null))
    }

    @Test
    fun `kdbx header check accepts only encrypted signatures`() {
        assertTrue(KdbxSnapshotPolicy.isKdbxHeader(TestKdbx.bytes("payload")))
        assertFalse(KdbxSnapshotPolicy.isKdbxHeader("plaintext".toByteArray()))
        assertFalse(KdbxSnapshotPolicy.isKdbxHeader(ByteArray(3)))
    }
}
