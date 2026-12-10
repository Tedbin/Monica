package takagi.ru.monica.ui.lock

import android.content.ContextWrapper
import android.view.ContextThemeWrapper
import androidx.fragment.app.FragmentActivity
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
class GlobalVaultUnlockOverlayContextTest {

    @Test
    fun dialogThemeWrappersResolveToTheHostActivity() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val dialogContext = ContextThemeWrapper(
                ContextThemeWrapper(activity, android.R.style.Theme_Material_Light),
                android.R.style.Theme_Material_Light_Dialog,
            )

            assertSame(activity, dialogContext.findHostFragmentActivity())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun nonActivityContextsResolveToNull() {
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        try {
            val wrappedApplication = ContextWrapper(controller.get().applicationContext)

            assertNull(wrappedApplication.findHostFragmentActivity())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
