package takagi.ru.monica.ui.glass

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceAtMost
import androidx.compose.ui.util.lerp
import takagi.ru.monica.ui.theme.LocalPowerSavePolicy
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh

private val DefaultCapsuleShape: () -> Shape = { CircleShape }

/**
 * General-purpose glass container with optional click handling and tint overlay.
 */
@Composable
fun PrismalGlassSurface(
    modifier: Modifier = Modifier,
    backdrop: PrismalBackdrop = LocalGlassBackdrop.current ?: emptyGlassSource(),
    shape: () -> Shape = DefaultCapsuleShape,
    onClick: (() -> Unit)? = null,
    adaptiveLuminance: Boolean = false,
    luminance: () -> Float = { 0.5f },
    blurRadius: Dp = 10.dp,
    tint: Color = Color.Unspecified,
    tintAlpha: Float = PrismalDefaultTintAlpha,
    surfaceColor: Color = Color.Unspecified,
    refractionHeightPx: Float = with(LocalDensity.current) { 12.dp.toPx() },
    refractionAmountPx: Float = with(LocalDensity.current) { 12.dp.toPx() },
    depthEffect: Boolean = false,
    chromaticAberration: Float = 0.03f,
    adaptiveTuning: PrismalAdaptiveTuning = PrismalAdaptiveTuning.Standard,
    content: @Composable BoxScope.() -> Unit = {}
) {
    val isPowerSave = LocalPowerSavePolicy.current.isPowerSaveMode
    if (isPowerSave) {
        val resolvedShape = shape()
        Box(
            modifier = modifier
                .clickable(enabled = onClick != null, role = Role.Button, onClick = { onClick?.invoke() })
                .liquidGlassSurface(shape = resolvedShape, tint = GlassTints.standard()),
            content = content
        )
        return
    }

    val density = LocalDensity.current
    val pressLiftPx = with(density) { 4.dp.toPx() }
    val animationScope = rememberCoroutineScope()
    val interactivePrismalSpecular = remember(onClick, animationScope) {
        if (onClick != null) PrismalPressRipple(animationScope = animationScope) else null
    }

    Box(
        modifier = modifier
            .drawPrismalGlass(
                backdrop = backdrop,
                shape = shape,
                effects = {
                    applyPrismalGlassEffects(
                        density = density,
                        adaptiveLuminance = adaptiveLuminance,
                        luminance = luminance(),
                        blurRadiusPx = with(density) { blurRadius.toPx() },
                        refractionHeightPx = refractionHeightPx,
                        refractionAmountPx = refractionAmountPx,
                        depthEffect = depthEffect,
                        chromaticAberration = chromaticAberration,
                        useVibrancy = !adaptiveLuminance,
                        adaptiveTuning = adaptiveTuning,
                    )
                },
                layerBlock = if (interactivePrismalSpecular != null) {
                    {
                        val width = size.width
                        val height = size.height
                        val progress = interactivePrismalSpecular.pressProgress
                        val scale = lerp(1f, 1f + pressLiftPx / size.height, progress)

                        val maxOffset = size.minDimension
                        val initialDerivative = 0.05f
                        val offset = interactivePrismalSpecular.offset
                        translationX = maxOffset * tanh(initialDerivative * offset.x / maxOffset)
                        translationY = maxOffset * tanh(initialDerivative * offset.y / maxOffset)

                        val maxDragScale = pressLiftPx / size.height
                        val offsetAngle = atan2(offset.y, offset.x)
                        scaleX = scale + maxDragScale * abs(cos(offsetAngle) * offset.x / size.maxDimension) * (width / height).fastCoerceAtMost(1f)
                        scaleY = scale + maxDragScale * abs(sin(offsetAngle) * offset.y / size.maxDimension) * (height / width).fastCoerceAtMost(1f)
                    }
                } else {
                    null
                },
                onDrawSurface = {
                    drawPrismalGlassTint(tint, tintAlpha)
                    if (surfaceColor.isSpecified) {
                        drawRect(surfaceColor)
                    }
                }
            )
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                        onClick = onClick
                    )
                } else {
                    Modifier
                }
            )
            .then(
                if (interactivePrismalSpecular != null) {
                    Modifier
                        .then(interactivePrismalSpecular.modifier)
                        .then(interactivePrismalSpecular.gestureModifier)
                } else {
                    Modifier
                }
            ),
        content = content
    )
}

/**
 * Capsule-shaped glass button with press ripple, scale feedback, and optional tint.
 */
@Composable
fun PrismalGlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: PrismalBackdrop = LocalGlassBackdrop.current ?: emptyGlassSource(),
    shape: () -> Shape = DefaultCapsuleShape,
    tint: Color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    content: @Composable RowScope.() -> Unit
) {
    PrismalGlassSurface(
        onClick = onClick,
        backdrop = backdrop,
        shape = shape,
        tint = tint,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(contentPadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

/**
 * Floating glass pill for TopBars and Bottom Navigation bars.
 */
@Composable
fun PrismalGlassPill(
    modifier: Modifier = Modifier,
    backdrop: PrismalBackdrop = LocalGlassBackdrop.current ?: emptyGlassSource(),
    shape: Shape = CircleShape,
    tint: Color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.70f),
    content: @Composable BoxScope.() -> Unit
) {
    PrismalGlassSurface(
        modifier = modifier,
        backdrop = backdrop,
        shape = { shape },
        tint = tint,
        tintAlpha = 0.22f,
        blurRadius = 16.dp,
        content = content
    )
}
