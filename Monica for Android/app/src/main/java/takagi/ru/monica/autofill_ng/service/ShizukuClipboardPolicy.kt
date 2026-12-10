package takagi.ru.monica.autofill_ng.service

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

/** Enables only Monica's fixed clipboard write AppOp through an already-authorized Shizuku shell. */
object ShizukuClipboardPolicy {
    private const val PERMISSION_REQUEST = 9533
    private const val SHELL_UID = 2000
    private val lock = Mutex()

    @Volatile
    internal var authorizedOverride: Boolean? = null

    @Volatile
    internal var ensureOverride: (suspend (Context) -> Boolean)? = null

    fun authorized(): Boolean = authorizedOverride ?: runCatching {
        Shizuku.pingBinder() && Shizuku.getUid() == SHELL_UID &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    suspend fun ensure(context: Context): Boolean =
        ensureOverride?.invoke(context) ?: lock.withLock {
        if (!authorized()) return@withLock false
        val app = context.applicationContext
        val args = Shizuku.UserServiceArgs(ComponentName(app, ShizukuClipboardPolicyUserService::class.java))
            .tag("monica-clipboard-policy-${android.os.Process.myUid()}")
            .version(1).processNameSuffix("clipboard_policy").debuggable(false).daemon(false)
        val ready = CompletableDeferred<IMonicaClipboardPolicy>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder?.pingBinder() == true) ready.complete(IMonicaClipboardPolicy.Stub.asInterface(binder))
                else ready.completeExceptionally(IllegalStateException("Clipboard helper unavailable"))
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                ready.completeExceptionally(IllegalStateException("Clipboard helper disconnected"))
            }
        }
        try {
            withContext(Dispatchers.Main.immediate) { Shizuku.bindUserService(args, connection) }
            withTimeout(5_000) { ready.await() }.ensureWriteClipboard()
        } catch (_: Exception) {
            false
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                runCatching { Shizuku.unbindUserService(args, connection, true) }
            }
        }
    }
}
