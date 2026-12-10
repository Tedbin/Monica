package takagi.ru.monica.ui.main.layout

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** True when the floating main tab bar is drawn over the current content. */
val LocalMainBottomNavVisible = staticCompositionLocalOf { false }

private val MainBottomNavOverlayHeight = 92.dp

/**
 * Clearance a floating action layer needs at the bottom of the screen.
 * Reserves the floating tab bar only where it is actually drawn; otherwise keeps
 * just the system navigation bar inset.
 */
@Composable
fun floatingBottomNavClearance(): Dp =
    if (LocalMainBottomNavVisible.current) {
        MainBottomNavOverlayHeight
    } else {
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    }
