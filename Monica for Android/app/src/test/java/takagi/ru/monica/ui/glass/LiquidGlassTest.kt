package takagi.ru.monica.ui.glass

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiquidGlassTest {

    @Test
    fun testLiquidGlassShaderSourceValidity() {
        val agsl = LiquidGlassShader.LIQUID_GLASS_AGSL
        assertNotNull(agsl)
        assertTrue("AGSL should declare uniform content shader", agsl.contains("uniform shader content;"))
        assertTrue("AGSL should declare uniform float2 size", agsl.contains("uniform float2 size;"))
        assertTrue("AGSL should declare uniform float progress", agsl.contains("uniform float progress;"))
        assertTrue("AGSL should declare main entrypoint", agsl.contains("half4 main(float2 fragCoord)"))
    }

    @Test
    fun testFrostedSheenShaderSourceValidity() {
        val agsl = LiquidGlassShader.FROSTED_SHEEN_AGSL
        assertNotNull(agsl)
        assertTrue("Sheen AGSL should declare content shader", agsl.contains("uniform shader content;"))
        assertTrue("Sheen AGSL should declare specularPower", agsl.contains("uniform float specularPower;"))
        assertTrue("Sheen AGSL should declare main entrypoint", agsl.contains("half4 main(float2 fragCoord)"))
    }

    @Test
    fun testGlassTintCreationInLightAndDarkTheme() {
        val lightColors = lightColorScheme(
            primary = Color(0xFF6750A4),
            surface = Color(0xFFFFFBFE),
            surfaceContainer = Color(0xFFF3EDF7)
        )
        val darkColors = darkColorScheme(
            primary = Color(0xFFD0BCFF),
            surface = Color(0xFF141218),
            surfaceContainer = Color(0xFF211F26)
        )

        val lightStandard = GlassTints.standard(colorScheme = lightColors, isDark = false)
        val darkStandard = GlassTints.standard(colorScheme = darkColors, isDark = true)

        assertNotNull(lightStandard.borderBrush)
        assertNotNull(darkStandard.borderBrush)
        assertEquals(1.dp, lightStandard.borderWidth)
        assertEquals(1.dp, darkStandard.borderWidth)
        assertTrue("Light standard container should be translucent", lightStandard.containerColor.alpha < 1.0f)
        assertTrue("Dark standard container should be translucent", darkStandard.containerColor.alpha < 1.0f)
    }

    @Test
    fun testFrostedCardTintsPreserveContrast() {
        val darkColors = darkColorScheme()
        val unselectedCard = GlassTints.frostedCard(isSelected = false, colorScheme = darkColors, isDark = true)
        val selectedCard = GlassTints.frostedCard(isSelected = true, colorScheme = darkColors, isDark = true)

        // WCAG Contrast safety: container alpha must be >= 0.80 for legibility
        assertTrue("Card opacity should be >= 0.80 for text contrast", unselectedCard.containerColor.alpha >= 0.80f)
        assertTrue("Selected card opacity should be >= 0.80", selectedCard.containerColor.alpha >= 0.80f)
    }

    @Test
    fun testCapsuleBottomBarTintCreation() {
        val darkColors = darkColorScheme()
        val lightColors = lightColorScheme()

        val darkCapsule = GlassTints.capsuleBottomBar(colorScheme = darkColors, isDark = true)
        val lightCapsule = GlassTints.capsuleBottomBar(colorScheme = lightColors, isDark = false)

        assertNotNull(darkCapsule.borderBrush)
        assertNotNull(lightCapsule.borderBrush)
        assertEquals(1.2.dp, darkCapsule.borderWidth)
        assertEquals(1.2.dp, lightCapsule.borderWidth)
        assertTrue("Dark capsule container should be translucent yet legible", darkCapsule.containerColor.alpha in 0.55f..0.75f)
        assertTrue("Light capsule container should be translucent yet legible", lightCapsule.containerColor.alpha in 0.55f..0.75f)
    }

    @Test
    fun testPrismAndLiquidMetalTints() {
        val darkColors = darkColorScheme()
        val prism = GlassTints.prism(colorScheme = darkColors)
        val liquidMetal = GlassTints.liquidMetal(accentColor = darkColors.primary)

        assertTrue("Prism refraction should be non-zero", prism.refractionAmount > 0f)
        assertTrue("Liquid metal refraction should be non-zero", liquidMetal.refractionAmount > 0f)
        assertTrue("Prism dispersion should simulate chromatic spread", prism.dispersionAmount > 0f)
    }

    @Test
    fun testPrismalSdfShadersSourceValidity() {
        val refraction = AGSL_RECT_REFRACTION
        assertNotNull(refraction)
        assertTrue(refraction.contains("prismalSdRoundRect"))
        assertTrue(refraction.contains("uniform float refractionAmount;"))
        assertTrue(refraction.contains("uniform float refractionHeight;"))

        val dispersion = AGSL_RECT_REFRACTION_DISPERSION
        assertNotNull(dispersion)
        assertTrue(dispersion.contains("uniform float chromaticAberration;"))
        assertTrue(dispersion.contains("dispersedCoord"))
        assertTrue(dispersion.contains("half4(red.r, base.g, violet.b, base.a)"))

        val specular = AGSL_DEFAULT_SPECULAR
        assertNotNull(specular)
        assertTrue(specular.contains("uniform float angle;"))
        assertTrue(specular.contains("uniform float falloff;"))
    }

    @Test
    fun testPrismalPipelineTiers() {
        assertTrue(PrismalGlass.isSupported())
        assertEquals(PrismalGlassPipeline.Liquid, PrismalGlass.devicePipeline)
        assertTrue(PrismalGlass.supportsRefraction)
        assertTrue(PrismalGlass.supportsBackdropBlur)
    }
}
