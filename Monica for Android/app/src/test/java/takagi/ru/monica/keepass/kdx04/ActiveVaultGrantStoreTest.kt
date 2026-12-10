package takagi.ru.monica.keepass.kdx04

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.ActiveVaultGrantStore
import takagi.ru.monica.keepass.ActiveVaultPurpose

/**
 * KDX-04-C user-presence grant contract.
 *
 * Grants are minted in the vault owner process only, bound to the exact caller
 * UID/PID/purpose, single-use and short-lived. A wrong caller must not burn the
 * capability before the intended process presents it.
 */
class ActiveVaultGrantStoreTest {
    @Test
    fun `grant is single use and bound to uid pid and purpose`() {
        var now = 1_000L
        val store = ActiveVaultGrantStore(clock = { now }, idGenerator = { "grant-one" })

        val handle = requireNotNull(
            store.issue(uid = 10, pid = 20, purpose = ActiveVaultPurpose.AUTOFILL),
        )
        assertEquals("grant-one", handle)
        assertEquals(1, store.size())

        assertFalse(store.consume(handle, uid = 11, pid = 20, purpose = ActiveVaultPurpose.AUTOFILL))
        assertFalse(store.consume(handle, uid = 10, pid = 21, purpose = ActiveVaultPurpose.AUTOFILL))
        assertFalse(store.consume(handle, uid = 10, pid = 20, purpose = ActiveVaultPurpose.IME))
        assertEquals("a wrong caller must not burn the grant", 1, store.size())

        assertTrue(store.consume(handle, uid = 10, pid = 20, purpose = ActiveVaultPurpose.AUTOFILL))
        assertFalse(store.consume(handle, uid = 10, pid = 20, purpose = ActiveVaultPurpose.AUTOFILL))
        assertEquals(0, store.size())
    }

    @Test
    fun `grant expires at its deadline and is pruned`() {
        var now = 0L
        val store = ActiveVaultGrantStore(clock = { now }, idGenerator = { "grant-ttl" })

        val handle = requireNotNull(
            store.issue(
                uid = 1,
                pid = 2,
                purpose = ActiveVaultPurpose.IME,
                ttlMillis = 1_000L,
            ),
        )
        now = 999L
        assertTrue(store.consume(handle, uid = 1, pid = 2, purpose = ActiveVaultPurpose.IME))

        val expired = requireNotNull(
            store.issue(
                uid = 1,
                pid = 2,
                purpose = ActiveVaultPurpose.IME,
                ttlMillis = 1_000L,
            ),
        )
        now = 1_999L
        assertFalse(store.consume(expired, uid = 1, pid = 2, purpose = ActiveVaultPurpose.IME))
        assertEquals(0, store.size())
    }

    @Test
    fun `grant ttl is clamped to the maximum window`() {
        var now = 0L
        val store = ActiveVaultGrantStore(clock = { now }, idGenerator = { "grant-clamped" })
        val handle = requireNotNull(
            store.issue(
                uid = 4,
                pid = 5,
                purpose = ActiveVaultPurpose.PASSKEY,
                ttlMillis = Long.MAX_VALUE,
            ),
        )

        now = 5 * 60_000L - 1L
        assertTrue(store.consume(handle, uid = 4, pid = 5, purpose = ActiveVaultPurpose.PASSKEY))

        now = 0L
        val second = requireNotNull(
            store.issue(
                uid = 4,
                pid = 5,
                purpose = ActiveVaultPurpose.PASSKEY,
                ttlMillis = Long.MAX_VALUE,
            ),
        )
        now = 5 * 60_000L
        assertFalse(store.consume(second, uid = 4, pid = 5, purpose = ActiveVaultPurpose.PASSKEY))
    }

    @Test
    fun `home and invalid pids never receive a grant`() {
        val store = ActiveVaultGrantStore(clock = { 0L }, idGenerator = { "grant-invalid" })
        assertNull(store.issue(uid = 1, pid = 2, purpose = ActiveVaultPurpose.HOME))
        assertNull(store.issue(uid = 1, pid = 0, purpose = ActiveVaultPurpose.AUTOFILL))
        assertNull(store.issue(uid = 1, pid = -1, purpose = ActiveVaultPurpose.AUTOFILL))
        assertEquals(0, store.size())
    }

    @Test
    fun `grant count is bounded and evicts the eldest`() {
        var sequence = 0
        val store = ActiveVaultGrantStore(
            clock = { 0L },
            idGenerator = { "grant-${sequence++}" },
            maxGrants = 2,
        )
        val first = requireNotNull(store.issue(1, 2, ActiveVaultPurpose.AUTOFILL))
        val second = requireNotNull(store.issue(1, 2, ActiveVaultPurpose.AUTOFILL))
        val third = requireNotNull(store.issue(1, 2, ActiveVaultPurpose.AUTOFILL))

        assertEquals(2, store.size())
        assertFalse(store.consume(first, 1, 2, ActiveVaultPurpose.AUTOFILL))
        assertTrue(store.consume(second, 1, 2, ActiveVaultPurpose.AUTOFILL))
        assertTrue(store.consume(third, 1, 2, ActiveVaultPurpose.AUTOFILL))
    }

    @Test
    fun `clear removes every outstanding grant`() {
        val store = ActiveVaultGrantStore(clock = { 0L }, idGenerator = { "grant-clear" })
        val handle = requireNotNull(store.issue(1, 2, ActiveVaultPurpose.IME))
        store.clear()
        assertEquals(0, store.size())
        assertFalse(store.consume(handle, 1, 2, ActiveVaultPurpose.IME))
    }
}
