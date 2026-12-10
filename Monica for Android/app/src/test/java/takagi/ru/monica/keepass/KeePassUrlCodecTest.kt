package takagi.ru.monica.keepass

import app.keemobile.kotpass.models.Entry
import app.keemobile.kotpass.models.EntryFields
import app.keemobile.kotpass.models.EntryValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class KeePassUrlCodecTest {

    @Test
    fun isAdditionalUrlField_matchesKp2aAndKeepassDxAttributes() {
        // KeePassXC / KP2A
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("KP2A_URL"))
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("kp2a_url"))
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("KP2A_URL_1"))
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("kp2a_url_1"))
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("KP2A_URL_2"))
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("KP2A_URL1"))

        // KeePassDX
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("URL_1"))
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("url_1"))
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("URL_2"))
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("url_2"))
        assertTrue(KeePassUrlCodec.isAdditionalUrlField("URL1"))

        // Standard or other custom fields
        assertFalse(KeePassUrlCodec.isAdditionalUrlField("URL"))
        assertFalse(KeePassUrlCodec.isAdditionalUrlField("Url"))
        assertFalse(KeePassUrlCodec.isAdditionalUrlField("Website"))
        assertFalse(KeePassUrlCodec.isAdditionalUrlField("Title"))
        assertFalse(KeePassUrlCodec.isAdditionalUrlField("KP2A_URL_FOO"))
        assertFalse(KeePassUrlCodec.isAdditionalUrlField("URL_CUSTOM"))
        assertFalse(KeePassUrlCodec.isAdditionalUrlField(""))
    }

    @Test
    fun additionalUrlFieldName_followsKp2aConvention() {
        assertEquals("KP2A_URL", KeePassUrlCodec.additionalUrlFieldName(0))
        assertEquals("KP2A_URL_1", KeePassUrlCodec.additionalUrlFieldName(1))
        assertEquals("KP2A_URL_2", KeePassUrlCodec.additionalUrlFieldName(2))
        assertEquals("KP2A_URL_3", KeePassUrlCodec.additionalUrlFieldName(3))
    }

    @Test
    fun toKeePassFields_encodesMultipleUrlsIntoKp2aAttributes() {
        val raw = "https://example.com, https://sub.example.com, https://admin.example.com"
        val fields = KeePassUrlCodec.toKeePassFields(raw)

        assertEquals(3, fields.size)
        assertEquals("URL" to EntryValue.Plain("https://example.com"), fields[0])
        assertEquals("KP2A_URL" to EntryValue.Plain("https://sub.example.com"), fields[1])
        assertEquals("KP2A_URL_1" to EntryValue.Plain("https://admin.example.com"), fields[2])
    }

    @Test
    fun toKeePassFields_deduplicatesUrlsBeforeEncoding() {
        val raw = "https://example.com, https://example.com/, http://example.com, https://sub.example.com"
        val fields = KeePassUrlCodec.toKeePassFields(raw)

        assertEquals(2, fields.size)
        assertEquals("URL" to EntryValue.Plain("https://example.com"), fields[0])
        assertEquals("KP2A_URL" to EntryValue.Plain("https://sub.example.com"), fields[1])
    }

    @Test
    fun toKeePassFields_handlesEmptyAndSingleUrl() {
        val emptyFields = KeePassUrlCodec.toKeePassFields("")
        assertEquals(1, emptyFields.size)
        assertEquals("URL" to EntryValue.Plain(""), emptyFields[0])

        val singleFields = KeePassUrlCodec.toKeePassFields("https://example.com")
        assertEquals(1, singleFields.size)
        assertEquals("URL" to EntryValue.Plain("https://example.com"), singleFields[0])
    }

    @Test
    fun extractUrls_readsKeePassXcAndKp2aAttributes() {
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("Test Entry"),
                "URL" to EntryValue.Plain("https://primary.com"),
                "KP2A_URL" to EntryValue.Plain("https://secondary.com"),
                "KP2A_URL_1" to EntryValue.Plain("https://tertiary.com")
            )
        )

        val urls = KeePassUrlCodec.extractUrls(entry)
        assertEquals(listOf("https://primary.com", "https://secondary.com", "https://tertiary.com"), urls)
        assertEquals("https://primary.com, https://secondary.com, https://tertiary.com", KeePassUrlCodec.extractUrlString(entry))
    }

    @Test
    fun extractUrls_readsKeepassDxAttributes() {
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("Test Entry"),
                "URL" to EntryValue.Plain("https://primary.com"),
                "URL_1" to EntryValue.Plain("https://secondary.com"),
                "URL_2" to EntryValue.Plain("https://tertiary.com")
            )
        )

        val urls = KeePassUrlCodec.extractUrls(entry)
        assertEquals(listOf("https://primary.com", "https://secondary.com", "https://tertiary.com"), urls)
        assertEquals("https://primary.com, https://secondary.com, https://tertiary.com", KeePassUrlCodec.extractUrlString(entry))
    }

    @Test
    fun extractUrls_supportsLegacyCommaSeparatedStandardUrl() {
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("Legacy Entry"),
                "URL" to EntryValue.Plain("https://first.com, https://second.com")
            )
        )

        val urls = KeePassUrlCodec.extractUrls(entry)
        assertEquals(listOf("https://first.com", "https://second.com"), urls)
        assertEquals("https://first.com, https://second.com", KeePassUrlCodec.extractUrlString(entry))
    }

    @Test
    fun extractUrls_mergesAndDeduplicatesAcrossKp2aAndKeepassDx() {
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("Mixed Entry"),
                "URL" to EntryValue.Plain("https://primary.com"),
                "KP2A_URL" to EntryValue.Plain("https://shared.com/"),
                "URL_1" to EntryValue.Plain("http://shared.com"),
                "URL_2" to EntryValue.Plain("https://dx-only.com")
            )
        )

        val urls = KeePassUrlCodec.extractUrls(entry)
        assertEquals(
            listOf("https://primary.com", "https://shared.com/", "https://dx-only.com"),
            urls
        )
    }

    @Test
    fun extractUrls_recoversWhenPrimaryUrlIsEmptyButAdditionalExist() {
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("No Primary URL"),
                "URL" to EntryValue.Plain(""),
                "KP2A_URL" to EntryValue.Plain("https://backup.com")
            )
        )

        val urls = KeePassUrlCodec.extractUrls(entry)
        assertEquals(listOf("https://backup.com"), urls)
        assertEquals("https://backup.com", KeePassUrlCodec.extractUrlString(entry))
    }

    @Test
    fun extractUrls_deduplicatesDualWrittenKp2aAndDxFields() {
        // Simulate an entry written by Monica with dual-write format
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of(
                "Title" to EntryValue.Plain("Dual Write Entry"),
                "URL" to EntryValue.Plain("https://primary.com"),
                "KP2A_URL_1" to EntryValue.Plain("https://secondary.com"),
                "URL_1" to EntryValue.Plain("https://secondary.com"),
                "KP2A_URL_2" to EntryValue.Plain("https://tertiary.com"),
                "URL_2" to EntryValue.Plain("https://tertiary.com")
            )
        )

        val urls = KeePassUrlCodec.extractUrls(entry)
        // Should deduplicate: each URL appears once despite dual-write
        assertEquals(
            listOf("https://primary.com", "https://secondary.com", "https://tertiary.com"),
            urls
        )
    }

    @Test
    fun toKeePassFields_roundTripPreservesUrls() {
        val originalUrls = listOf("https://a.com", "https://b.com", "https://c.com")
        val fields = KeePassUrlCodec.toKeePassFields(originalUrls)

        // Build an entry from the fields
        val entry = Entry(
            uuid = UUID.randomUUID(),
            fields = EntryFields.of(*fields.toTypedArray())
        )

        // Extract should recover the same URLs without duplicates
        val extracted = KeePassUrlCodec.extractUrls(entry)
        assertEquals(originalUrls, extracted)
    }
}
