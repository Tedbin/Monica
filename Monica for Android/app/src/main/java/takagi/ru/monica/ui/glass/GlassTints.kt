package takagi.ru.monica.ui.glass

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import takagi.ru.monica.ui.theme.LocalIsDarkTheme

/**
 * Visual styling configuration for Liquid Glass surfaces.
 */
@Immutable
data class GlassTint(
    val containerColor: Color,
    val specularHighlightColor: Color,
    val borderBrush: Brush,
    val borderWidth: Dp = 1.dp,
    val blurRadiusDp: Dp = 16.dp,
    val refractionHeightDp: Dp = 16.dp,
    val refractionAmount: Float = 5.0f,
    val dispersionAmount: Float = 1.5f,
    val specularPower: Float = 0.35f,
    val tintAlpha: Float = PrismalDefaultTintAlpha,
)

object GlassTints {

    @Composable
    fun standard(): GlassTint = standard(MaterialTheme.colorScheme, LocalIsDarkTheme.current)

    @Composable
    fun capsuleBottomBar(): GlassTint =
        capsuleBottomBar(MaterialTheme.colorScheme, LocalIsDarkTheme.current)

    @Composable
    fun chrome(): GlassTint = chrome(MaterialTheme.colorScheme, LocalIsDarkTheme.current)

    /**
     * Neutral glass used by navigation chrome (top action pill, bottom navigation).
     * A restrained primary accent keeps every floating bar in the same visual family
     * instead of tinting each one with a different container role.
     */
    fun chrome(
        colorScheme: ColorScheme,
        isDark: Boolean = colorScheme.surface.luminance() < 0.5f
    ): GlassTint {
        val baseContainer = if (isDark) {
            colorScheme.surfaceContainerHigh.copy(alpha = 0.64f)
        } else {
            colorScheme.surfaceContainerLowest.copy(alpha = 0.58f)
        }

        val topSpecular = Color.White.copy(alpha = if (isDark) 0.34f else 0.82f)
        val accent = colorScheme.primary.copy(alpha = if (isDark) 0.22f else 0.26f)
        val bottomShadow = Color.Black.copy(alpha = if (isDark) 0.22f else 0.10f)

        val borderBrush = Brush.verticalGradient(
            0.0f to topSpecular,
            0.42f to accent,
            1.0f to bottomShadow
        )

        return GlassTint(
            containerColor = baseContainer,
            specularHighlightColor = topSpecular,
            borderBrush = borderBrush,
            borderWidth = 1.dp,
            blurRadiusDp = 8.dp,
            refractionHeightDp = 16.dp,
            refractionAmount = 24f,
            dispersionAmount = 0.5f,
            specularPower = 1.6f,
            tintAlpha = 0.20f
        )
    }

    @Composable
    fun floatingAction(): GlassTint = floatingAction(MaterialTheme.colorScheme, LocalIsDarkTheme.current)

    /** Neutral glass for FABs and floating detail action strips. */
    fun floatingAction(
        colorScheme: ColorScheme,
        isDark: Boolean = colorScheme.surface.luminance() < 0.5f
    ): GlassTint {
        val baseContainer = if (isDark) {
            colorScheme.surfaceContainerHigh.copy(alpha = 0.68f)
        } else {
            colorScheme.surfaceContainerLowest.copy(alpha = 0.60f)
        }
        val topSpecular = Color.White.copy(alpha = if (isDark) 0.36f else 0.88f)
        val accent = colorScheme.primary.copy(alpha = if (isDark) 0.28f else 0.32f)
        val borderBrush = Brush.verticalGradient(
            0.0f to topSpecular,
            0.55f to accent,
            1.0f to Color.Black.copy(alpha = if (isDark) 0.18f else 0.06f)
        )

        return GlassTint(
            containerColor = baseContainer,
            specularHighlightColor = topSpecular,
            borderBrush = borderBrush,
            borderWidth = 1.1.dp,
            blurRadiusDp = 8.dp,
            refractionHeightDp = 16.dp,
            refractionAmount = 28f,
            dispersionAmount = 0.5f,
            specularPower = 1.6f,
            tintAlpha = 0.22f
        )
    }

    /**
     * Floating Capsule Glass tint optimized for floating bottom navigation bars.
     * High legibility, subtle specular glint, and comfortable translucent elevation.
     */
    fun capsuleBottomBar(
        colorScheme: ColorScheme,
        isDark: Boolean = colorScheme.surface.luminance() < 0.5f
    ): GlassTint {
        val baseContainer = if (isDark) {
            colorScheme.surfaceContainerHigh.copy(alpha = 0.64f)
        } else {
            colorScheme.surfaceContainerLowest.copy(alpha = 0.58f)
        }

        val topSpecular = if (isDark) {
            Color.White.copy(alpha = 0.44f)
        } else {
            Color.White.copy(alpha = 0.92f)
        }

        val bottomShadow = if (isDark) {
            Color.Black.copy(alpha = 0.25f)
        } else {
            Color.Black.copy(alpha = 0.08f)
        }

        val borderBrush = Brush.verticalGradient(
            0.0f to topSpecular,
            0.5f to topSpecular.copy(alpha = topSpecular.alpha * 0.4f),
            1.0f to bottomShadow
        )

        return GlassTint(
            containerColor = baseContainer,
            specularHighlightColor = topSpecular,
            borderBrush = borderBrush,
            borderWidth = 1.2.dp,
            blurRadiusDp = 8.dp,
            refractionHeightDp = 16.dp,
            refractionAmount = 24f,
            dispersionAmount = 0.5f,
            specularPower = 1.6f,
            tintAlpha = 0.20f
        )
    }

