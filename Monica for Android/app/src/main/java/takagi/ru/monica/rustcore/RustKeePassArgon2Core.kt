package takagi.ru.monica.rustcore

/**
 * Optional byte-oriented Argon2d KDF bridge used by the Kotpass KDF provider.
 * A null result means the caller should use Kotpass's Kotlin implementation.
 */
object RustKeePassArgon2Core {

    /**
     * Loads the shared Rust JNI library ahead of an unlock attempt so the first
     * KDBX Argon2 call does not pay the dynamic-loader cost inside the decode.
     * Safe to call from a background thread; a failure only selects the Kotlin
     * fallback, exactly like a normal derivation call.
     */
    fun warmUp() {
        RustNativeRuntime.ensureLoaded()
    }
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
        outputLength: Int,
    ): ByteArray? {
        if ((variant != ARGON2D_VARIANT && variant != ARGON2ID_VARIANT) ||
            iterations <= 0L || parallelism <= 0 ||
            memoryBytes <= 0L || outputLength <= 0
        ) return null
        return RustNativeRuntime.call("keepass Argon2") {
            nativeDeriveArgon2(
                variant,
                version,
                password,
                salt,
                secretKey,
                associatedData,
                iterations,
                parallelism,
                memoryBytes,
                outputLength,
            )
        }
    }

    @JvmStatic
    private external fun nativeDeriveArgon2(
        variant: Int,
        version: Int,
        password: ByteArray,
        salt: ByteArray,
        secretKey: ByteArray?,
        associatedData: ByteArray?,
        iterations: Long,
        parallelism: Int,
        memoryBytes: Long,
        outputLength: Int,
    ): ByteArray?

    const val ARGON2D_VARIANT = 0
    const val ARGON2ID_VARIANT = 2
}
