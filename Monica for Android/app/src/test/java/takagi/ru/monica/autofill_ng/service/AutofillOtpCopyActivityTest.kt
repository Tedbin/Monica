package takagi.ru.monica.autofill_ng.service

import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Looper
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowClipboardManager
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import takagi.ru.monica.data.model.TotpData

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AutofillOtpCopyActivityTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun grantDynamicReceiverPermission() {
        // Pre-33 Robolectric enforces ContextCompat's signature permission for NOT_EXPORTED receivers.
        shadowOf(context).grantPermissions(
            "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        )
    }

    @After
    fun tearDown() {
        ShizukuClipboardPolicy.authorizedOverride = null
        ShizukuClipboardPolicy.ensureOverride = null
    }

    private fun startIntent() = Intent(context, AutofillOtpNotificationService::class.java).apply {
        action = AutofillOtpNotificationService.ACTION_START
        putExtra(AutofillOtpNotificationService.EXTRA_TOTP_JSON,
            Json.encodeToString(TotpData(secret = "JBSWY3DPEHPK3PXP")))
        putExtra(AutofillOtpNotificationService.EXTRA_DURATION_SECONDS, 30)
    }

    private fun copyIntent(): Intent {
        val notification = context.getSystemService(NotificationManager::class.java)
            .activeNotifications.single { it.id == 12001 }.notification
        val pending = notification.actions.first().actionIntent
        return shadowOf(pending).savedIntent
    }

    private fun copyPendingIntent(): android.app.PendingIntent {
        val notification = context.getSystemService(NotificationManager::class.java)
            .activeNotifications.single { it.id == 12001 }.notification
        return notification.actions.first().actionIntent
    }

    private fun findButton(view: View): Button? {
        if (view is Button) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findButton(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun awaitClipboard(clipboard: ClipboardManager, expected: String) {
        val deadline = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (clipboard.primaryClip?.getItemAt(0)?.text?.toString() == expected) return
            Thread.sleep(20)
        }
        fail("clipboard did not receive the expected OTP")
    }

    private fun awaitStartedActivity(): android.content.Intent? {
        val application = RuntimeEnvironment.getApplication()
        val deadline = System.currentTimeMillis() + 3000L
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(application).nextStartedActivity?.let { return it }
            Thread.sleep(20)
        }
        return null
    }

    @Test fun successfulCopyRendersNoWindowAndVerifiesActualClipboard() {
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            service.get().onStartCommand(startIntent(), 0, 1)
            val pending = copyPendingIntent()
            assertTrue(shadowOf(pending).isActivity)
            val intent = copyIntent()
            assertEquals(AutofillOtpCopyActivity::class.java.name, intent.component?.className)
            assertFalse(intent.hasExtra(AutofillOtpNotificationService.EXTRA_TOTP_JSON))
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Fixture", "before-copy"))
            val activity = Robolectric.buildActivity(AutofillOtpCopyActivity::class.java, intent)
                .create().start().resume().visible()
            try {
                val content = activity.get().findViewById<ViewGroup>(android.R.id.content)
                assertEquals(0, content.childCount)
                assertEquals("before-copy", clipboard.primaryClip!!.getItemAt(0).text.toString())
                shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(false)
                val expected = AutofillOtpNotificationService.resolveCopyCode(
                    intent.getStringExtra(AutofillOtpNotificationService.EXTRA_SESSION_TOKEN))
                activity.windowFocusChanged(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(expected, clipboard.primaryClip!!.getItemAt(0).text.toString())
                assertEquals("OTP Code", clipboard.primaryClip!!.description.label.toString())
                assertEquals(0, content.childCount)
                assertTrue(activity.get().isFinishing)
            } finally { activity.pause().stop().destroy() }
        } finally { service.destroy() }
    }

    @Test fun replacingOrDestroyingSessionInvalidatesOldCopyToken() {
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        service.get().onStartCommand(startIntent(), 0, 1)
        val oldIntent = copyIntent()
        val oldToken = oldIntent.getStringExtra(AutofillOtpNotificationService.EXTRA_SESSION_TOKEN)
        assertNotNull(AutofillOtpNotificationService.resolveCopyCode(oldToken))
        service.get().onStartCommand(startIntent(), 0, 2)
        val freshIntent = copyIntent()
        assertNotEquals(
            oldIntent.getStringExtra(AutofillOtpNotificationService.EXTRA_SESSION_TOKEN),
            freshIntent.getStringExtra(AutofillOtpNotificationService.EXTRA_SESSION_TOKEN)
        )
        assertNull(AutofillOtpNotificationService.resolveCopyCode(oldToken))
        val freshToken = freshIntent.getStringExtra(AutofillOtpNotificationService.EXTRA_SESSION_TOKEN)
        assertNotNull(AutofillOtpNotificationService.resolveCopyCode(freshToken))
        service.destroy()
        assertNull(AutofillOtpNotificationService.resolveCopyCode(freshToken))
    }

    @Test fun lockedDeviceCannotCopyEvenWithWindowFocus() {
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            service.get().onStartCommand(startIntent(), 0, 1)
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Fixture", "unchanged"))
            shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(true)
            val activity = Robolectric.buildActivity(AutofillOtpCopyActivity::class.java, copyIntent())
                .create().start().resume().visible()
            try {
                activity.windowFocusChanged(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("unchanged", clipboard.primaryClip!!.getItemAt(0).text.toString())
                assertTrue(activity.get().isFinishing)
            } finally { activity.pause().stop().destroy() }
        } finally { service.destroy() }
    }

    @Test
    @Config(shadows = [RejectingClipboard::class])
    fun silentlyRejectedWriteShowsRetryInsteadOfReportingSuccess() {
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            service.get().onStartCommand(startIntent(), 0, 1)
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Fixture", "old clipboard"))
            RejectingClipboard.rejectWrites = true
            shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(false)
            val activity = Robolectric.buildActivity(AutofillOtpCopyActivity::class.java, copyIntent())
                .create().start().resume().visible()
            try {
                activity.windowFocusChanged(true)
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("old clipboard", clipboard.primaryClip!!.getItemAt(0).text.toString())
                assertFalse(activity.get().isFinishing)
                val retry = findButton(activity.get().window.decorView)
                assertNotNull(retry)
                assertEquals(View.VISIBLE, retry!!.visibility)
                RejectingClipboard.rejectWrites = false
                retry.performClick()
                assertEquals("OTP Code", clipboard.primaryClip!!.description.label.toString())
                assertTrue(activity.get().isFinishing)
            } finally { activity.pause().stop().destroy() }
        } finally {
            RejectingClipboard.rejectWrites = false
            service.destroy()
        }
    }

    @Test fun defaultNotificationUsesDirectFallbackActivityOnSPlus() {
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            service.get().onStartCommand(startIntent(), 0, 1)
            val pending = copyPendingIntent()
            assertTrue(shadowOf(pending).isActivity)
            assertEquals(
                AutofillOtpCopyActivity::class.java.name,
                copyIntent().component?.className
            )
        } finally {
            service.destroy()
        }
    }

    @Test
    @Config(sdk = [30])
    fun preSNotificationCopyUsesSilentService() {
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            service.get().onStartCommand(startIntent(), 0, 1)
            val pending = copyPendingIntent()
            assertTrue(shadowOf(pending).isService)
            val intent = copyIntent()
            assertEquals(AutofillOtpNotificationService::class.java.name, intent.component?.className)
            assertEquals(AutofillOtpNotificationService.ACTION_COPY, intent.action)
        } finally {
            service.destroy()
        }
    }

    @Test
    @Config(sdk = [30])
    fun preSBackgroundCopyIsSilentAndDoesNotStartActivity() {
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            service.get().onStartCommand(startIntent(), 0, 1)
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Fixture", "before-copy"))
            shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(false)
            val copyIntent = copyIntent()
            val expected = AutofillOtpNotificationService.resolveCopyCode(
                copyIntent.getStringExtra(AutofillOtpNotificationService.EXTRA_SESSION_TOKEN))
            assertNotNull(expected)

            service.get().onStartCommand(copyIntent, 0, 2)
            awaitClipboard(clipboard, expected!!)

            assertEquals(expected, clipboard.primaryClip!!.getItemAt(0).text.toString())
            assertNull(shadowOf(RuntimeEnvironment.getApplication()).nextStartedActivity)
        } finally {
            service.destroy()
        }
    }

    @Test
    @Config(sdk = [30], shadows = [RejectingClipboard::class])
    fun preSRejectedBackgroundWriteStartsFocusActivity() {
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            service.get().onStartCommand(startIntent(), 0, 1)
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Fixture", "old clipboard"))
            shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(false)
            RejectingClipboard.rejectWrites = true

            service.get().onStartCommand(copyIntent(), 0, 2)
            val started = awaitStartedActivity()
            assertNotNull(started)
            assertEquals(AutofillOtpCopyActivity::class.java.name, started!!.component?.className)
        } finally {
            RejectingClipboard.rejectWrites = false
            service.destroy()
        }
    }

    @Test fun shizukuAuthorizedNotificationUsesServicePendingIntent() {
        ShizukuClipboardPolicy.authorizedOverride = true
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            service.get().onStartCommand(startIntent(), 0, 1)
            val pending = copyPendingIntent()
            assertTrue(shadowOf(pending).isService)
            val intent = copyIntent()
            assertEquals(AutofillOtpNotificationService::class.java.name, intent.component?.className)
            assertEquals(AutofillOtpNotificationService.ACTION_COPY, intent.action)
        } finally {
            service.destroy()
        }
    }

    @Test fun shizukuAuthorizedCopyChecksDeviceLockBeforeWriting() {
        ShizukuClipboardPolicy.authorizedOverride = true
        val ensureCalled = kotlinx.coroutines.CompletableDeferred<Unit>()
        ShizukuClipboardPolicy.ensureOverride = {
            ensureCalled.complete(Unit)
            true
        }
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            service.get().onStartCommand(startIntent(), 0, 1)
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Fixture", "before-copy"))
            shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(true)

            val copyServiceIntent = copyIntent()
            service.get().onStartCommand(copyServiceIntent, 0, 2)
            kotlinx.coroutines.runBlocking { ensureCalled.await() }
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("before-copy", clipboard.primaryClip!!.getItemAt(0).text.toString())
        } finally {
            service.destroy()
        }
    }

    @Test fun shizukuAuthorizedCopyRevalidatesSessionAndOnlyStopsMatchingSession() {
        ShizukuClipboardPolicy.authorizedOverride = true
        val ensureDeferred = kotlinx.coroutines.CompletableDeferred<Boolean>()
        ShizukuClipboardPolicy.ensureOverride = { ensureDeferred.await() }

        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            // Start session 1
            service.get().onStartCommand(startIntent(), 0, 1)
            val session1CopyIntent = copyIntent()
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Fixture", "before-copy"))
            shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(false)

            // Trigger copy for session 1 while ensure is waiting
            service.get().onStartCommand(session1CopyIntent, 0, 2)

            // Start session 2 before ensure finishes
            val session2StartIntent = Intent(context, AutofillOtpNotificationService::class.java).apply {
                action = AutofillOtpNotificationService.ACTION_START
                putExtra(AutofillOtpNotificationService.EXTRA_TOTP_JSON,
                    Json.encodeToString(TotpData(secret = "GEZDGNBVGY3TQOJQ")))
                putExtra(AutofillOtpNotificationService.EXTRA_DURATION_SECONDS, 30)
            }
            service.get().onStartCommand(session2StartIntent, 0, 3)
            val session2Token = copyIntent().getStringExtra(AutofillOtpNotificationService.EXTRA_SESSION_TOKEN)

            // Complete ensure for session 1
            ensureDeferred.complete(true)
            shadowOf(Looper.getMainLooper()).idle()

            // Session 1's stale copy must not have overwritten clipboard
            assertEquals("before-copy", clipboard.primaryClip!!.getItemAt(0).text.toString())
            // Session 2 must still be active and its token valid
            assertNotNull(AutofillOtpNotificationService.resolveCopyCode(session2Token))
        } finally {
            service.destroy()
        }
    }

    @Test fun shizukuAuthorizedCopyResolvesFreshCodeAfterAwaitingShizuku() {
        ShizukuClipboardPolicy.authorizedOverride = true
        ShizukuClipboardPolicy.ensureOverride = { true }
        val service = Robolectric.buildService(AutofillOtpNotificationService::class.java).create()
        try {
            service.get().onStartCommand(startIntent(), 0, 1)
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("Fixture", "before-copy"))
            shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(false)

            val copyServiceIntent = copyIntent()
            val token = copyServiceIntent.getStringExtra(AutofillOtpNotificationService.EXTRA_SESSION_TOKEN)
            val expectedCode = AutofillOtpNotificationService.resolveCopyCode(token)

            service.get().onStartCommand(copyServiceIntent, 0, 2)
            val deadline = System.currentTimeMillis() + 3000L
            while (System.currentTimeMillis() < deadline && clipboard.primaryClip?.getItemAt(0)?.text?.toString() == "before-copy") {
                Thread.sleep(20)
                shadowOf(Looper.getMainLooper()).idle()
            }

            assertEquals(expectedCode, clipboard.primaryClip!!.getItemAt(0).text.toString())
            assertEquals("OTP Code", clipboard.primaryClip!!.description.label.toString())
        } finally {
            service.destroy()
        }
    }

    @Implements(ClipboardManager::class)
    class RejectingClipboard : ShadowClipboardManager() {
        @Implementation
        override fun setPrimaryClip(clip: ClipData) {
            if (!rejectWrites) super.setPrimaryClip(clip)
        }

        companion object { var rejectWrites = false }
    }
}
