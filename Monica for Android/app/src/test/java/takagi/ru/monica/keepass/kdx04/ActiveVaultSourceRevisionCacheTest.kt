package takagi.ru.monica.keepass.kdx04

import org.junit.Assert.assertEquals
import org.junit.Test
import takagi.ru.monica.keepass.ActiveVaultSource

class ActiveVaultSourceRevisionCacheTest {

    @Test
    fun `revision is reused while the cache key is unchanged`() {
        var probes = 0
        var key = "size:1:mtime:10"
        val source = source(
            revisionProbe = { probes += 1; "revision-$probes" },
            revisionCacheKey = { key },
        )

        assertEquals("revision-1", source.currentRevision())
        assertEquals("revision-1", source.currentRevision())
        assertEquals(1, probes)

        key = "size:1:mtime:11"
        assertEquals("revision-2", source.currentRevision())
        assertEquals(2, probes)
    }

    @Test
    fun `forced refresh bypasses a warm cache`() {
        var probes = 0
        val source = source(
            revisionProbe = { probes += 1; "revision-$probes" },
            revisionCacheKey = { "stable" },
        )

        assertEquals("revision-1", source.currentRevision())
        assertEquals("revision-2", source.currentRevision(forceRefresh = true))
        assertEquals("revision-2", source.currentRevision())
        assertEquals(2, probes)
    }

    @Test
    fun `sources without a cache key keep probing every time`() {
        var probes = 0
        val source = source(revisionProbe = { probes += 1; "revision-$probes" })

        assertEquals("revision-1", source.currentRevision())
        assertEquals("revision-2", source.currentRevision())
        assertEquals(2, probes)
    }

    private fun source(
        revisionProbe: () -> String?,
        revisionCacheKey: (() -> String?)? = null,
    ): ActiveVaultSource = ActiveVaultSource(
        databaseId = 1L,
        sourceId = "cache-test",
        bytesReader = { null },
        revisionProbe = revisionProbe,
        revisionCacheKey = revisionCacheKey,
    )
}
