package takagi.ru.monica.keepass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.data.CustomField
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.dedup.DedupConflictPolicy
import java.util.Date

class KeePassInPlaceCleanerTest {

    private fun testEntry(
        id: Long,
        title: String = "GitHub",
        username: String = "alice",
        password: String = "pass123",
        website: String = "https://github.com",
        notes: String = "",
        updatedAt: Date = Date(1000L),
        keepassDatabaseId: Long? = 1L
    ): PasswordEntry = PasswordEntry(
        id = id,
        title = title,
        username = username,
        password = password,
        website = website,
        notes = notes,
        createdAt = Date(500L),
        updatedAt = updatedAt,
        keepassDatabaseId = keepassDatabaseId
    )

    @Test
    fun `computeIdentityKey groups matching entries by website and username`() {
        val entry1 = testEntry(1, title = "GitHub Web", username = "Alice@example.com", website = "https://github.com/login")
        val entry2 = testEntry(2, title = "GitHub App", username = "alice@example.com", website = "github.com")

        val key1 = KeePassInPlaceCleaner.computeIdentityKey(entry1)
        val key2 = KeePassInPlaceCleaner.computeIdentityKey(entry2)

        assertEquals(key1, key2)
    }

    @Test
    fun `computeIdentityKey groups matching entries by title and password when username is empty`() {
        val entry1 = testEntry(1, title = "WiFi Home", username = "", password = "secret_wifi_password", website = "")
        val entry2 = testEntry(2, title = "wifi home", username = "", password = "secret_wifi_password", website = "")

        val key1 = KeePassInPlaceCleaner.computeIdentityKey(entry1)
        val key2 = KeePassInPlaceCleaner.computeIdentityKey(entry2)

        assertEquals(key1, key2)
    }

    @Test
    fun `computeIdentityKey clusters persisted rows through the resolved plaintext password`() {
        // Rows loaded from Room carry the Monica ciphertext in `password`, and AES/GCM uses a
        // fresh IV per write, so the same plaintext produces different ciphertexts.
        val entry1 = testEntry(1, title = "WiFi Home", username = "", password = "MONICA_MDK:AAAA", website = "")
        val entry2 = testEntry(2, title = "wifi home", username = "", password = "MONICA_MDK:BBBB", website = "")

        val resolvePassword: (PasswordEntry) -> String = { "secret_wifi_password" }

        assertEquals(
            KeePassInPlaceCleaner.computeIdentityKey(entry1, resolvePassword),
            KeePassInPlaceCleaner.computeIdentityKey(entry2, resolvePassword)
        )
    }

    @Test
    fun `computeIdentityKey keeps persisted rows apart when the resolved plaintext differs`() {
        val entry1 = testEntry(1, title = "WiFi Home", username = "", password = "MONICA_MDK:AAAA", website = "")
        val entry2 = testEntry(2, title = "WiFi Home", username = "", password = "MONICA_MDK:BBBB", website = "")

        assertNotEquals(
            KeePassInPlaceCleaner.computeIdentityKey(entry1) { "first_password" },
            KeePassInPlaceCleaner.computeIdentityKey(entry2) { "second_password" }
        )
    }

    @Test
    fun `computeIdentityKey does not embed the plaintext password in the cluster key`() {
        val entry = testEntry(1, title = "WiFi Home", username = "", password = "MONICA_MDK:AAAA", website = "")

        val key = KeePassInPlaceCleaner.computeIdentityKey(entry) { "secret_wifi_password" }

        assertFalse(key.contains("secret_wifi_password"))
    }

    @Test
    fun `detectConflictFields compares resolved plaintext passwords`() {
        val entry1 = testEntry(1, password = "MONICA_MDK:AAAA", notes = "notesA")
        val entry2 = testEntry(2, password = "MONICA_MDK:BBBB", notes = "notesA")

        val samePlaintext = KeePassInPlaceCleaner.detectConflictFields(
            entries = listOf(entry1, entry2),
            customFieldsByEntry = emptyMap(),
            resolvePassword = { "same_password" }
        )
        val differentPlaintext = KeePassInPlaceCleaner.detectConflictFields(
            entries = listOf(entry1, entry2),
            customFieldsByEntry = emptyMap(),
            resolvePassword = { it.password }
        )

        assertFalse(samePlaintext.contains("Password"))
        assertTrue(differentPlaintext.contains("Password"))
    }

