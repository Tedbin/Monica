package takagi.ru.monica.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import takagi.ru.monica.ui.glass.GlassTints
import takagi.ru.monica.ui.glass.LocalGlassBackdrop
import takagi.ru.monica.ui.glass.LocalGlassContentBackdrop
import takagi.ru.monica.ui.glass.liquidGlassSurface
import takagi.ru.monica.ui.theme.LocalPowerSavePolicy

@Composable
fun GlassFloatingActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    content: @Composable () -> Unit
) {
    val isPowerSave = LocalPowerSavePolicy.current.isPowerSaveMode
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier.then(
            if (isPowerSave) {
                Modifier
            } else {
                Modifier.liquidGlassSurface(
                    shape = shape,
                    tint = GlassTints.floatingAction(),
                    animateSheen = false,
                    backdrop = LocalGlassContentBackdrop.current ?: LocalGlassBackdrop.current
                )
            }
        ),
        shape = shape,
        containerColor = if (isPowerSave) containerColor else Color.Transparent,
        contentColor = if (isPowerSave) contentColor else MaterialTheme.colorScheme.primary,
        elevation = FloatingActionButtonDefaults.elevation(
            defaultElevation = if (isPowerSave) 6.dp else 0.dp,
            pressedElevation = if (isPowerSave) 8.dp else 2.dp,
            focusedElevation = if (isPowerSave) 6.dp else 0.dp,
            hoveredElevation = if (isPowerSave) 8.dp else 2.dp
        ),
        content = content
    )
}
