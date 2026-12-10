package takagi.ru.monica.keepass

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.core.content.ContextCompat

/**
 * Android platform adapter for [ActiveVaultLifecycleCoordinator].
 *
 * Production attaches exactly one instance from the main-process runtime. The
 * [isDeviceUnlocked] guard closes the gap where a broadcast is missed and an
 * Activity starts while the device is still locked: the authorization is
 * revoked instead of being treated as foregrounded.
 *
 * Main-task removal has no Activity callback. [onMainTaskRemoved] is the single
 * hook the production owner calls from `MainActivity.onDestroy`; tests may
 * drive the same hook directly.
 */
internal class ActiveVaultAndroidLifecycleWiring(
    private val coordinator: ActiveVaultLifecycleCoordinator,
    private val isDeviceUnlocked: () -> Boolean = { true },
) : Application.ActivityLifecycleCallbacks {
    private var startedActivities: Int = 0
    private var screenReceiverRegistered: Boolean = false

    fun attach(application: Application) {
        application.registerActivityLifecycleCallbacks(this)
    }

    fun detach(application: Application) {
        application.unregisterActivityLifecycleCallbacks(this)
    }

    fun onMainTaskRemoved() {
        coordinator.onMainTaskRemoved()
    }

    fun onProcessRestarted() {
        coordinator.onProcessRestarted()
    }

    fun registerScreenStateReceiver(context: Context) {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(
            context.applicationContext,
            screenReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        screenReceiverRegistered = true
    }

    fun unregisterScreenStateReceiver(context: Context) {
        if (!screenReceiverRegistered) return
        runCatching { context.applicationContext.unregisterReceiver(screenReceiver) }
        screenReceiverRegistered = false
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> coordinator.onScreenLocked()
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> coordinator.onScreenUnlocked()
            }
        }
    }

    override fun onActivityStarted(activity: Activity) {
        if (startedActivities == 0) {
            if (isDeviceUnlocked()) {
                coordinator.onApplicationForegrounded()
            } else {
                coordinator.onScreenLocked()
            }
        }
        startedActivities += 1
    }

    override fun onActivityStopped(activity: Activity) {
        startedActivities = (startedActivities - 1).coerceAtLeast(0)
        if (startedActivities == 0 && !activity.isChangingConfigurations) {
            coordinator.onApplicationBackgrounded(
                fromVaultUnlockActivity = activity is ActiveVaultUnlockActivity,
            )
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