    @Test
    fun `findDuplicateGroups clusters persisted duplicates through the resolved password`() {
        val dup1 = testEntry(1, title = "WiFi Home", username = "", password = "MONICA_MDK:AAAA", website = "")
        val dup2 = testEntry(2, title = "WiFi Home", username = "", password = "MONICA_MDK:BBBB", website = "")

        val groups = KeePassInPlaceCleaner.findDuplicateGroups(
            entries = listOf(dup1, dup2),
            customFieldsByEntry = emptyMap(),
            resolvePassword = { "secret_wifi_password" }
        )

        assertEquals(1, groups.size)
        assertEquals(1, groups[0].duplicates.size)
    }

    @Test
    fun `selectKeeper picks most complete entry under MOST_COMPLETE policy`() {
        val minimal = testEntry(1, notes = "", updatedAt = Date(2000L))
        val complete = testEntry(2, notes = "Some important notes", updatedAt = Date(1000L)).copy(
            email = "alice@example.com",
            phone = "12345678"
        )

        val keeper = KeePassInPlaceCleaner.selectKeeper(
            entries = listOf(minimal, complete),
            customFieldsByEntry = emptyMap(),
            policy = DedupConflictPolicy.MOST_COMPLETE
        )

        assertEquals(2L, keeper.id)
    }

    @Test
    fun `selectKeeper picks newest entry under NEWEST policy`() {
        val olderComplete = testEntry(1, notes = "Older notes", updatedAt = Date(1000L)).copy(
            email = "alice@example.com"
        )
        val newer = testEntry(2, notes = "", updatedAt = Date(3000L))

        val keeper = KeePassInPlaceCleaner.selectKeeper(
            entries = listOf(olderComplete, newer),
            customFieldsByEntry = emptyMap(),
            policy = DedupConflictPolicy.NEWEST
        )

        assertEquals(2L, keeper.id)
    }

    @Test
    fun `mergePasswordGroup fills in missing fields on keeper from duplicates`() {
        val keeper = testEntry(1, notes = "", website = "https://github.com")
        val duplicate = testEntry(2, notes = "Recovered note from duplicate", website = "").copy(
            email = "alice@corp.com",
            isFavorite = true
        )

        val merged = KeePassInPlaceCleaner.mergePasswordGroup(keeper, listOf(keeper, duplicate))

        assertEquals("https://github.com", merged.website)
        assertEquals("Recovered note from duplicate", merged.notes)
        assertEquals("alice@corp.com", merged.email)
        assertTrue(merged.isFavorite)
    }

    @Test
    fun `mergeCustomFields combines unique fields and assigns to keeper`() {
        val keeper = testEntry(1)
        val duplicate = testEntry(2)

        val field1 = CustomField(id = 10, entryId = 1, title = "PIN", value = "1234", isProtected = true, sortOrder = 0)
        val field2 = CustomField(id = 20, entryId = 2, title = "Security Question", value = "Pet", isProtected = false, sortOrder = 0)
        val field2Dup = CustomField(id = 21, entryId = 2, title = "PIN", value = "1234", isProtected = true, sortOrder = 1)

        val merged = KeePassInPlaceCleaner.mergeCustomFields(
            keeper = keeper,
            entries = listOf(keeper, duplicate),
            customFieldsByEntry = mapOf(1L to listOf(field1), 2L to listOf(field2, field2Dup))
        )

        assertEquals(2, merged.size)
        assertEquals(1L, merged[0].entryId)
        assertEquals("PIN", merged[0].title)
        assertEquals(1L, merged[1].entryId)
        assertEquals("Security Question", merged[1].title)
    }

    @Test
    fun `detectConflictFields identifies differences between entries`() {
        val entry1 = testEntry(1, password = "passA", notes = "notesA")
        val entry2 = testEntry(2, password = "passB", notes = "notesA")

        val conflicts = KeePassInPlaceCleaner.detectConflictFields(
            entries = listOf(entry1, entry2),
            customFieldsByEntry = emptyMap()
        )

        assertTrue(conflicts.contains("Password"))
        assertFalse(conflicts.contains("Notes"))
    }

