package app.keemobile.kotpass.cryptography.format

import app.keemobile.kotpass.cryptography.engines.Argon2Engine
import app.keemobile.kotpass.diagnostics.CodecDiagnostics
import app.keemobile.kotpass.diagnostics.KdfBackendOutcome
import app.keemobile.kotpass.diagnostics.KdfTraceEvent
import app.keemobile.kotpass.diagnostics.safeEmit

/**
 * Optional Argon2 implementation supplied by the host application.
 *
 * The provider receives the complete KDBX KDF parameter set. Returning null,
 * or a value with the wrong output length, selects Kotpass's compatible
 * Kotlin implementation instead.
 */
fun interface Argon2Provider {
    fun derive(
        variant: Int,
        version: Int,
        password: ByteArray,
        salt: ByteArray,
        secretKey: ByteArray?,
        associatedData: ByteArray?,
        iterations: Long,
        parallelism: Int,
        memoryBytes: Long,
        outputLength: Int
    ): ByteArray?
}

object Argon2Kdf {
    @Volatile
    private var provider: Argon2Provider? = null

    /** Installs or clears the optional native provider used by KDBX KDF calls. */
    fun installProvider(provider: Argon2Provider?) {
        this.provider = provider
    }

    internal fun transformKey(
        variant: Argon2Engine.Variant,
        version: Argon2Engine.Version,
        password: ByteArray,
        secretKey: ByteArray?,
        additional: ByteArray?,
        salt: ByteArray,
        iterations: ULong,
        parallelism: UInt,
        memory: ULong,
        diagnostics: CodecDiagnostics = CodecDiagnostics.NoOp
    ): ByteArray {
        require(iterations in 1UL..Int.MAX_VALUE.toULong()) {
            "Argon2 iterations are outside the exact fallback range"
        }
        require(parallelism in 1U..Int.MAX_VALUE.toUInt()) {
            "Argon2 parallelism is outside the exact fallback range"
        }
        require(memory > 0UL && memory % 1024UL == 0UL) {
            "Argon2 memory must be a positive KiB-aligned value"
        }
        require(memory / 1024UL <= Int.MAX_VALUE.toULong()) {
            "Argon2 memory is outside the exact fallback range"
        }
        val outputLength = 32
        val kdfUuid = when (variant) {
            Argon2Engine.Variant.Argon2d -> "Argon2d"
            Argon2Engine.Variant.Argon2id -> "Argon2id"
            Argon2Engine.Variant.Argon2i -> "Argon2i"
        }
        val prov = provider
        if (prov != null) {
            val startNanos = System.nanoTime()
            diagnostics.safeEmit(
                KdfTraceEvent(
                    phase = diagnostics.phase,
                    kdfUuid = kdfUuid,
                    variant = variant.id,
                    version = version.id,
                    iterations = iterations.toLong(),
                    parallelism = parallelism.toInt(),
                    memoryBytes = memory.toLong(),
                    outcome = KdfBackendOutcome.NATIVE_ATTEMPT,
                    startedNanos = startNanos,
                    durationNanos = 0L
                )
            )
            val nativeResult = runCatching {
                prov.derive(
                    variant = variant.id,
                    version = version.id,
                    password = password,
                    salt = salt,
                    secretKey = secretKey,
                    associatedData = additional,
                    iterations = iterations.toLong(),
                    parallelism = parallelism.toInt(),
                    memoryBytes = memory.toLong(),
                    outputLength = outputLength
                )
            }.getOrNull()
            if (nativeResult != null && nativeResult.size == outputLength) {
                val elapsed = System.nanoTime() - startNanos
                diagnostics.safeEmit(
                    KdfTraceEvent(
                        phase = diagnostics.phase,
                        kdfUuid = kdfUuid,
                        variant = variant.id,
                        version = version.id,
                        iterations = iterations.toLong(),
                        parallelism = parallelism.toInt(),
                        memoryBytes = memory.toLong(),
                        outcome = KdfBackendOutcome.NATIVE_SUCCESS,
                        startedNanos = startNanos,
                        durationNanos = elapsed
                    )
                )
                return nativeResult
            }
        }

        val fallbackStart = System.nanoTime()
        return try {
            val result = ByteArray(outputLength)
            Argon2Engine(
                variant = variant,
                salt = salt,
                secret = secretKey,
                additional = additional,
                iterations = iterations.toInt(),
                parallelism = parallelism.toInt(),
                memory = memory.toInt() / 1024,
                version = version
            ).generateBytes(password, result)
            val fallbackElapsed = System.nanoTime() - fallbackStart
            diagnostics.safeEmit(
                KdfTraceEvent(
                    phase = diagnostics.phase,
                    kdfUuid = kdfUuid,
                    variant = variant.id,
                    version = version.id,
                    iterations = iterations.toLong(),
                    parallelism = parallelism.toInt(),
                    memoryBytes = memory.toLong(),
                    outcome = KdfBackendOutcome.KOTLIN_FALLBACK,
                    startedNanos = fallbackStart,
                    durationNanos = fallbackElapsed
                )
            )
            result
        } catch (t: Throwable) {
            val fallbackElapsed = System.nanoTime() - fallbackStart
            diagnostics.safeEmit(
                KdfTraceEvent(
                    phase = diagnostics.phase,
                    kdfUuid = kdfUuid,
                    variant = variant.id,
                    version = version.id,
                    iterations = iterations.toLong(),
                    parallelism = parallelism.toInt(),
                    memoryBytes = memory.toLong(),
                    outcome = KdfBackendOutcome.FAILED,
                    startedNanos = fallbackStart,
                    durationNanos = fallbackElapsed
                )
            )
            throw t
        }
    }
}
