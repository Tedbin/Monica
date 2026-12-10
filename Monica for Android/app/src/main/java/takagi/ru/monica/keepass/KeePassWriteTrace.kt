package takagi.ru.monica.keepass

import app.keemobile.kotpass.diagnostics.CodecDiagnostics
import app.keemobile.kotpass.diagnostics.CodecPhase
import app.keemobile.kotpass.diagnostics.KdfBackendOutcome
import app.keemobile.kotpass.diagnostics.KdfTraceEvent
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * High-level business intent kind associated with a KDBX write action.
 */
enum class WriteIntentKind {
    GENERAL_MUTATION,
    PASSWORD_SAVE,
    PASSWORD_DELETE,
    PASSKEY_CREATE,
    PASSKEY_BIND,
    PASSKEY_CREATE_AND_BIND,
    SETTINGS_UPDATE,
    SYNC_APPLY,
    IMPORT_RECOVERY,
    MAINTENANCE
}

/**
 * Execution phases of a single KDBX write session.
 */
enum class WritePhase {
    MUTEX_WAIT,
    BASE_CHECK,
    MUTATION,
    ENCODE,
    CANDIDATE_VERIFY,
    INTENT,
    REPLACE,
    FINALIZE,
    PROJECTION,
    RESPONSE
}

/**
 * Execution outcome of an individual write span.
 */
enum class SpanOutcome {
    SUCCESS,
    FAILED,
    CANCELLED,
    SKIPPED
}

/**
 * Non-secret context tying an action to one or more database write transactions.
 * Zero secrets: no passwords, keys, salts, IVs, plaintexts or URIs are stored.
 */
data class WriteTraceContext(
    val actionId: String,
    val transactionId: String,
    val databaseId: Long,
    val intent: WriteIntentKind = WriteIntentKind.GENERAL_MUTATION,
)

/**
 * Recorded span measurement for a specific write phase.
 */
data class WriteSpan(
    val context: WriteTraceContext,
    val phase: WritePhase,
    val startedNanos: Long,
    val durationNanos: Long,
    val outcome: SpanOutcome,
)

/**
 * Thread-safe collector aggregating spans and KDF events across one user action.
 * Supports computing true interval union for overlapping concurrent phases.
 */
class ActionTraceAggregator(
    val actionId: String,
    val intent: WriteIntentKind = WriteIntentKind.GENERAL_MUTATION,
    val actionStartedNanos: Long = System.nanoTime()
) {
    private val spans = ConcurrentLinkedQueue<WriteSpan>()
    private val kdfEvents = ConcurrentLinkedQueue<Pair<String, KdfTraceEvent>>()

    fun recordSpan(span: WriteSpan) {
        spans.add(span)
    }

    fun recordKdf(txId: String, event: KdfTraceEvent) {
        kdfEvents.add(txId to event)
    }

    fun getSpans(): List<WriteSpan> = spans.toList()

    fun getKdfEvents(): List<Pair<String, KdfTraceEvent>> = kdfEvents.toList()

    /**
     * Computes the true union duration of intervals (in nanoseconds) across potentially
     * concurrent or overlapping transactions under the same actionId.
     */
    fun computeUnionDurationNanos(filterPhase: WritePhase? = null): Long {
        val intervals = spans.asSequence()
            .filter { filterPhase == null || it.phase == filterPhase }
            .map { it.startedNanos to (it.startedNanos + it.durationNanos) }
            .sortedBy { it.first }
            .toList()
        if (intervals.isEmpty()) return 0L

        var totalNanos = 0L
        var curStart = intervals[0].first
        var curEnd = intervals[0].second
        for (i in 1 until intervals.size) {
            val (nextStart, nextEnd) = intervals[i]
            if (nextStart <= curEnd) {
                curEnd = maxOf(curEnd, nextEnd)
            } else {
                totalNanos += (curEnd - curStart)
                curStart = nextStart
                curEnd = nextEnd
            }
        }
        totalNanos += (curEnd - curStart)
        return totalNanos
    }

    /**
     * Calculates the non-KDF residual for a transaction's ENCODE phase:
     * encodeTotal - sum(encodeKdf)
     * Represents serialization, compression, XML, candidate I/O and hash work.
     */
    fun computeTxNonKdfResidualNanos(txId: String): Long {
        val encodeNanos = spans.asSequence()
            .filter { it.context.transactionId == txId && it.phase == WritePhase.ENCODE }
            .sumOf { it.durationNanos }
        val encodeKdfNanos = kdfEvents.asSequence()
            .filter {
                it.first == txId &&
                    it.second.phase == CodecPhase.MUTATION_ENCODE &&
                    (it.second.outcome == KdfBackendOutcome.NATIVE_SUCCESS ||
                        it.second.outcome == KdfBackendOutcome.KOTLIN_FALLBACK ||
                        it.second.outcome == KdfBackendOutcome.AES_KDF_COMPLETED)
            }
            .sumOf { it.second.durationNanos }
        return (encodeNanos - encodeKdfNanos).coerceAtLeast(0L)
    }
}

/**
 * Transaction-scoped span collector used within executeWriteSession.
 */
internal class TransactionSpanCollector(
    val context: WriteTraceContext,
    val aggregator: ActionTraceAggregator? = null,
    private val onSpanRecorded: ((WriteSpan) -> Unit)? = null
) {
    private val spans = ConcurrentLinkedQueue<WriteSpan>()

    inline fun <R> tracePhase(phase: WritePhase, block: () -> R): R {
        val startNanos = System.nanoTime()
        var outcome = SpanOutcome.SUCCESS
        try {
            return block()
        } catch (c: CancellationException) {
            outcome = SpanOutcome.CANCELLED
            throw c
        } catch (t: Throwable) {
            outcome = SpanOutcome.FAILED
            throw t
        } finally {
            val duration = System.nanoTime() - startNanos
            val span = WriteSpan(
                context = context,
                phase = phase,
                startedNanos = startNanos,
                durationNanos = duration,
                outcome = outcome,
            )
            spans.add(span)
            aggregator?.recordSpan(span)
            onSpanRecorded?.invoke(span)
        }
    }

    suspend inline fun <R> tracePhaseSuspend(phase: WritePhase, crossinline block: suspend () -> R): R {
        val startNanos = System.nanoTime()
        var outcome = SpanOutcome.SUCCESS
        try {
            return block()
        } catch (c: CancellationException) {
            outcome = SpanOutcome.CANCELLED
            throw c
        } catch (t: Throwable) {
            outcome = SpanOutcome.FAILED
            throw t
        } finally {
            val duration = System.nanoTime() - startNanos
            val span = WriteSpan(
                context = context,
                phase = phase,
                startedNanos = startNanos,
                durationNanos = duration,
                outcome = outcome,
            )
            spans.add(span)
            aggregator?.recordSpan(span)
            onSpanRecorded?.invoke(span)
        }
    }

    fun recordKdf(event: KdfTraceEvent) {
        aggregator?.recordKdf(context.transactionId, event)
    }

    fun toCodecDiagnostics(phase: CodecPhase): CodecDiagnostics {
        return CodecDiagnostics(phase) { event ->
            recordKdf(event)
        }
    }

    fun getSpans(): List<WriteSpan> = spans.toList()
}
