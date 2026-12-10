package takagi.ru.monica.keepass

import android.app.ActivityManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.util.Log
import java.io.File

/**
 * Same-UID, non-exported entry point for the IME unlock handshake.
 *
 * The service never opens a vault and never mints a grant. It only proves that
 * the caller is the real `:ime` process, registers a one-time request with the
 * main-process broker, and launches the user-presence Activity. The grant is
 * returned through the caller-supplied one-way callback, never as a service
 * reply or Activity result.
 */
class ActiveVaultUnlockBrokerService : Service() {

    private data class CallerInfo(
        val uid: Int,
        val pid: Int,
        val processName: String,
    ) {
        fun asBrokerCaller(): ActiveVaultBrokerCaller =
            ActiveVaultBrokerCaller(uid = uid, pid = pid, processName = processName)
    }

    private val binder = object : IActiveVaultUnlockBroker.Stub() {
        override fun requestUnlock(
            request: Bundle?,
            callback: IActiveVaultUnlockCallback?,
        ): Bundle {
            val caller = callerOrNull()
                ?: return reply(ActiveVaultIpcProtocol.CODE_CALLER_REJECTED)
            if (!ActiveVaultRuntime.isVaultOwnerProcess || !ActiveVaultRuntime.lifecycleReady) {
                return reply(ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
            }
            val args = request ?: return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            if (args.getInt(
                    ActiveVaultIpcProtocol.KEY_CLIENT_VERSION,
                    ActiveVaultIpcProtocol.INTERFACE_VERSION,
                ) != ActiveVaultIpcProtocol.INTERFACE_VERSION
            ) {
                return reply(ActiveVaultIpcProtocol.CODE_VERSION_MISMATCH)
            }
            val purpose = parsePurpose(args)
            if (purpose != ActiveVaultPurpose.IME) {
                return reply(ActiveVaultIpcProtocol.CODE_WRONG_PURPOSE)
            }
            val databaseId = args.getLong(ActiveVaultIpcProtocol.KEY_DATABASE_ID, -1L)
            if (databaseId <= 0L || callback == null) {
                return reply(ActiveVaultIpcProtocol.CODE_INVALID_REQUEST)
            }

            val result = ActiveVaultUnlockBroker.request(
                callback = callback,
                caller = caller.asBrokerCaller(),
                databaseId = databaseId,
            )
            if (result.getInt(ActiveVaultIpcProtocol.KEY_CODE, -1) !=
                ActiveVaultIpcProtocol.CODE_OK
            ) {
                return result
            }
            val requestId = result.getString(ActiveVaultIpcProtocol.KEY_REQUEST_ID)
                ?: return reply(ActiveVaultIpcProtocol.CODE_INTERNAL)
            if (!launchUnlockActivity(requestId)) {
                ActiveVaultUnlockBroker.completeDenied(
                    requestId,
                    ActiveVaultFailure.UnlockCancelled,
                )
                return reply(ActiveVaultIpcProtocol.CODE_LIFECYCLE_UNAVAILABLE)
            }
            return result
        }

        override fun cancel(request: Bundle?) {
            val caller = callerOrNull() ?: return
            ActiveVaultUnlockBroker.cancel(caller.asBrokerCaller())
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (!ActiveVaultRuntime.isVaultOwnerProcess) {
            stopSelf()
            return null
        }
        return binder
    }

    override fun onUnbind(intent: Intent?): Boolean {
        ActiveVaultUnlockBroker.cancelAll()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        ActiveVaultUnlockBroker.cancelAll()
        super.onDestroy()
    }

    private fun launchUnlockActivity(requestId: String): Boolean =
        runCatching {
            startActivity(
                Intent(this, ActiveVaultUnlockActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    )
                    putExtra(ActiveVaultUnlockActivity.EXTRA_REQUEST_ID, requestId)
                }
            )
            true
        }.getOrElse { error ->
            Log.w(TAG, "unlock Activity launch failed: ${error.javaClass.simpleName}")
            false
        }

    private fun callerOrNull(): CallerInfo? {
        val uid = Binder.getCallingUid()
        val pid = Binder.getCallingPid()
        val processName = resolveProcessName(pid) ?: return null
        if (!ActiveVaultIpcCallerPolicy.isAccepted(
                callerUid = uid,
                ownerUid = Process.myUid(),
                callerPid = pid,
                ownerPid = Process.myPid(),
                callerProcessName = processName,
                packageName = packageName,
            )
        ) {
            return null
        }
        return CallerInfo(uid = uid, pid = pid, processName = processName)
    }

    private fun resolveProcessName(pid: Int): String? {
        val direct = runCatching {
            val bytes = File("/proc/$pid/cmdline").readBytes()
            String(bytes, Charsets.UTF_8).substringBefore('\u0000')
        }.getOrNull()
        if (!direct.isNullOrBlank()) return direct
        return getSystemService(ActivityManager::class.java)
            ?.runningAppProcesses
            ?.firstOrNull { it.pid == pid }
            ?.processName
    }

    private fun parsePurpose(args: Bundle): ActiveVaultPurpose? =
        args.getString(ActiveVaultIpcProtocol.KEY_PURPOSE)?.let { name ->
            runCatching { ActiveVaultPurpose.valueOf(name) }.getOrNull()
        }

    private fun reply(code: Int): Bundle = Bundle().apply {
        putInt(ActiveVaultIpcProtocol.KEY_CODE, code)
    }

    private companion object {
        const val TAG = "ActiveVaultUnlockSvc"
    }
}
