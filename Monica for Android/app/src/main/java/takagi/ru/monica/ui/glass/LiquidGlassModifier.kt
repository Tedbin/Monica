package takagi.ru.monica.ui.glass

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import takagi.ru.monica.ui.theme.LocalPowerSavePolicy

/**
 * Applies a true Liquid Glass surface styling on Android 13+ (API 33+) with graceful degradation.
 *
 * When a [backdrop] (or ambient [LocalGlassBackdrop]) is present:
 * - Samples the live backdrop content beneath this surface.
 * - Applies AGSL SDF lens refraction and subtle chromatic dispersion (API 33+).
 * - Applies hardware backdrop blur via RenderEffect (API 31+).
 * - Renders crisp specular edge reflections and tinting.
 *
 * When no backdrop is present or in battery saver mode:
 * - Gracefully falls back to frosted acrylic with specular borders and diagonal sheen.
 * Content inside remains 100% crisp, readable, and unblurred.
 */
@Composable
fun Modifier.liquidGlassSurface(
    shape: Shape,
    tint: GlassTint = GlassTints.standard(),
    animateSheen: Boolean = true,
    sheenDurationMillis: Int = 4500,
    backdrop: PrismalBackdrop? = null
): Modifier {
    val powerSavePolicy = LocalPowerSavePolicy.current
    val isPowerSave = powerSavePolicy.isPowerSaveMode

    if (isPowerSave) {
        return this
            .clip(shape)
            .background(tint.containerColor, shape)
            .border(tint.borderWidth, tint.borderBrush, shape)
    }

    val activeBackdrop = backdrop ?: LocalGlassBackdrop.current

    if (activeBackdrop != null && isRenderEffectSupported()) {
        val density = LocalDensity.current
        return this.drawPrismalGlass(
            backdrop = activeBackdrop,
            shape = { shape },
            effects = {
                applyPrismalGlassEffects(
                    density = density,
                    adaptiveLuminance = false,
                    luminance = 0.5f,
                    blurRadiusPx = with(density) { tint.blurRadiusDp.toPx() },
                    refractionHeightPx = with(density) { tint.refractionHeightDp.toPx() },
                    refractionAmountPx = with(density) { tint.refractionAmount.dp.toPx() },
                    chromaticAberration = (tint.dispersionAmount * 0.04f).coerceIn(0f, 0.12f),
                    useVibrancy = true
                )
            },
            specular = {
                PrismalSpecular(
                    width = tint.borderWidth / 2f,
                    blurRadius = tint.borderWidth / 4f,
                    alpha = (tint.specularHighlightColor.alpha * 0.8f).coerceIn(0f, 1f),
                    style = PrismalSpecularStyle.Default(
                        color = tint.specularHighlightColor,
                        falloff = tint.specularPower
                    )
                )
            },
            onDrawSurface = {
                drawRect(tint.containerColor.copy(alpha = tint.tintAlpha.coerceIn(0f, 1f)))
            }
        )
    }

    // Fallback: Semi-transparent container with specular border and light sheen
    val allowMotion = powerSavePolicy.allowContinuousDecorativeMotion && animateSheen
    val progress = if (allowMotion) {
        val infiniteTransition = rememberInfiniteTransition(label = "liquid_glass_sheen")
        val animatedProgress by infiniteTransition.animateFloat(
            initialValue = -0.4f,
            targetValue = 1.4f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = sheenDurationMillis, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "liquid_glass_progress"
        )
        animatedProgress
    } else {
        0.5f
    }

    return this
        .clip(shape)
        .background(tint.containerColor, shape)
        .drawBehind {
            if (allowMotion) {
                val sweepWidth = size.width * 0.45f
                val centerOffset = (size.width + size.height) * progress
                val sweepBrush = Brush.linearGradient(
                    colors = listOf(
                        Color.Transparent,
                        tint.specularHighlightColor.copy(alpha = 0.04f),
                        tint.specularHighlightColor.copy(alpha = 0.22f),
                        tint.specularHighlightColor.copy(alpha = 0.04f),
                        Color.Transparent
                    ),
                    start = Offset(centerOffset - sweepWidth, 0f),
                    end = Offset(centerOffset, size.height)
                )
                drawRect(sweepBrush)
            }
        }
        .border(tint.borderWidth, tint.borderBrush, shape)
}

/**
 * Lightweight Frosted Glass styling for items inside scrolling LazyColumns.
 */
@Composable
fun Modifier.frostedGlassCard(
    shape: Shape,
    tint: GlassTint = GlassTints.frostedCard(),
    borderWidth: Dp = tint.borderWidth,
    borderBrush: Brush = tint.borderBrush
): Modifier {
    val powerSavePolicy = LocalPowerSavePolicy.current
    val isPowerSave = powerSavePolicy.isPowerSaveMode

    if (isPowerSave) {
        return this
            .clip(shape)
            .background(tint.containerColor, shape)
            .border(borderWidth, borderBrush, shape)
    }

    return this
        .clip(shape)
        .background(tint.containerColor, shape)
        .drawBehind {
            val glintBrush = Brush.radialGradient(
                colors = listOf(
                    tint.specularHighlightColor.copy(alpha = 0.08f),
                    Color.Transparent
                ),
                center = Offset(0f, 0f),
                radius = size.width * 0.6f
            )
            drawRect(glintBrush)
        }
        .border(borderWidth, borderBrush, shape)
}

/**
 * Adds an optical specular border that catches light at the top-left edge.
 */
fun Modifier.liquidSpecularBorder(
    shape: Shape,
    borderWidth: Dp = 1.dp,
    borderBrush: Brush = Brush.verticalGradient(
        listOf(Color.White.copy(alpha = 0.5f), Color.White.copy(alpha = 0.1f))
    )
): Modifier = this.border(borderWidth, borderBrush, shape)
