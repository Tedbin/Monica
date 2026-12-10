package takagi.ru.monica.keepass.kdx04

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import takagi.ru.monica.keepass.ActiveVaultBrokerCaller
import takagi.ru.monica.keepass.ActiveVaultFailure
import takagi.ru.monica.keepass.ActiveVaultGrantStore
import takagi.ru.monica.keepass.ActiveVaultPurpose
import takagi.ru.monica.keepass.ActiveVaultUnlockBrokerState

/**
 * KDX-04-E-1 broker state contract.
 *
 * The broker is the only place where an IME unlock request id and its caller
 * binding exist. These cases pin the one-pending-request, expiry, cancellation
 * and replay rules that the Binder adapter relies on.
 */
class Kdx04eBrokerStateTest {

    @Test
    fun `invalid callers and database ids are rejected before an id is minted`() {
        var generated = 0
        val state = ActiveVaultUnlockBrokerState(
            clock = { 0L },
            idGenerator = { "id-${generated++}" },
        )

        listOf(
            ActiveVaultBrokerCaller(uid = 0, pid = 10, processName = PROCESS),
            ActiveVaultBrokerCaller(uid = 10, pid = 0, processName = PROCESS),
            ActiveVaultBrokerCaller(uid = 10, pid = -1, processName = PROCESS),
            ActiveVaultBrokerCaller(uid = 10, pid = 10, processName = " "),
            ActiveVaultBrokerCaller(uid = 10, pid = 10, processName = ""),
        ).forEach { caller ->
            assertRejected(
                ActiveVaultFailure.InvalidRequest,
                state.begin(caller = caller, databaseId = 1L, databaseName = "vault"),
            )
        }
        assertRejected(
            ActiveVaultFailure.InvalidRequest,
            state.begin(caller = caller(), databaseId = 0L, databaseName = "vault"),
        )
        assertRejected(
            ActiveVaultFailure.InvalidRequest,
            state.begin(caller = caller(), databaseId = -4L, databaseName = "vault"),
        )
        assertRejected(
            ActiveVaultFailure.InvalidRequest,
            state.begin(caller = caller(), databaseId = 1L, databaseName = " "),
        )
        assertEquals(0, generated)
        assertEquals(0, state.pendingCount())
    }

    @Test
    fun `one pending request per caller while other callers stay independent`() {
        val state = ActiveVaultUnlockBrokerState(
            clock = { 0L },
            idGenerator = ids("request-1", "request-2", "request-3"),
        )

        val first = accepted(state.begin(caller(uid = 10, pid = 20), 1L, "one"))
        assertEquals("request-1", first.requestId)
        assertRejected(
            ActiveVaultFailure.TooManyRequests,
            state.begin(caller(uid = 10, pid = 20), 2L, "two"),
        )

        // A restarted :ime process has a new pid and does not inherit the old
        // request, but it also cannot complete the old one.
        val restarted = accepted(state.begin(caller(uid = 10, pid = 21), 2L, "two"))
        assertNotEquals(first.requestId, restarted.requestId)
        val other = accepted(state.begin(caller(uid = 11, pid = 30), 3L, "three"))
        assertNotEquals(first.requestId, other.requestId)
        assertNotEquals(restarted.requestId, other.requestId)
        assertEquals(3, state.pendingCount())
    }

    @Test
    fun `peek does not consume and expires exactly at the deadline`() {
        var now = 1_000L
        val state = ActiveVaultUnlockBrokerState(
            clock = { now },
            idGenerator = { "request-peek" },
            requestTtlMillis = 5_000L,
        )
        val request = accepted(state.begin(caller(), 1L, "vault"))

        now = 5_999L
        assertEquals(request, state.peek(request.requestId))
        assertEquals(1, state.pendingCount())

        now = 6_000L
        assertNull(state.peek(request.requestId))
        assertEquals(0, state.pendingCount())
        assertNull(state.take(request.requestId))
        assertEquals(0, state.pendingCount())
    }

    @Test
    fun `take burns the request id so it cannot be minted again`() {
        var allowFresh = false
        val state = ActiveVaultUnlockBrokerState(
            clock = { 0L },
            idGenerator = { if (allowFresh) "request-fresh" else "request-once" },
        )
        val request = accepted(state.begin(caller(), 1L, "vault"))
        assertEquals(request, state.take(request.requestId))
        assertNull(state.take(request.requestId))

        assertRejected(
            ActiveVaultFailure.InvalidRequest,
            state.begin(caller(), 1L, "vault"),
        )
        assertEquals(0, state.pendingCount())

        // Once the caller slot is free, a different id is accepted.
        allowFresh = true
        val fresh = accepted(state.begin(caller(), 1L, "vault"))
        assertEquals("request-fresh", fresh.requestId)
    }

    @Test
    fun `cancel burns the id and only removes the matching caller`() {
        val state = ActiveVaultUnlockBrokerState(
            clock = { 0L },
            idGenerator = ids("request-a", "request-b"),
        )
        val first = accepted(state.begin(caller(uid = 10, pid = 20), 1L, "one"))
        val second = accepted(state.begin(caller(uid = 11, pid = 30), 2L, "two"))

        assertNull(state.cancelByCaller(uid = 12, pid = 30))
        assertEquals(2, state.pendingCount())

        val cancelled = requireNotNull(state.cancelByCaller(uid = 10, pid = 20))
        assertEquals(first.requestId, cancelled.requestId)
        assertEquals(1, state.pendingCount())
        assertEquals(second, state.peek(second.requestId))
        assertNull(state.peek(first.requestId))
        assertNull(state.take(first.requestId))
    }

