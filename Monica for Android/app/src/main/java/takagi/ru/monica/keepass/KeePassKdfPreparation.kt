package takagi.ru.monica.keepass

import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.PreparedKey
import app.keemobile.kotpass.database.header.KdfWorkProfile
import app.keemobile.kotpass.diagnostics.CodecDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable identity binding an unlock session, credential generation,
 * and KDF work profile for a specific KeePass database.
 */
data class PreparationIdentity(
    val databaseId: Long,
    val sessionId: String,
    val credentialEpoch: Long,
    val policyEpoch: Long,
    val workProfile: KdfWorkProfile,
)

/**
 * Opaque single-use lease representing borrowed ownership of a precomputed KDF key.
 *
 * Once claimed, only the borrower has the authority to consume or close the key.
 */
class PreparedKeyLease internal constructor(
    val identity: PreparationIdentity,
    val generation: Long,
    internal val preparedKey: PreparedKey,
) : AutoCloseable {

    private val lock = Any()
    private var consumedOrClosed = false

    internal fun consumeOnce(expectedIdentity: PreparationIdentity, credentials: Credentials): PreparedKey {
        synchronized(lock) {
            check(!consumedOrClosed) { "PreparedKeyLease already consumed or closed" }
            check(identity == expectedIdentity) { "PreparationIdentity mismatch on consume" }
            consumedOrClosed = true
            return preparedKey
        }
    }

    override fun close() {
        synchronized(lock) {
            consumedOrClosed = true
            preparedKey.close()
        }
    }
}

/** Metrics counter for KDF precomputation hit / miss / discard rates. */
data class KeePassKdfPreparationMetrics(
    val prepareCount: Long,
    val hitCount: Long,
    val missCount: Long,
    val discardCount: Long,
    val invalidateCount: Long,
)

/**
 * Manages background precomputation of fresh KDF material for active KeePass databases.
 *
 * Adheres strictly to the generational state machine:
 * `Empty -> Computing(generation) -> Ready(generation) -> Claimed -> Consumed/Closed`
 * with `invalidate` transitioning to `Discarding` or `Empty`.
 *
 * Thread-safety and lock-ordering invariants:
 * - Managed under a short, dedicated lock [stateLock].
 * - Never calls or waits for external writer session locks while holding [stateLock].
 * - Global concurrency is restricted to a single worker via [computeDispatcher].
 */