    /**
     * Standard Frosted Glass tint adaptive to color scheme.
     * High legibility, ideal for TopBars, BottomBars, and Sheets.
     */
    fun standard(
        colorScheme: ColorScheme,
        isDark: Boolean = colorScheme.surface.luminance() < 0.5f
    ): GlassTint {
        val baseContainer = if (isDark) {
            colorScheme.surfaceContainer.copy(alpha = 0.74f)
        } else {
            colorScheme.surfaceContainerLowest.copy(alpha = 0.82f)
        }

        val topSpecular = if (isDark) {
            Color.White.copy(alpha = 0.38f)
        } else {
            Color.White.copy(alpha = 0.85f)
        }

        val bottomShadow = if (isDark) {
            Color.Black.copy(alpha = 0.20f)
        } else {
            Color.Black.copy(alpha = 0.06f)
        }

        val borderBrush = Brush.verticalGradient(
            0.0f to topSpecular,
            0.5f to topSpecular.copy(alpha = topSpecular.alpha * 0.3f),
            1.0f to bottomShadow
        )

        return GlassTint(
            containerColor = baseContainer,
            specularHighlightColor = topSpecular,
            borderBrush = borderBrush,
            borderWidth = 1.dp,
            blurRadiusDp = 10.dp,
            refractionAmount = 12f,
            dispersionAmount = 0.5f,
            specularPower = 1.6f,
            tintAlpha = PrismalDefaultTintAlpha
        )
    }

    @Composable
    fun prism(): GlassTint = prism(MaterialTheme.colorScheme, LocalIsDarkTheme.current)

    /**
     * Prism Liquid Glass tint with iridescent specular flares.
     * Ideal for floating Action Pills, FABs, and selection bars.
     */
    fun prism(
        colorScheme: ColorScheme,
        isDark: Boolean = colorScheme.surface.luminance() < 0.5f
    ): GlassTint {
        val baseContainer = if (isDark) {
            colorScheme.surfaceContainerHigh.copy(alpha = 0.68f)
        } else {
            colorScheme.surfaceContainerHighest.copy(alpha = 0.72f)
        }

        val primaryGlow = colorScheme.primary.copy(alpha = if (isDark) 0.40f else 0.50f)
        val secondaryGlow = colorScheme.tertiary.copy(alpha = if (isDark) 0.30f else 0.35f)

        val borderBrush = Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = if (isDark) 0.50f else 0.75f),
                primaryGlow,
                secondaryGlow,
                Color.White.copy(alpha = if (isDark) 0.15f else 0.30f)
            )
        )

        return GlassTint(
            containerColor = baseContainer,
            specularHighlightColor = Color.White.copy(alpha = 0.50f),
            borderBrush = borderBrush,
            borderWidth = 1.2.dp,
            blurRadiusDp = 10.dp,
            refractionAmount = 14f,
            dispersionAmount = 0.7f,
            specularPower = 1.6f,
            tintAlpha = 0.26f
        )
    }

    @Composable
    fun liquidMetal(): GlassTint = liquidMetal(MaterialTheme.colorScheme.primary)

    /**
     * Liquid Metallic Glass tint tailored for physical card wallets (Bank cards, IDs).
     */
    fun liquidMetal(
        accentColor: Color,
        isDark: Boolean = true
    ): GlassTint {
        val borderBrush = Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.70f),
                accentColor.copy(alpha = 0.50f),
                Color.White.copy(alpha = 0.20f),
                Color.Black.copy(alpha = 0.40f)
            )
        )

        return GlassTint(
            containerColor = Color.Black.copy(alpha = 0.25f),
            specularHighlightColor = Color.White.copy(alpha = 0.60f),
            borderBrush = borderBrush,
            borderWidth = 1.5.dp,
            blurRadiusDp = 12.dp,
            refractionAmount = 14f,
            dispersionAmount = 0.8f,
            specularPower = 1.6f,
            tintAlpha = 0.20f
        )
    }

    @Composable
    fun frostedCard(isSelected: Boolean = false): GlassTint =
        frostedCard(isSelected, MaterialTheme.colorScheme, LocalIsDarkTheme.current)

    /**
     * Frosted Card tint optimized for high WCAG contrast in item lists.
     */
    fun frostedCard(
        isSelected: Boolean = false,
        colorScheme: ColorScheme,
        isDark: Boolean = colorScheme.surface.luminance() < 0.5f
    ): GlassTint {
        val container = when {
            isSelected -> colorScheme.primaryContainer.copy(alpha = if (isDark) 0.88f else 0.94f)
            isDark -> colorScheme.surfaceContainer.copy(alpha = 0.84f)
            else -> colorScheme.surfaceContainerLowest.copy(alpha = 0.93f)
        }

        val border = if (isSelected) {
            Brush.linearGradient(
                listOf(
                    colorScheme.primary.copy(alpha = 0.8f),
                    colorScheme.primary.copy(alpha = 0.3f)
                )
            )
        } else {
            val topGlint = if (isDark) Color.White.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.78f)
            val bottomFade = if (isDark) Color.Black.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.07f)
            Brush.verticalGradient(0.0f to topGlint, 0.45f to topGlint.copy(alpha = topGlint.alpha * 0.35f), 1.0f to bottomFade)
        }

        return GlassTint(
            containerColor = container,
            specularHighlightColor = if (isDark) Color.White.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.45f),
            borderBrush = border,
            borderWidth = 1.dp,
            blurRadiusDp = 12.dp,
            refractionHeightDp = 8.dp,
            refractionAmount = 10f,
            dispersionAmount = 0.3f,
            specularPower = 1.6f,
            tintAlpha = 0.26f
        )
    }
}
