package takagi.ru.monica.autofill_ng.service

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.card.MaterialCardView
import takagi.ru.monica.R
import takagi.ru.monica.notifications.LiveUpdateNotifications
import takagi.ru.monica.utils.LocaleHelper
import takagi.ru.monica.utils.StartupLanguageCache

/**
 * Focused window for ROMs that reject background clipboard writes.
 *
 * The window stays transparent and has no content until a write is rejected, so a successful
 * copy never renders UI. The notification launches it directly because a service cannot start
 * this activity on S+ (notification trampoline ban).
 */
class AutofillOtpCopyActivity : Activity() {
    private var attempted = false
    private var failureShown = false
    private var status: TextView? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.setLocale(newBase, StartupLanguageCache.read(newBase)))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !attempted) {
            // Wait until the focused window has completed the current UI dispatch.
            window.decorView.post {
                if (!attempted && hasWindowFocus() && !isFinishing && !isDestroyed) {
                    attempted = true
                    copyCurrentCode()
                }
            }
        }
    }

    private fun copyCurrentCode() {
        if (LiveUpdateNotifications.isDeviceLocked(this)) {
            Toast.makeText(this, R.string.live_update_unlock_to_copy, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val token = intent.getStringExtra(AutofillOtpNotificationService.EXTRA_SESSION_TOKEN)
        val code = AutofillOtpNotificationService.resolveCopyCode(token)
        if (code == null) {
            Toast.makeText(this, R.string.autofill_otp_copy_expired, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val outcome = copyOtpCodeToClipboard(this, code)
        Log.d(TAG, "Focused OTP clipboard copy outcome=$outcome")
        if (outcome == OtpClipboardCopyOutcome.VERIFIED) {
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
            runCatching {
                startService(Intent(this, AutofillOtpNotificationService::class.java)
                    .setAction(AutofillOtpNotificationService.ACTION_COPY_COMPLETE)
                    .putExtra(AutofillOtpNotificationService.EXTRA_SESSION_TOKEN, token))
            }
            finish()
        } else {
            showFailureUi()
        }
    }

    private fun showFailureUi() {
        if (isFinishing || isDestroyed) return
        if (failureShown) {
            status?.setText(R.string.autofill_otp_copy_failed)
            return
        }
        failureShown = true
        val density = resources.displayMetrics.density
        val padding = (24 * density).toInt()
        val message = TextView(this).apply { setText(R.string.autofill_otp_copy_failed) }
        val retry = Button(this).apply {
            setText(R.string.copy)
            setOnClickListener { if (hasWindowFocus()) copyCurrentCode() }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(message)
            addView(retry)
        }
        val card = MaterialCardView(this).apply {
            radius = 24 * density
            setCardElevation(8 * density)
            addView(column)
        }
        val root = FrameLayout(this).apply {
            val margin = (16 * density).toInt()
            addView(card, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply { setMargins(margin, margin, margin, margin) })
        }
        status = message
        setContentView(root)
    }

    private companion object {
        const val TAG = "AutofillOtpCopy"
    }
}
