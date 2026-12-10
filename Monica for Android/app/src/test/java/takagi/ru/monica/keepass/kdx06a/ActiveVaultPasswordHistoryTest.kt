package takagi.ru.monica.keepass.kdx06a

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import takagi.ru.monica.keepass.ActiveVaultAccessAuthority
import takagi.ru.monica.keepass.ActiveVaultEntry
import takagi.ru.monica.keepass.ActiveVaultHistoryEntry
import takagi.ru.monica.keepass.ActiveVaultPasswordProjection
import takagi.ru.monica.keepass.ActiveVaultPresentationIdentity
import takagi.ru.monica.keepass.kdx05a.Kdx05aFixture

class ActiveVaultPasswordHistoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `detail projects KDBX history newest first without blanks duplicates or current password`() {
        val file = Kdx05aFixture.writeActiveWithHistory(folder)
        val authority = ActiveVaultAccessAuthority()
        val lease = Kdx06aSupport.open(authority, file)

        val entry = Kdx06aSupport.success(
            authority.detail(lease, Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE))
        )

        assertEquals(
            listOf(Kdx05aFixture.HISTORY_NEWER_SECRET, Kdx05aFixture.HISTORY_OLDEST_SECRET),
            entry.history.map { it.password },
        )
        assertTrue(entry.history[0].lastUsedAtMillis > entry.history[1].lastUsedAtMillis)
    }

    @Test
    fun `detail without KDBX history stays empty`() {
        val file = Kdx05aFixture.writeActive(folder)
        val authority = ActiveVaultAccessAuthority()
        val lease = Kdx06aSupport.open(authority, file)

        val entry = Kdx06aSupport.success(
            authority.detail(lease, Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE))
        )

        assertTrue(entry.history.isEmpty())
    }

    @Test
    fun `history rows keep negative presentation handles and parent identity`() {
        val entry = ActiveVaultEntry(
            databaseId = Kdx05aFixture.DATABASE_ID,
            uuid = Kdx05aFixture.uuid(Kdx05aFixture.PASSWORD_TITLE),
            title = Kdx05aFixture.PASSWORD_TITLE,
            userName = Kdx05aFixture.PASSWORD_USER,
            password = Kdx05aFixture.PASSWORD_SECRET,
            url = "",
            notes = "",
            customFields = emptyMap(),
            groupPath = "Root",
            history = listOf(
                ActiveVaultHistoryEntry(Kdx05aFixture.HISTORY_NEWER_SECRET, 2_000L),
                ActiveVaultHistoryEntry(Kdx05aFixture.HISTORY_OLDEST_SECRET, 1_000L),
            ),
        )
        val handle = ActiveVaultPresentationIdentity.handleFor(entry.uuid)

        val rows = ActiveVaultPasswordProjection.toHistoryEntries(entry, handle)

        assertEquals(2, rows.size)
        assertEquals(handle, rows[0].entryId)
        assertTrue(rows.all { it.id < 0L })
        assertEquals(
            setOf(Kdx05aFixture.HISTORY_NEWER_SECRET, Kdx05aFixture.HISTORY_OLDEST_SECRET),
            rows.map { it.password }.toSet(),
        )
        assertEquals(2_000L, rows[0].lastUsedAt.time)
        assertEquals(1_000L, rows[1].lastUsedAt.time)
    }
}