    @Test
    fun `expired requests release the caller slot without a new id reuse`() {
        var now = 0L
        var allowFresh = false
        val state = ActiveVaultUnlockBrokerState(
            clock = { now },
            idGenerator = { if (allowFresh) "request-next" else "request-expired" },
            requestTtlMillis = 1_000L,
            maxPending = 1,
        )
        val first = accepted(state.begin(caller(), 1L, "one"))
        assertRejected(
            ActiveVaultFailure.TooManyRequests,
            state.begin(caller(uid = 12, pid = 40), 2L, "two"),
        )

        now = 1_000L
        assertEquals(listOf(first), state.pruneExpired())
        assertEquals(0, state.pendingCount())
        assertNull(state.take(first.requestId))

        // The generator still returns the expired id, so it cannot be reused.
        assertRejected(
            ActiveVaultFailure.InvalidRequest,
            state.begin(caller(uid = 12, pid = 40), 2L, "two"),
        )
        allowFresh = true
        val next = accepted(state.begin(caller(uid = 12, pid = 40), 2L, "two"))
        assertEquals("request-next", next.requestId)
    }

    @Test
    fun `pending count is bounded and ttl is clamped to the maximum window`() {
        val state = ActiveVaultUnlockBrokerState(
            clock = { 0L },
            idGenerator = ids("request-1", "request-2", "request-3"),
            requestTtlMillis = Long.MAX_VALUE,
            maxPending = 2,
        )
        val first = accepted(state.begin(caller(uid = 10, pid = 20), 1L, "one"))
        state.begin(caller(uid = 11, pid = 20), 2L, "two")
        assertRejected(
            ActiveVaultFailure.TooManyRequests,
            state.begin(caller(uid = 12, pid = 20), 3L, "three"),
        )
        assertEquals(2, state.pendingCount())
        assertEquals(5 * 60_000L, first.expiresAtMillis)
    }

    @Test
    fun `request ids differ across independent requests with the secure generator`() {
        val state = ActiveVaultUnlockBrokerState(clock = { 0L })
        val first = accepted(state.begin(caller(uid = 10, pid = 20), 1L, "one"))
        val second = accepted(state.begin(caller(uid = 11, pid = 30), 2L, "two"))
        assertNotNull(first.requestId)
        assertNotNull(second.requestId)
        assertNotEquals(first.requestId, second.requestId)
        assertTrue(first.requestId.length >= 32)
    }

    @Test
    fun `grant minted from a taken request is single use for that uid pid and purpose`() {
        val state = ActiveVaultUnlockBrokerState(
            clock = { 0L },
            idGenerator = { "request-grant" },
        )
        val request = accepted(state.begin(caller(uid = 10, pid = 20), 1L, "vault"))
        assertEquals(request, state.take(request.requestId))

        val grants = ActiveVaultGrantStore(clock = { 0L }, idGenerator = { "grant-once" })
        val grant = requireNotNull(
            grants.issue(
                uid = request.caller.uid,
                pid = request.caller.pid,
                purpose = ActiveVaultPurpose.IME,
            ),
        )
        assertFalse(grants.consume(grant, uid = 11, pid = 20, purpose = ActiveVaultPurpose.IME))
        assertFalse(grants.consume(grant, uid = 10, pid = 21, purpose = ActiveVaultPurpose.IME))
        assertFalse(grants.consume(grant, uid = 10, pid = 20, purpose = ActiveVaultPurpose.AUTOFILL))
        assertTrue(grants.consume(grant, uid = 10, pid = 20, purpose = ActiveVaultPurpose.IME))
        assertFalse(grants.consume(grant, uid = 10, pid = 20, purpose = ActiveVaultPurpose.IME))
        assertEquals(0, grants.size())
    }

    private fun caller(
        uid: Int = 10,
        pid: Int = 20,
        processName: String = PROCESS,
    ): ActiveVaultBrokerCaller = ActiveVaultBrokerCaller(uid, pid, processName)

    private fun accepted(
        result: ActiveVaultUnlockBrokerState.BeginResult,
    ): takagi.ru.monica.keepass.ActiveVaultUnlockRequest = when (result) {
        is ActiveVaultUnlockBrokerState.BeginResult.Accepted -> result.request
        is ActiveVaultUnlockBrokerState.BeginResult.Rejected ->
            error("Expected accepted request, got ${result.failure}")
    }

    private fun assertRejected(
        expected: ActiveVaultFailure,
        result: ActiveVaultUnlockBrokerState.BeginResult,
    ) {
        when (result) {
            is ActiveVaultUnlockBrokerState.BeginResult.Accepted ->
                error("Expected $expected, got request ${result.request.requestId}")
            is ActiveVaultUnlockBrokerState.BeginResult.Rejected ->
                assertEquals(expected, result.failure)
        }
    }

    private fun ids(vararg values: String): () -> String {
        var index = 0
        return { values.getOrElse(index++) { values.last() } }
    }

    private companion object {
        const val PROCESS = "takagi.ru.monica:ime"
    }
}
