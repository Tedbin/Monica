package takagi.ru.monica.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import app.keemobile.kotpass.models.TimeData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.utils.extractKeePassHistory
import java.time.Instant
import java.util.UUID

class KeePassHistoryExtractionTest {

    private fun createHistoryEntry(
        password: String,
        timestampEpochMilli: Long,
        title: String = "Test Entry"
    ): Entry {
        val instant = Instant.ofEpochMilli(timestampEpochMilli)
        return Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain(title),
                "Password" to EntryValue.Encrypted(EncryptedValue.fromString(password))
            ),
            times = TimeData(
                creationTime = instant,
                lastModificationTime = instant,
                lastAccessTime = instant,
                locationChanged = instant,
                expiryTime = null
            )
        )
    }

    @Test
    fun `extractKeePassHistory returns empty list when entry has no history`() {
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of("Password" to EntryValue.Plain("currentPass")),
            history = emptyList()
        )

        val result = extractKeePassHistory(entry, currentPassword = "currentPass", maxLimit = 50)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `extractKeePassHistory ignores history entries with blank or empty passwords`() {
        val history = listOf(
            createHistoryEntry("", 1000L),
            createHistoryEntry("   ", 2000L),
            createHistoryEntry("validPass1", 3000L)
        )
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of("Password" to EntryValue.Plain("currentPass")),
            history = history
        )

        val result = extractKeePassHistory(entry, currentPassword = "currentPass", maxLimit = 50)
        assertEquals(1, result.size)
        assertEquals("validPass1", result[0].password)
        assertEquals(3000L, result[0].timestamp)
    }

    @Test
    fun `extractKeePassHistory sorts history chronologically by modification time`() {
        val history = listOf(
            createHistoryEntry("pass3", 3000L),
            createHistoryEntry("pass1", 1000L),
            createHistoryEntry("pass2", 2000L)
        )
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of("Password" to EntryValue.Plain("currentPass")),
            history = history
        )

        val result = extractKeePassHistory(entry, currentPassword = "currentPass", maxLimit = 50)
        assertEquals(3, result.size)
        assertEquals("pass1", result[0].password)
        assertEquals("pass2", result[1].password)
        assertEquals("pass3", result[2].password)
    }

    @Test
    fun `extractKeePassHistory deduplicates consecutive identical passwords`() {
        val history = listOf(
            createHistoryEntry("passA", 1000L),
            createHistoryEntry("passA", 2000L),
            createHistoryEntry("passB", 3000L),
            createHistoryEntry("passB", 4000L),
            createHistoryEntry("passA", 5000L)
        )
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of("Password" to EntryValue.Plain("currentPass")),
            history = history
        )

        val result = extractKeePassHistory(entry, currentPassword = "currentPass", maxLimit = 50)
        assertEquals(3, result.size)
        assertEquals("passA", result[0].password)
        assertEquals(1000L, result[0].timestamp)
        assertEquals("passB", result[1].password)
        assertEquals(3000L, result[1].timestamp)
        assertEquals("passA", result[2].password)
        assertEquals(5000L, result[2].timestamp)
    }

    @Test
    fun `extractKeePassHistory removes the last entry if it matches current password`() {
        val history = listOf(
            createHistoryEntry("oldPass1", 1000L),
            createHistoryEntry("oldPass2", 2000L),
            createHistoryEntry("currentPass", 3000L)
        )
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of("Password" to EntryValue.Plain("currentPass")),
            history = history
        )

        val result = extractKeePassHistory(entry, currentPassword = "currentPass", maxLimit = 50)
        assertEquals(2, result.size)
        assertEquals("oldPass1", result[0].password)
        assertEquals("oldPass2", result[1].password)
    }

    @Test
    fun `extractKeePassHistory trims to maxLimit of 50`() {
        val history = (1..60).map { i ->
            createHistoryEntry("pass-$i", 1000L * i)
        }
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of("Password" to EntryValue.Plain("currentPass")),
            history = history
        )

        val result = extractKeePassHistory(entry, currentPassword = "currentPass", maxLimit = 50)
        assertEquals(50, result.size)
        assertEquals("pass-11", result.first().password)
        assertEquals("pass-60", result.last().password)
    }

    @Test
    fun `extractKeePassHistory handles fallback time when lastModificationTime is null`() {
        val instant = Instant.ofEpochMilli(7777L)
        val entryWithCreationOnly = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of("Password" to EntryValue.Plain("fallbackPass")),
            times = TimeData(
                creationTime = instant,
                lastModificationTime = null,
                lastAccessTime = null,
                locationChanged = instant,
                expiryTime = null
            )
        )
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of("Password" to EntryValue.Plain("currentPass")),
            history = listOf(entryWithCreationOnly)
        )

        val result = extractKeePassHistory(entry, currentPassword = "currentPass", maxLimit = 50)
        assertEquals(1, result.size)
        assertEquals("fallbackPass", result[0].password)
        assertEquals(7777L, result[0].timestamp)
    }

    @Test
    fun `resolveKeePassEntryPassword does not treat passkey encrypted fields as password`() {
        val entry = Entry(
            uuid = UUID.randomUUID(),
            tags = listOf("Passkey"),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("Telegram.org"),
                "UserName" to EntryValue.Plain("+13325575323"),
                "Password" to EntryValue.Plain(""),
                "AndroidApp" to EntryValue.Plain("org.telegram.messenger"),
                "AndroidApp Signature" to EntryValue.Encrypted(EncryptedValue.fromString("signature_content")),
                "KPEX_PASSKEY_PRIVATE_KEY_PEM" to EntryValue.Encrypted(EncryptedValue.fromString("-----BEGIN PRIVATE KEY-----\nMIG...==\n-----END PRIVATE KEY-----")),
                "KPEX_PASSKEY_CREDENTIAL_ID" to EntryValue.Encrypted(EncryptedValue.fromString("cred_id_content"))
            )
        )

        val resolved = takagi.ru.monica.utils.resolveKeePassEntryPassword(entry)
        assertEquals("", resolved)
    }
}
