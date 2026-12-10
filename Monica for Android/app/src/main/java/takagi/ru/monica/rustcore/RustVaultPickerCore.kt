package takagi.ru.monica.rustcore

import android.os.Looper

/** Sheet-owned display metadata. No password, full card number, note body or artwork crosses JNI. */
internal object RustVaultPickerCore {
    private fun isWorkerThread(): Boolean =
        runCatching { Looper.myLooper() != Looper.getMainLooper() }.getOrDefault(false)

    private val available by lazy {
        val handle = RustNativeRuntime.call("vault picker self-test") {
            nativeOpen(byteArrayOf(0x4d, 0x4f, 0x50, 0x31, 0, 0, 0, 0))
        } ?: return@lazy false
        if (handle <= 0) false else try {
            RustNativeRuntime.call("vault picker self-test query") {
                nativeFilter(handle, "", -1)?.isEmpty() == true
            } == true
        } finally {
            RustNativeRuntime.call("vault picker self-test close") { nativeClose(handle) }
        }
    }

    fun open(metadata: ByteArray): Long? {
        if (!isWorkerThread() || metadata.size !in 8..64 * 1024 * 1024 || !available) return null
        return RustNativeRuntime.call("vault picker open") {
            nativeOpen(metadata).takeIf { it > 0 }
        }
    }

    fun filter(handle: Long, normalizedQuery: String, source: Int): IntArray? {
        if (!isWorkerThread() || handle <= 0 || source < -1) return null
        return RustNativeRuntime.call("vault picker filter") {
            nativeFilter(handle, normalizedQuery, source)
        }
    }

    fun close(handle: Long) {
        if (handle > 0) RustNativeRuntime.call("vault picker close") { nativeClose(handle) }
    }

    @JvmStatic private external fun nativeOpen(metadata: ByteArray): Long
    @JvmStatic private external fun nativeFilter(handle: Long, query: String, source: Int): IntArray?
    @JvmStatic private external fun nativeClose(handle: Long)
}
