package takagi.ru.monica.rustcore

/**
 * Byte-oriented JNI facade for Bitwarden KDF primitives.
 *
 * Protocol-level normalization stays in Kotlin. This boundary receives the exact
 * password/salt bytes chosen by BitwardenCrypto and never logs or stringifies them.
 * A null result means callers must use the existing, security-reviewed fallback.
 */
object RustBitwardenKdfCore {
    fun derivePbkdf2Sha256(
        passwordBytes: ByteArray,
        saltBytes: ByteArray,
        iterations: Int,
    ): ByteArray? {
        require(iterations > 0) { "PBKDF2 iterations must be positive: $iterations" }
        return RustNativeRuntime.call("Bitwarden PBKDF2") {
            nativeDerivePbkdf2Sha256(passwordBytes, saltBytes, iterations)
        }
    }

    fun deriveArgon2id(
        passwordBytes: ByteArray,
        saltBytes: ByteArray,
        iterations: Int,
        memoryKiB: Int,
        parallelism: Int,
    ): ByteArray? {
        require(iterations > 0) { "Argon2 iterations must be positive: $iterations" }
        require(memoryKiB > 0) { "Argon2 memory must be positive: ${memoryKiB}KiB" }
        require(parallelism > 0) { "Argon2 parallelism must be positive: $parallelism" }
        return RustNativeRuntime.call("Bitwarden Argon2id") {
            nativeDeriveArgon2id(
                passwordBytes,
                saltBytes,
                iterations,
                memoryKiB,
                parallelism,
            )
        }
    }

    @JvmStatic
    private external fun nativeDerivePbkdf2Sha256(
        passwordBytes: ByteArray,
        saltBytes: ByteArray,
        iterations: Int,
    ): ByteArray?

    @JvmStatic
    private external fun nativeDeriveArgon2id(
        passwordBytes: ByteArray,
        saltBytes: ByteArray,
        iterations: Int,
        memoryKiB: Int,
        parallelism: Int,
    ): ByteArray?
}
