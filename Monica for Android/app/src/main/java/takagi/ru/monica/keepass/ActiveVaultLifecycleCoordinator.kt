package takagi.ru.monica.keepass

/**
 * Lifecycle signals that can revoke or age an active vault authorization.
 *
 * The coordinator keeps a small, test-visible wiring log so a test double can
 * prove which lifecycle hook reached the authority. It deliberately contains
 * no Android types; platform callbacks live in
 * [ActiveVaultAndroidLifecycleWiring].
 */
internal enum class ActiveVaultLifecycleSignal {
    APPLICATION_BACKGROUNDED,
    APPLICATION_FOREGROUNDED,
    SCREEN_LOCKED,
    SCREEN_UNLOCKED,
    MAIN_TASK_REMOVED,
    PROCESS_RESTARTED,
}

internal data class ActiveVaultLifecycleWiringPoint(
    val signal: ActiveVaultLifecycleSignal,
    val hook: String,
    val atMillis: Long,
)

/**
 * Notified whenever the background auto-lock deadline changes. A non-null
 * deadline means the session is still live but will expire at that instant;
 * null means the deadline was cleared, the timeout is disabled or the session
 * has already been revoked.
 */
internal fun interface ActiveVaultBackgroundDeadlineListener {
    fun onBackgroundDeadlineChanged(deadlineAtMillis: Long?)
}

/**
 * Receives the authoritative screen-lock revocation after the authority has
 * already dropped the live session. [hadVaultSession] tells the listener whether
 * a vault session record existed at the moment the lock arrived (including one
 * past its deadline), so a screen-off with no session does not end an unrelated
 * app-wide session.
 */
internal fun interface ActiveVaultScreenLockListener {
    fun onScreenLocked(hadVaultSession: Boolean)
}

internal class ActiveVaultLifecycleCoordinator(
    private val authority: ActiveVaultAccessAuthority,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val records = mutableListOf<ActiveVaultLifecycleWiringPoint>()
    private val backgroundDeadlineListeners =
        mutableListOf<ActiveVaultBackgroundDeadlineListener>()
    private val screenLockListeners = mutableListOf<ActiveVaultScreenLockListener>()

    fun addBackgroundDeadlineListener(listener: ActiveVaultBackgroundDeadlineListener) {
        synchronized(backgroundDeadlineListeners) {
            if (listener !in backgroundDeadlineListeners) {
                backgroundDeadlineListeners += listener
            }
        }
    }

    fun addScreenLockListener(listener: ActiveVaultScreenLockListener) {
        synchronized(screenLockListeners) {
            if (listener !in screenLockListeners) {
                screenLockListeners += listener
            }
        }
    }

    fun onApplicationBackgrounded(fromVaultUnlockActivity: Boolean = false) {
        val now = clock()
        record(ActiveVaultLifecycleSignal.APPLICATION_BACKGROUNDED, HOOK_BACKGROUND, now)
        authority.onApplicationBackgrounded(now, fromVaultUnlockActivity)
        notifyBackgroundDeadline(authority.backgroundDeadlineAtMillis())
    }

    fun onApplicationForegrounded() {
        val now = clock()
        record(ActiveVaultLifecycleSignal.APPLICATION_FOREGROUNDED, HOOK_FOREGROUND, now)
        authority.onApplicationForegrounded(now)
        notifyBackgroundDeadline(authority.backgroundDeadlineAtMillis())
    }

    fun onScreenLocked() {
        val now = clock()
        record(ActiveVaultLifecycleSignal.SCREEN_LOCKED, HOOK_SCREEN_LOCKED, now)
        val hadVaultSession = authority.hasSessionRecord()
        authority.onScreenLocked()
        notifyScreenLock(hadVaultSession)
    }

    fun onScreenUnlocked() {
        val now = clock()
        record(ActiveVaultLifecycleSignal.SCREEN_UNLOCKED, HOOK_SCREEN_UNLOCKED, now)
        authority.onScreenUnlocked()
    }

    fun onMainTaskRemoved() {
        val now = clock()
        record(ActiveVaultLifecycleSignal.MAIN_TASK_REMOVED, HOOK_MAIN_TASK_REMOVED, now)
        authority.onMainTaskRemoved()
    }

    fun onProcessRestarted() {
        val now = clock()
        record(ActiveVaultLifecycleSignal.PROCESS_RESTARTED, HOOK_PROCESS_RESTARTED, now)
        authority.onProcessRestart()
    }

    fun wiringPoints(): List<ActiveVaultLifecycleWiringPoint> = synchronized(records) {
        records.toList()
    }

    fun clearWiringPoints() {
        synchronized(records) {
            records.clear()
        }
    }

    private fun notifyBackgroundDeadline(deadlineAtMillis: Long?) {
        val listeners = synchronized(backgroundDeadlineListeners) {
            backgroundDeadlineListeners.toList()
        }
        listeners.forEach { listener ->
            runCatching { listener.onBackgroundDeadlineChanged(deadlineAtMillis) }
        }
    }

    private fun notifyScreenLock(hadVaultSession: Boolean) {
        val listeners = synchronized(screenLockListeners) {
            screenLockListeners.toList()
        }
        listeners.forEach { listener ->
            runCatching { listener.onScreenLocked(hadVaultSession) }
        }
    }

    private fun record(
        signal: ActiveVaultLifecycleSignal,
        hook: String,
        atMillis: Long,
    ) {
        synchronized(records) {
            records += ActiveVaultLifecycleWiringPoint(signal, hook, atMillis)
            while (records.size > MAX_WIRING_POINTS) {
                records.removeAt(0)
            }
        }
    }

    private companion object {
        const val MAX_WIRING_POINTS = 128
        const val HOOK_FOREGROUND =
            "Application.ActivityLifecycleCallbacks.onActivityStarted(first activity)"
        const val HOOK_BACKGROUND =
            "Application.ActivityLifecycleCallbacks.onActivityStopped(last activity)"
        const val HOOK_SCREEN_LOCKED =
            "BroadcastReceiver ACTION_SCREEN_OFF / Keyguard locked"
        const val HOOK_SCREEN_UNLOCKED =
            "BroadcastReceiver ACTION_SCREEN_ON / ACTION_USER_PRESENT (no restore)"
        const val HOOK_MAIN_TASK_REMOVED =
            "Service.onTaskRemoved wiring hook (test double drives it in KDX-04-B)"
        const val HOOK_PROCESS_RESTARTED =
            "Application.onCreate after process death wiring hook"
    }
}
