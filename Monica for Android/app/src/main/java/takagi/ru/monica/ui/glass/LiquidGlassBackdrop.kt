package takagi.ru.monica.ui.glass

import androidx.compose.foundation.Canvas
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.max

/**
 * Full-screen backdrop sampled by Prismal glass surfaces.
 *
 * A flat theme background leaves blur and refraction with nothing to display, so this
 * layer paints a theme-derived aurora: a three-stop gradient plus large low-saturation
 * color blobs. It stays static (no animation); the point is to give the glass real
 * color variation to refract, not to decorate the page.
 */
@Composable
fun LiquidGlassBackdrop(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Canvas(modifier) {
        drawLiquidGlassBackdrop(scheme)
    }
}

/**
 * Draws the ambient aurora backdrop shared by the root layer and the content glass layer.
 */
internal fun DrawScope.drawLiquidGlassBackdrop(
    scheme: ColorScheme,
    isDark: Boolean = scheme.background.luminance() < 0.5f
) {
    val pureBlack = scheme.background.red == 0f &&
        scheme.background.green == 0f &&
        scheme.background.blue == 0f

    val baseColors = when {
        pureBlack -> listOf(scheme.background, scheme.background, scheme.background)
        isDark -> listOf(
            scheme.background,
            scheme.surfaceContainerLow,
            scheme.surfaceContainer,
        )
        else -> listOf(
            scheme.background,
            lerp(scheme.background, scheme.primaryContainer, 0.85f),
            lerp(scheme.background, scheme.tertiaryContainer, 0.70f),
        )
    }
    drawRect(
        brush = Brush.linearGradient(
            colors = baseColors,
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        )
    )

    val maxDimension = max(size.width, size.height)
    if (maxDimension <= 0f) return

    if (pureBlack) {
        val glow = lerp(Color.Black, scheme.primary, 0.40f)
        val tertiaryGlow = lerp(Color.Black, scheme.tertiary, 0.40f)
        drawBlob(glow, 0.09f, Offset(size.width * 0.06f, size.height * 0.12f), maxDimension * 0.42f)
        drawBlob(tertiaryGlow, 0.07f, Offset(size.width * 0.96f, size.height * 0.26f), maxDimension * 0.36f)
        drawBlob(glow, 0.06f, Offset(size.width * 0.88f, size.height * 0.88f), maxDimension * 0.44f)
        return
    }

    val primary = lerp(scheme.primary, scheme.background, 0.30f)
    val secondary = lerp(scheme.secondary, scheme.background, 0.30f)
    val tertiary = lerp(scheme.tertiary, scheme.background, 0.30f)

    val primaryAlpha = if (isDark) 0.16f else 0.30f
    val tertiaryAlpha = if (isDark) 0.13f else 0.26f
    val secondaryAlpha = if (isDark) 0.10f else 0.22f
    val cornerAlpha = if (isDark) 0.08f else 0.16f
    val centerAlpha = if (isDark) 0.06f else 0.10f

    drawBlob(primary, primaryAlpha, Offset(size.width * 0.06f, size.height * 0.12f), maxDimension * 0.42f)
    drawBlob(tertiary, tertiaryAlpha, Offset(size.width * 0.98f, size.height * 0.25f), maxDimension * 0.36f)
    drawBlob(secondary, secondaryAlpha, Offset(size.width * 0.90f, size.height * 0.86f), maxDimension * 0.45f)
    drawBlob(primary, cornerAlpha, Offset(size.width * 0.02f, size.height * 0.92f), maxDimension * 0.32f)
    drawBlob(tertiary, centerAlpha, Offset(size.width * 0.45f, size.height * 0.52f), maxDimension * 0.50f)
}

private fun DrawScope.drawBlob(
    color: Color,
    alpha: Float,
    center: Offset,
    radius: Float,
) {
    if (alpha <= 0f || radius <= 0f) return
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(color.copy(alpha = alpha), Color.Transparent),
            center = center,
            radius = radius,
        ),
        radius = radius,
        center = center,
    )
}