class KeePassKdfPreparationManager(
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    private val scope: CoroutineScope = CoroutineScope(computeDispatcher + SupervisorJob()),
) {
    internal sealed interface SlotState {
        object Empty : SlotState
        data class Computing(val identity: PreparationIdentity, val generation: Long, val job: Job) : SlotState
        data class Discarding(val generation: Long, val job: Job) : SlotState
        data class Ready(
            val identity: PreparationIdentity,
            val generation: Long,
            val preparedKey: PreparedKey,
        ) : SlotState
        data class Claimed(val identity: PreparationIdentity, val generation: Long) : SlotState
    }

    private val stateLock = Any()
    private var currentGeneration: Long = 0L
    private var slot: SlotState = SlotState.Empty

    private val prepareCounter = AtomicLong(0)
    private val hitCounter = AtomicLong(0)
    private val missCounter = AtomicLong(0)
    private val discardCounter = AtomicLong(0)
    private val invalidateCounter = AtomicLong(0)

    val currentGenerationNumber: Long
        get() = synchronized(stateLock) { currentGeneration }

    /**
     * Request precomputation of fresh KDF material for [identity] using [credentials].
     *
     * Deduplicates identical in-flight or warm requests. Discards prior generation computation
     * if the identity has changed.
     */
    fun prepare(
        identity: PreparationIdentity,
        credentials: Credentials,
        random: SecureRandom = SecureRandom(),
        diagnostics: CodecDiagnostics = CodecDiagnostics.NoOp,
    ): Job {
        synchronized(stateLock) {
            val current = slot
            if (current is SlotState.Ready && current.identity == identity) {
                return Job().apply { complete() }
            }
            if (current is SlotState.Computing && current.identity == identity) {
                return current.job
            }

            when (current) {
                is SlotState.Ready -> {
                    current.preparedKey.close()
                    slot = SlotState.Empty
                    discardCounter.incrementAndGet()
                }
                is SlotState.Computing -> {
                    current.job.cancel()
                    slot = SlotState.Discarding(current.generation, current.job)
                    discardCounter.incrementAndGet()
                }
                else -> Unit
            }

            prepareCounter.incrementAndGet()
            currentGeneration++
            val gen = currentGeneration

            val job = scope.launch {
                var preparedKey: PreparedKey? = null
                try {
                    val kdfParams = identity.workProfile.toKdfParameters(random)
                    preparedKey = PreparedKey.prepare(kdfParams, credentials, diagnostics)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    // Handled background failure so preparation can be retried cleanly
                } finally {
                    synchronized(stateLock) {
                        val cur = slot
                        val isApplicable = preparedKey != null &&
                            gen == currentGeneration &&
                            cur is SlotState.Computing &&
                            cur.generation == gen &&
                            cur.identity == identity

                        if (isApplicable) {
                            slot = SlotState.Ready(identity, gen, preparedKey!!)
                        } else {
                            if (preparedKey != null) {
                                preparedKey.close()
                                discardCounter.incrementAndGet()
                            }
                            if ((cur is SlotState.Discarding && cur.generation == gen) ||
                                (cur is SlotState.Computing && cur.generation == gen)) {
                                slot = SlotState.Empty
                            }
                        }
                    }
                }
            }

            job.invokeOnCompletion {
                synchronized(stateLock) {
                    val cur = slot
                    if ((cur is SlotState.Discarding && cur.generation == gen) ||
                        (cur is SlotState.Computing && cur.generation == gen)) {
                        slot = SlotState.Empty
                    }
                }
            }

            slot = SlotState.Computing(identity, gen, job)
            return job
        }
    }

    /**
     * Non-blocking attempt to borrow a precomputed key matching [expectedIdentity].
     *
     * If ready, transitions to [SlotState.Claimed] and transfers ownership to the returned
     * [PreparedKeyLease]. Returns null on miss or in-progress computation.
     */
    fun claim(expectedIdentity: PreparationIdentity): PreparedKeyLease? = synchronized(stateLock) {
        val current = slot
        if (current is SlotState.Ready && current.identity == expectedIdentity) {
            val lease = PreparedKeyLease(
                identity = current.identity,
                generation = current.generation,
                preparedKey = current.preparedKey,
            )
            slot = SlotState.Claimed(current.identity, current.generation)
            hitCounter.incrementAndGet()
            return lease
        }
        missCounter.incrementAndGet()
        return null
    }

    /**
     * Invalidate precomputations when database locks, credentials change, or cache trims.
     *
     * If [databaseId] is specified, only invalidates if the slot matches that database.
     */
    fun invalidate(databaseId: Long? = null) = synchronized(stateLock) {
        val current = slot
        val matchesDb = databaseId == null || when (current) {
            is SlotState.Computing -> current.identity.databaseId == databaseId
            is SlotState.Ready -> current.identity.databaseId == databaseId
            is SlotState.Claimed -> current.identity.databaseId == databaseId
            else -> true
        }
        if (!matchesDb) return@synchronized

        invalidateCounter.incrementAndGet()
        currentGeneration++
        when (current) {
            is SlotState.Ready -> {
                current.preparedKey.close()
                slot = SlotState.Empty
            }
            is SlotState.Computing -> {
                current.job.cancel()
                slot = SlotState.Discarding(current.generation, current.job)
            }
            is SlotState.Claimed -> {
                slot = SlotState.Empty
            }
            is SlotState.Discarding, SlotState.Empty -> Unit
        }
    }

    fun getMetrics(): KeePassKdfPreparationMetrics = KeePassKdfPreparationMetrics(
        prepareCount = prepareCounter.get(),
        hitCount = hitCounter.get(),
        missCount = missCounter.get(),
        discardCount = discardCounter.get(),
        invalidateCount = invalidateCounter.get(),
    )

    internal fun getSlotStateNameForTesting(): String = synchronized(stateLock) {
        when (slot) {
            is SlotState.Empty -> "Empty"
            is SlotState.Computing -> "Computing"
            is SlotState.Discarding -> "Discarding"
            is SlotState.Ready -> "Ready"
            is SlotState.Claimed -> "Claimed"
        }
    }
}
