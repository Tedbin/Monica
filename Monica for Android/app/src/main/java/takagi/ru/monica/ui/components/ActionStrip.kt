package takagi.ru.monica.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import takagi.ru.monica.ui.glass.GlassTints
import takagi.ru.monica.ui.glass.liquidGlassSurface
import takagi.ru.monica.ui.haptic.hapticClick
import takagi.ru.monica.ui.theme.LocalPowerSavePolicy

data class ActionStripItem(
    val icon: ImageVector,
    val contentDescription: String,
    val onClick: () -> Unit,
    val tint: Color? = null,
    val testTag: String? = null,
    val enabled: Boolean = true
)

@Composable
fun ActionStrip(
    actions: List<ActionStripItem>,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor: Color = MaterialTheme.colorScheme.onSurface
) {
    val isPowerSave = LocalPowerSavePolicy.current.isPowerSaveMode
    Surface(
        modifier = modifier
            .height(56.dp)
            .then(
                if (isPowerSave) {
                    Modifier
                } else {
                    Modifier.liquidGlassSurface(
                        shape = CircleShape,
                        tint = GlassTints.floatingAction(),
                        animateSheen = false
                    )
                }
            ),
        shape = CircleShape,
        color = if (isPowerSave) containerColor else Color.Transparent,
        contentColor = if (isPowerSave) contentColor else MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (isPowerSave) 6.dp else 0.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            actions.forEach { action ->
                IconButton(
                    onClick = hapticClick(action.onClick),
                    enabled = action.enabled,
                    modifier = if (action.testTag != null) Modifier.testTag(action.testTag) else Modifier,
                ) {
                    Icon(
                        imageVector = action.icon,
                        contentDescription = action.contentDescription,
                        tint = action.tint ?: LocalContentColor.current
                    )
                }
            }
        }
    }
}
