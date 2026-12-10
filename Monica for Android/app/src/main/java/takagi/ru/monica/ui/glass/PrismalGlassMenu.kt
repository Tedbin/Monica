package takagi.ru.monica.ui.glass

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import takagi.ru.monica.ui.theme.LocalIsDarkTheme
import kotlin.math.roundToInt

/**
 * Glass popup menu anchored to a window-space [anchorBounds].
 *
 * The menu is hosted in a full-screen dialog so the window coordinate space matches the
 * app window; that keeps [backdrop] sampling aligned when the source layer lives in the
 * main window. Falls back to a plain translucent surface when no backdrop or no hardware
 * render effect is available.
 */
@Composable
fun PrismalGlassMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    anchorBounds: Rect,
    backdrop: PrismalBackdrop?,
    modifier: Modifier = Modifier,
    width: Dp? = null,
    minWidth: Dp = 220.dp,
    maxWidth: Dp = 280.dp,
    cornerRadius: Dp = 22.dp,
    surfaceColor: Color = Color.Unspecified,
    scrimColor: Color = Color.Black.copy(alpha = 0.12f),
    content: @Composable ColumnScope.() -> Unit
) {
    if (!expanded) return

    val density = LocalDensity.current
    val isDark = LocalIsDarkTheme.current
    val resolvedSurfaceColor = when {
        surfaceColor.isSpecified -> surfaceColor
        isDark -> Color(0xFF1C1C1E).copy(alpha = 0.82f)
        else -> Color.White.copy(alpha = 0.58f)
    }
    val shape: Shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }

    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { appeared = true }
    val alpha by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = tween(durationMillis = 140),
        label = "prismalGlassMenuAlpha"
    )

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        )
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val screenWidthPx = constraints.maxWidth.toFloat()
            val screenHeightPx = constraints.maxHeight.toFloat()
            val marginPx = with(density) { 16.dp.toPx() }
            val gapPx = with(density) { 6.dp.toPx() }
            val menuWidthPx = with(density) {
                width?.toPx() ?: anchorBounds.width.coerceIn(minWidth.toPx(), maxWidth.toPx())
            }.coerceAtMost(screenWidthPx - marginPx * 2f)

            var contentHeightPx by remember { mutableIntStateOf(0) }
            val menuHeightPx = contentHeightPx.toFloat()
                .coerceAtMost(screenHeightPx - marginPx * 2f)

            val x = (anchorBounds.right - menuWidthPx)
                .coerceIn(marginPx, (screenWidthPx - menuWidthPx - marginPx).coerceAtLeast(marginPx))
            val opensAbove = anchorBounds.bottom + gapPx + menuHeightPx > screenHeightPx - marginPx
            val y = (if (opensAbove) anchorBounds.top - menuHeightPx - gapPx else anchorBounds.bottom + gapPx)
                .coerceAtLeast(marginPx)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimColor.copy(alpha = scrimColor.alpha * alpha))
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        onClick = onDismissRequest,
                    )
            )

            val glassModifier =
                if (backdrop != null && isRenderEffectSupported()) {
                    Modifier.drawPrismalGlass(
                        backdrop = backdrop,
                        shape = { shape },
                        effects = {
                            applyPrismalGlassEffects(
                                density = density,
                                adaptiveLuminance = false,
                                luminance = 0.3f,
                                blurRadiusPx = with(density) { 12.dp.toPx() },
                                refractionHeightPx = with(density) { 16.dp.toPx() },
                                refractionAmountPx = with(density) { 32.dp.toPx() },
                                useVibrancy = true,
                            )
                        },
                        specular = { PrismalSpecular.Default },
                        depthShadow = { PrismalDepthShadow.Default },
                        onDrawSurface = { drawRect(resolvedSurfaceColor) },
                    )
                } else {
                    Modifier
                        .background(resolvedSurfaceColor, shape)
                        .border(1.dp, Color.White.copy(alpha = 0.24f), shape)
                }

            Box(
                modifier = modifier
                    .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                    .width(with(density) { menuWidthPx.toDp() })
                    .graphicsLayer { this.alpha = alpha }
                    .pointerInput(Unit) { detectTapGestures { } }
                    .then(glassModifier)
                    .onSizeChanged { contentHeightPx = it.height }
            ) {
                Column(
                    modifier = Modifier
                        .width(with(density) { menuWidthPx.toDp() })
                        .heightIn(max = with(density) { (screenHeightPx - marginPx * 2f).toDp() })
                        .verticalScroll(rememberScrollState())
                ) {
                    content()
                }
            }
        }
    }
}
