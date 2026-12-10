package takagi.ru.monica.rustcore

import android.util.Log

/** Shared loader and diagnostics for the optional Rust JNI provider. */
internal object RustNativeRuntime {
    private const val TAG = "MonicaRustNative"
    private const val LIBRARY_NAME = "monica_rust_jni"

    @Volatile
    private var loadAttempted = false

    @Volatile
    private var nativeAvailable = false

    @Volatile
    var isDegraded: Boolean = false
        private set

    @Volatile
    var failureReason: String? = null
        private set

    fun ensureLoaded(): Boolean {
        if (!loadAttempted) {
            synchronized(this) {
                if (!loadAttempted) {
                    try {
                        System.loadLibrary(LIBRARY_NAME)
                        nativeAvailable = true
                        logInfo("Rust JNI loaded successfully")
                    } catch (error: UnsatisfiedLinkError) {
                        markDegraded(
                            "WARNING: Rust JNI library unavailable; Kotlin fallback is active",
                            error,
                        )
                    } catch (error: Throwable) {
                        markDegraded(
                            "ERROR: Rust JNI initialization failed; Kotlin fallback is active",
                            error,
                            severe = true,
                        )
                    } finally {
                        loadAttempted = true
                    }
                }
            }
        }
        return nativeAvailable
    }

    /** Runs a native call without allowing a missing or broken library to escape. */
    fun <T> call(operation: String, block: () -> T): T? {
        if (!ensureLoaded()) return null
        return try {
            block()
        } catch (error: UnsatisfiedLinkError) {
            markDegraded(
                "ERROR: Rust JNI call '$operation' failed; Kotlin fallback is active",
                error,
                severe = true,
            )
            null
        } catch (error: Throwable) {
            logError("ERROR: Rust JNI call '$operation' failed", error)
            null
        }
    }

    private fun markDegraded(message: String, error: Throwable, severe: Boolean = false) {
        nativeAvailable = false
        isDegraded = true
        failureReason = error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName
        if (severe) logError(message, error) else logWarning(message, error)
    }

    private fun logInfo(message: String) {
        runCatching { Log.i(TAG, message) }
    }

    private fun logWarning(message: String, error: Throwable) {
        runCatching { Log.w(TAG, message, error) }
    }

    private fun logError(message: String, error: Throwable) {
        runCatching { Log.e(TAG, message, error) }
    }
}
