package takagi.ru.monica.security

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 后台自动锁定管理器。
 *
 * 监听全局应用级进程前后台切换（基于 [ProcessLifecycleOwner]）。
 * 当应用退入后台（ON_STOP）时：
 * 1. 若配置为立即锁定（autoLockMinutes <= 0），立即调用 [SessionManager.markLocked]，清除内存主密钥。
 * 2. 若配置了有限超时（autoLockMinutes > 0），计算剩余会话时长并启动协程后台倒计时。
 *    若在倒计时结束时应用仍处于后台，主动执行锁定并抹除内存中的 MDK。
 * 3. 若配置为从不锁定（autoLockMinutes == -1），不进行倒计时。
 *
 * 当应用切回前台（ON_START）时：
 * 1. 取消挂起的后台倒计时任务。
 * 2. 检查会话是否已过期（处理设备深度睡眠导致协程延迟未及时触发的情况），若已过期立即执行锁定。
 */
object BackgroundAutoLockManager {
    private const val TAG = "BackgroundAutoLock"

    @Volatile
    private var isAppInForeground: Boolean = false

    @Volatile
    private var backgroundLockJob: Job? = null

    private var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var dispatcher: CoroutineDispatcher = Dispatchers.Default
    private var lockAction: () -> Unit = { SessionManager.markLocked() }
    private var isUnlockedProvider: () -> Boolean = { SessionManager.isUnlocked.value }
    private var isExpiredProvider: () -> Boolean = { SessionManager.isSessionExpired() }
    private var remainingMillisProvider: () -> Long = { SessionManager.getRemainingMillis() }
    private var timeoutMinutesProvider: () -> Int = { SessionManager.getAutoLockTimeout() }

    private var isInitialized = false

    private fun logDebug(message: String) {
        runCatching { Log.d(TAG, message) }
    }

    private fun logWarn(message: String, throwable: Throwable? = null) {
        runCatching { Log.w(TAG, message, throwable) }
    }

    fun initialize(application: Application) {
        if (isInitialized) return
        isInitialized = true

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> onAppForegrounded()
                Lifecycle.Event.ON_STOP -> onAppBackgrounded()
                else -> Unit
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching {
                ProcessLifecycleOwner.get().lifecycle.addObserver(observer)
            }.onFailure { logWarn("Failed to register ProcessLifecycleOwner observer", it) }
        } else {
            Handler(Looper.getMainLooper()).post {
                runCatching {
                    ProcessLifecycleOwner.get().lifecycle.addObserver(observer)
                }.onFailure { logWarn("Failed to register ProcessLifecycleOwner observer", it) }
            }
        }
    }

    fun onAppForegrounded() {
        isAppInForeground = true
        cancelScheduledLock()
        if (isUnlockedProvider() && isExpiredProvider()) {
            logDebug("Session expired while in background, locking on foreground")
            lockAction()
        }
    }

    fun onAppBackgrounded() {
        isAppInForeground = false
        scheduleLockForCurrentSession()
    }

    /**
     * Called when a session becomes unlocked or active (e.g. from an autofill/IME service,
     * developer bypass unlock, or session refresh).
     * If the app is currently in background (no Activity is in foreground), start the auto-lock timer.
     */
    fun onSessionUnlocked() {
        if (!isAppInForeground) {
            scheduleLockForCurrentSession()
        }
    }

    private fun scheduleLockForCurrentSession() {
        if (!isUnlockedProvider()) return

        val timeoutMinutes = timeoutMinutesProvider()
        if (timeoutMinutes == -1) {
            // 从不锁定
            cancelScheduledLock()
            return
        }
        if (timeoutMinutes <= 0) {
            logDebug("Immediate auto-lock triggered for background session")
            cancelScheduledLock()
            lockAction()
            return
        }

        val remainingMs = remainingMillisProvider()
        if (remainingMs <= 0L) {
            logDebug("Session already expired upon background check, locking now")
            cancelScheduledLock()
            lockAction()
            return
        }

        scheduleDelayedLock(remainingMs, timeoutMinutes)
    }

    fun onAutoLockTimeoutChanged(minutes: Int) {
        if (isAppInForeground) return
        if (!isUnlockedProvider()) return

        if (minutes == -1) {
            cancelScheduledLock()
            return
        }
        if (minutes <= 0) {
            cancelScheduledLock()
            lockAction()
            return
        }

        val remainingMs = remainingMillisProvider()
        if (remainingMs <= 0L) {
            cancelScheduledLock()
            lockAction()
            return
        }

        scheduleDelayedLock(remainingMs, minutes)
    }

    fun onSessionLocked() {
        cancelScheduledLock()
    }

    private fun scheduleDelayedLock(delayMs: Long, timeoutMinutes: Int) {
        cancelScheduledLock()
        backgroundLockJob = scope.launch(dispatcher) {
            logDebug("Scheduled background auto-lock in ${delayMs}ms ($timeoutMinutes min)")
            delay(delayMs)
            if (!isAppInForeground && isUnlockedProvider()) {
                logDebug("Background auto-lock triggered after timeout")
                lockAction()
            }
        }
    }

    fun cancelScheduledLock() {
        backgroundLockJob?.cancel()
        backgroundLockJob = null
    }

    @VisibleForTesting
    fun isForeground(): Boolean = isAppInForeground

    @VisibleForTesting
    fun hasScheduledLock(): Boolean = backgroundLockJob?.isActive == true

    @VisibleForTesting
    internal fun configureForTesting(
        testScope: CoroutineScope,
        testDispatcher: CoroutineDispatcher,
        customLockAction: () -> Unit = lockAction,
        customIsUnlockedProvider: () -> Boolean = isUnlockedProvider,
        customIsExpiredProvider: () -> Boolean = isExpiredProvider,
        customRemainingMillisProvider: () -> Long = remainingMillisProvider,
        customTimeoutMinutesProvider: () -> Int = timeoutMinutesProvider,
    ) {
        scope = testScope
        dispatcher = testDispatcher
        lockAction = customLockAction
        isUnlockedProvider = customIsUnlockedProvider
        isExpiredProvider = customIsExpiredProvider
        remainingMillisProvider = customRemainingMillisProvider
        timeoutMinutesProvider = customTimeoutMinutesProvider
        cancelScheduledLock()
        isAppInForeground = false
    }

    @VisibleForTesting
    internal fun resetForTesting() {
        cancelScheduledLock()
        isAppInForeground = false
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        dispatcher = Dispatchers.Default
        lockAction = { SessionManager.markLocked() }
        isUnlockedProvider = { SessionManager.isUnlocked.value }
        isExpiredProvider = { SessionManager.isSessionExpired() }
        remainingMillisProvider = { SessionManager.getRemainingMillis() }
        timeoutMinutesProvider = { SessionManager.getAutoLockTimeout() }
    }
}
