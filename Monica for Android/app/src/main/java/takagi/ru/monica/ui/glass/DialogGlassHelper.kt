package takagi.ru.monica.ui.glass

import android.app.Activity
import android.app.Dialog
import android.content.ContextWrapper
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView

/**
 * Window-level backdrop blur manager for Android 13+ (API 33+).
 * Automatically configures FLAG_BLUR_BEHIND on dialogs and modal windows.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
object DialogGlassHelper {

    fun applyWindowBlur(window: Window?, blurRadius: Int = 32) {
        if (window == null) return
        try {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply {
                blurBehindRadius = blurRadius
            }
        } catch (_: Exception) {
            // Graceful fallback if window manager denies blur flags
        }
    }

    fun findWindow(view: View): Window? {
        var current: View? = view
        while (current != null) {
            val parent = current.parent
            if (parent is View) {
                current = parent
            } else {
                break
            }
        }

        // Try extracting Dialog from View context
        var context = view.context
        while (context is ContextWrapper) {
            if (context is Activity) {
                return context.window
            }
            context = context.baseContext
        }
        return null
    }
}

/**
 * Composable effect to apply system-level blur behind the current dialog or popup window.
 */
@Composable
fun ApplyWindowBlurEffect(blurRadius: Int = 32) {
    val view = LocalView.current
    LaunchedEffect(view) {
        val window = DialogGlassHelper.findWindow(view)
        DialogGlassHelper.applyWindowBlur(window, blurRadius)
    }
}