    @Test
    fun `findDuplicateGroups clusters duplicate entries and ignores single entries`() {
        val dup1 = testEntry(1, title = "ServiceA", username = "user1")
        val dup2 = testEntry(2, title = "ServiceA", username = "user1")
        val single = testEntry(3, title = "ServiceB", username = "user2", website = "https://unique.org")

        val groups = KeePassInPlaceCleaner.findDuplicateGroups(
            entries = listOf(dup1, dup2, single),
            customFieldsByEntry = emptyMap()
        )

        assertEquals(1, groups.size)
        assertEquals(1, groups[0].duplicates.size)
        assertEquals(2, groups[0].totalEntries)
    }

    @Test
    fun `computeIdentityKey treats different ports on LAN IP as distinct`() {
        val entry1 = testEntry(1, title = "Router UI", username = "admin", website = "http://192.168.1.1:8080")
        val entry2 = testEntry(2, title = "Portainer", username = "admin", website = "http://192.168.1.1:9000")

        val key1 = KeePassInPlaceCleaner.computeIdentityKey(entry1)
        val key2 = KeePassInPlaceCleaner.computeIdentityKey(entry2)

        assertNotEquals(key1, key2)
    }

    @Test
    fun `computeIdentityKey treats default port 80 and port 8080 on LAN IP as distinct`() {
        val entry1 = testEntry(1, title = "Router UI", username = "admin", website = "http://192.168.1.1")
        val entry2 = testEntry(2, title = "Router Alt", username = "admin", website = "http://192.168.1.1:8080")

        val key1 = KeePassInPlaceCleaner.computeIdentityKey(entry1)
        val key2 = KeePassInPlaceCleaner.computeIdentityKey(entry2)

        assertNotEquals(key1, key2)
    }

    @Test
    fun `computeIdentityKey treats HTTP 80 and HTTPS 443 on LAN IP as distinct`() {
        val entry1 = testEntry(1, title = "Router HTTP", username = "admin", website = "http://192.168.1.1")
        val entry2 = testEntry(2, title = "Router HTTPS", username = "admin", website = "https://192.168.1.1")

        val key1 = KeePassInPlaceCleaner.computeIdentityKey(entry1)
        val key2 = KeePassInPlaceCleaner.computeIdentityKey(entry2)

        assertNotEquals(key1, key2)
    }

    @Test
    fun `computeIdentityKey groups matching entries with same port and host on LAN IP`() {
        val entry1 = testEntry(1, title = "qBittorrent", username = "admin", website = "http://192.168.1.100:8080/login")
        val entry2 = testEntry(2, title = "qBittorrent Web", username = "admin", website = "http://192.168.1.100:8080")

        val key1 = KeePassInPlaceCleaner.computeIdentityKey(entry1)
        val key2 = KeePassInPlaceCleaner.computeIdentityKey(entry2)

        assertEquals(key1, key2)
    }

    @Test
    fun `computeIdentityKey treats different localhost ports as distinct`() {
        val entry1 = testEntry(1, title = "React Dev", username = "developer", website = "http://localhost:3000")
        val entry2 = testEntry(2, title = "Backend Dev", username = "developer", website = "http://localhost:8080")

        val key1 = KeePassInPlaceCleaner.computeIdentityKey(entry1)
        val key2 = KeePassInPlaceCleaner.computeIdentityKey(entry2)

        assertNotEquals(key1, key2)
    }

    @Test
    fun `computeIdentityKey treats different ports on public domain as distinct`() {
        val entry1 = testEntry(1, title = "GitLab", username = "dev", website = "http://gitlab.example.com:8080")
        val entry2 = testEntry(2, title = "Jenkins", username = "dev", website = "http://gitlab.example.com:9000")

        val key1 = KeePassInPlaceCleaner.computeIdentityKey(entry1)
        val key2 = KeePassInPlaceCleaner.computeIdentityKey(entry2)

        assertNotEquals(key1, key2)
    }

    @Test
    fun `findDuplicateGroups does not cluster LAN IPs with different ports`() {
        val entry1 = testEntry(1, title = "OpenWrt", username = "root", website = "http://192.168.1.1:80")
        val entry2 = testEntry(2, title = "Portainer", username = "root", website = "http://192.168.1.1:9000")
        val entry3 = testEntry(3, title = "qBittorrent", username = "root", website = "http://192.168.1.1:8080")

        val groups = KeePassInPlaceCleaner.findDuplicateGroups(
            entries = listOf(entry1, entry2, entry3),
            customFieldsByEntry = emptyMap()
        )

        assertTrue(groups.isEmpty())
    }
}
