package app.keemobile.kotpass.diagnostics

public enum class CodecPhase {
    COLD_DECODE,
    MUTATION_ENCODE,
    CANDIDATE_VERIFY_DECODE,
    PRECOMPUTE_KDF
}

public enum class KdfBackendOutcome {
    NATIVE_ATTEMPT,
    NATIVE_SUCCESS,
    KOTLIN_FALLBACK,
    AES_KDF_COMPLETED,
    FAILED
}

/**
 * Diagnostic event emitted around a KDF invocation.
 * Zero secrets: no passwords, keys, salts, IVs, plaintexts or URIs are stored.
 */
public data class KdfTraceEvent(
    val phase: CodecPhase,
    val kdfUuid: String,
    val variant: Int,
    val version: Int,
    val iterations: Long,
    val parallelism: Int,
    val memoryBytes: Long,
    val outcome: KdfBackendOutcome,
    val startedNanos: Long,
    val durationNanos: Long
)

/**
 * Zero-dependency, thread-safe diagnostics callback for kotpass codec operations.
 */
public interface CodecDiagnostics {
    public val phase: CodecPhase
    public fun onKdfEvent(event: KdfTraceEvent)

    public companion object NoOp : CodecDiagnostics {
        override val phase: CodecPhase = CodecPhase.COLD_DECODE
        override fun onKdfEvent(event: KdfTraceEvent) = Unit
    }
}

public fun CodecDiagnostics(
    phase: CodecPhase,
    onKdfEvent: (KdfTraceEvent) -> Unit = {}
): CodecDiagnostics = object : CodecDiagnostics {
    override val phase: CodecPhase = phase
    override fun onKdfEvent(event: KdfTraceEvent) = onKdfEvent(event)
}

internal inline fun CodecDiagnostics.safeEmit(event: KdfTraceEvent) {
    runCatching { onKdfEvent(event) }
}
