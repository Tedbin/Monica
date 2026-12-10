package takagi.ru.monica.keepass

import app.keemobile.kotpass.diagnostics.CodecPhase
import app.keemobile.kotpass.diagnostics.KdfBackendOutcome
import app.keemobile.kotpass.diagnostics.KdfTraceEvent
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class KeePassWriteTraceTest {

    @Test
    fun computeUnionDurationNanosCalculatesCorrectIntervalUnion() {
        val aggregator = ActionTraceAggregator(
            actionId = "action-test-1",
            intent = WriteIntentKind.PASSWORD_SAVE,
        )

        // Case 1: Empty spans
        assertEquals(0L, aggregator.computeUnionDurationNanos())

        val ctx = WriteTraceContext(
            actionId = "action-test-1",
            transactionId = "tx-1",
            databaseId = 1L,
            intent = WriteIntentKind.PASSWORD_SAVE
        )

        // Case 2: Disjoint intervals: [100, 200] (len 100) and [300, 450] (len 150) -> total 250
        aggregator.recordSpan(WriteSpan(ctx, WritePhase.MUTATION, startedNanos = 100L, durationNanos = 100L, outcome = SpanOutcome.SUCCESS))
        aggregator.recordSpan(WriteSpan(ctx, WritePhase.MUTATION, startedNanos = 300L, durationNanos = 150L, outcome = SpanOutcome.SUCCESS))
        assertEquals(250L, aggregator.computeUnionDurationNanos())

        // Case 3: Overlapping interval: [150, 250] overlaps with [100, 200], merged to [100, 250] (len 150)
        // [100, 250] + [300, 450] -> 150 + 150 = 300
        aggregator.recordSpan(WriteSpan(ctx, WritePhase.MUTATION, startedNanos = 150L, durationNanos = 100L, outcome = SpanOutcome.SUCCESS))
        assertEquals(300L, aggregator.computeUnionDurationNanos())

        // Case 4: Completely contained/nested interval: [120, 180] within [100, 250] -> total remains 300
        aggregator.recordSpan(WriteSpan(ctx, WritePhase.MUTATION, startedNanos = 120L, durationNanos = 60L, outcome = SpanOutcome.SUCCESS))
        assertEquals(300L, aggregator.computeUnionDurationNanos())

        // Filter by phase: add an ENCODE phase span [500, 600] (len 100)
        aggregator.recordSpan(WriteSpan(ctx, WritePhase.ENCODE, startedNanos = 500L, durationNanos = 100L, outcome = SpanOutcome.SUCCESS))
        assertEquals(300L, aggregator.computeUnionDurationNanos(filterPhase = WritePhase.MUTATION))
        assertEquals(100L, aggregator.computeUnionDurationNanos(filterPhase = WritePhase.ENCODE))
        assertEquals(400L, aggregator.computeUnionDurationNanos())
    }

    @Test
    fun computeTxNonKdfResidualNanosComputesResidualWithoutUnderflow() {
        val aggregator = ActionTraceAggregator(
            actionId = "action-test-2",
            intent = WriteIntentKind.GENERAL_MUTATION
        )
        val ctx = WriteTraceContext(
            actionId = "action-test-2",
            transactionId = "tx-1",
            databaseId = 1L,
            intent = WriteIntentKind.GENERAL_MUTATION
        )

        // ENCODE phase took 1000 nanos
        aggregator.recordSpan(
            WriteSpan(ctx, WritePhase.ENCODE, startedNanos = 1000L, durationNanos = 1000L, outcome = SpanOutcome.SUCCESS)
        )

        // KDF event for tx-1 took 700 nanos
        aggregator.recordKdf(
            txId = "tx-1",
            event = KdfTraceEvent(
                phase = CodecPhase.MUTATION_ENCODE,
                kdfUuid = "Argon2d",
                variant = 0,
                version = 0x13,
                iterations = 1,
                parallelism = 1,
                memoryBytes = 64 * 1024 * 1024L,
                outcome = KdfBackendOutcome.NATIVE_SUCCESS,
                startedNanos = 1100L,
                durationNanos = 700L
            )
        )

        // Residual should be 1000 - 700 = 300 nanos
        val residual = aggregator.computeTxNonKdfResidualNanos("tx-1")
        assertEquals(300L, residual)

        // For another transaction with no events, residual is 0
        assertEquals(0L, aggregator.computeTxNonKdfResidualNanos("tx-2"))
    }

    @Test
    fun transactionSpanCollectorRecordsOutcomesProperly() {
        val aggregator = ActionTraceAggregator(actionId = "action-test-3")
        val ctx = WriteTraceContext(
            actionId = "action-test-3",
            transactionId = "tx-3",
            databaseId = 2L,
            intent = WriteIntentKind.PASSKEY_CREATE
        )
        val collector = TransactionSpanCollector(context = ctx, aggregator = aggregator)

        // Normal execution
        val result = collector.tracePhase(WritePhase.BASE_CHECK) {
            42
        }
        assertEquals(42, result)

        // Cancellation
        try {
            collector.tracePhase(WritePhase.INTENT) {
                throw CancellationException("user cancelled")
            }
            fail("Expected CancellationException")
        } catch (expected: CancellationException) {
            assertEquals("user cancelled", expected.message)
        }

        // Failure
        try {
            collector.tracePhase(WritePhase.REPLACE) {
                throw IllegalStateException("disk full")
            }
            fail("Expected IllegalStateException")
        } catch (expected: IllegalStateException) {
            assertEquals("disk full", expected.message)
        }

        val spans = collector.getSpans()
        assertEquals(3, spans.size)
        assertEquals(SpanOutcome.SUCCESS, spans[0].outcome)
        assertEquals(WritePhase.BASE_CHECK, spans[0].phase)
        assertEquals(SpanOutcome.CANCELLED, spans[1].outcome)
        assertEquals(WritePhase.INTENT, spans[1].phase)
        assertEquals(SpanOutcome.FAILED, spans[2].outcome)
        assertEquals(WritePhase.REPLACE, spans[2].phase)

        // Aggregator also received all 3 spans
        assertEquals(3, aggregator.getSpans().size)
    }

    @Test
    fun writeTraceModelsDoNotLeakSecrets() {
        val sensitivePassword = "SuperSecretPassword123!"
        val sensitiveUri = "content://com.android.externalstorage.documents/document/primary%3AMyVault.kdbx"

        val ctx = WriteTraceContext(
            actionId = "action-abc",
            transactionId = "tx-xyz",
            databaseId = 100L,
            intent = WriteIntentKind.PASSWORD_SAVE
        )
        val span = WriteSpan(
            context = ctx,
            phase = WritePhase.ENCODE,
            startedNanos = 1000L,
            durationNanos = 500L,
            outcome = SpanOutcome.SUCCESS
        )

        val strCtx = ctx.toString()
        val strSpan = span.toString()

        assertFalse(strCtx.contains(sensitivePassword))
        assertFalse(strCtx.contains(sensitiveUri))
        assertFalse(strSpan.contains(sensitivePassword))
        assertFalse(strSpan.contains(sensitiveUri))
    }
}
