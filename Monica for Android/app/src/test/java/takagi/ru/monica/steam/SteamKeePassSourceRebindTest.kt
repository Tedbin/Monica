package takagi.ru.monica.steam

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import takagi.ru.monica.data.LocalKeePassDatabase
import takagi.ru.monica.steam.ui.SteamKeePassSourceIdentity
import takagi.ru.monica.steam.ui.resolveUniqueKeePassSourceRebind

class SteamKeePassSourceRebindTest {

    @Test
    fun rebindRequiresUniqueStableIdentityMatch() {
        val first = database(id = 11L, filePath = "keepass/first.kdbx", fingerprint = "first-key")
        val second = database(id = 12L, filePath = "keepass/second.kdbx", fingerprint = "second-key")

        assertEquals(
            first,
            resolveUniqueKeePassSourceRebind(
                SteamKeePassSourceIdentity(filePath = first.filePath, keyFileFingerprint = null),
                listOf(first, second)
            )
        )
        assertEquals(
            second,
            resolveUniqueKeePassSourceRebind(
                SteamKeePassSourceIdentity(filePath = null, keyFileFingerprint = second.keyFileFingerprint),
                listOf(first, second)
            )
        )
        assertNull(
            resolveUniqueKeePassSourceRebind(
                SteamKeePassSourceIdentity(filePath = first.filePath, keyFileFingerprint = second.keyFileFingerprint),
                listOf(first, second)
            )
        )
        assertNull(
            resolveUniqueKeePassSourceRebind(
                SteamKeePassSourceIdentity(filePath = null, keyFileFingerprint = null),
                listOf(first, second)
            )
        )
    }

    private fun database(id: Long, filePath: String, fingerprint: String): LocalKeePassDatabase =
        LocalKeePassDatabase(
            id = id,
            name = "Database $id",
            filePath = filePath,
            keyFileFingerprint = fingerprint
        )
}
