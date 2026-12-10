package app.keemobile.kotpass.cryptography.format

import app.keemobile.kotpass.diagnostics.CodecDiagnostics
import app.keemobile.kotpass.diagnostics.KdfBackendOutcome
import app.keemobile.kotpass.diagnostics.KdfTraceEvent
import app.keemobile.kotpass.diagnostics.safeEmit
import app.keemobile.kotpass.errors.CryptoError
import app.keemobile.kotpass.extensions.clear
import app.keemobile.kotpass.extensions.sha256
import java.security.GeneralSecurityException
import java.security.NoSuchAlgorithmException
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

internal object AesKdf {
    fun transformKey(
        key: ByteArray,
        seed: ByteArray,
        rounds: ULong,
        diagnostics: CodecDiagnostics = CodecDiagnostics.NoOp
    ): ByteArray {
        val startNanos = System.nanoTime()
        return try {
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            val keySpec = SecretKeySpec(seed, "AES")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec)

            for (r in 0 until rounds.toLong()) {
                cipher.update(key, 0, 16, key, 0)
                cipher.update(key, 16, 16, key, 16)
            }
            val result = key.sha256().also {
                key.clear()
            }
            val elapsed = System.nanoTime() - startNanos
            diagnostics.safeEmit(
                KdfTraceEvent(
                    phase = diagnostics.phase,
                    kdfUuid = "AES-KDF",
                    variant = 0,
                    version = 0,
                    iterations = rounds.toLong(),
                    parallelism = 1,
                    memoryBytes = 0L,
                    outcome = KdfBackendOutcome.AES_KDF_COMPLETED,
                    startedNanos = startNanos,
                    durationNanos = elapsed
                )
            )
            result
        } catch (e: GeneralSecurityException) {
            val elapsed = System.nanoTime() - startNanos
            diagnostics.safeEmit(
                KdfTraceEvent(
                    phase = diagnostics.phase,
                    kdfUuid = "AES-KDF",
                    variant = 0,
                    version = 0,
                    iterations = rounds.toLong(),
                    parallelism = 1,
                    memoryBytes = 0L,
                    outcome = KdfBackendOutcome.FAILED,
                    startedNanos = startNanos,
                    durationNanos = elapsed
                )
            )
            if (e is NoSuchAlgorithmException) {
                throw CryptoError.AlgorithmUnavailable("AES/ECB encryption is not supported in current environment.")
            } else {
                throw CryptoError.InvalidKey("Wrong KDF seed used for decryption.")
            }
        }
    }
}
