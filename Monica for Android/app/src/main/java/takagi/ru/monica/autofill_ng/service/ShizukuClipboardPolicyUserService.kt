package takagi.ru.monica.autofill_ng.service

import android.content.Context
import android.os.Binder
import android.os.Process
import androidx.annotation.Keep
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import takagi.ru.monica.BuildConfig

@Keep
class ShizukuClipboardPolicyUserService(context: Context) : IMonicaClipboardPolicy.Stub() {
    private val callerUid = context.applicationInfo.uid
    private val userId = callerUid / 100_000
    private var used = false

    init {
        check(context.packageName == BuildConfig.APPLICATION_ID)
        check(Process.myUid() == SHELL_UID) { "Only the ADB Shizuku backend is supported" }
    }

    override fun ensureWriteClipboard(): Boolean {
        if (Binder.getCallingUid() != callerUid || Process.myUid() != SHELL_UID || used) return false
        used = true
        return runCatching {
            val packageName = BuildConfig.APPLICATION_ID
            val set = runCommand("set", packageName, "WRITE_CLIPBOARD", "allow") != null
            set && runCommand("get", packageName, "WRITE_CLIPBOARD")
                ?.contains("allow", ignoreCase = true) == true
        }.getOrDefault(false)
    }

    override fun destroy() {
        val uid = Binder.getCallingUid()
        if (uid == callerUid || uid == SHELL_UID || uid == 0) exitProcess(0)
    }

    private fun runCommand(operation: String, packageName: String, op: String, mode: String? = null): String? {
        val command = mutableListOf("/system/bin/cmd", "appops", operation, "--user", userId.toString(), packageName, op)
        if (mode != null) command += mode
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        return try {
            if (!process.waitFor(3, TimeUnit.SECONDS) || process.exitValue() != 0) null
            else process.inputStream.bufferedReader().use { it.readText().take(1024) }
        } finally { process.destroyForcibly() }
    }

    private companion object { const val SHELL_UID = 2000 }
}
