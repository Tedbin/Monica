package takagi.ru.monica.ui.glass

import android.graphics.RenderEffect.createChainEffect
import android.graphics.RenderEffect.createColorFilterEffect
import android.graphics.RenderEffect.createRuntimeShaderEffect
import android.os.Build
import androidx.annotation.FloatRange
import androidx.annotation.RequiresApi
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ColorMatrixColorFilter
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceAtLeast
import androidx.compose.ui.util.fastCoerceAtMost
import androidx.compose.ui.util.lerp
import org.intellij.lang.annotations.Language
import kotlin.math.max
import kotlin.math.sign

/**
 * Receiver scope for building a chained [RenderEffect] pipeline.
 */
sealed interface PrismalGlassEffectProvider : Density, PrismalShaderCache {

    val size: Size

    val layoutDirection: LayoutDirection

    val shape: Shape

    var padding: Float

    var renderEffect: RenderEffect?

    var legacyFrostStrength: Float
}

internal abstract class PrismalGlassEffectScopeImpl : PrismalGlassEffectProvider, PrismalShaderCache {

    override var density: Float = 1f
    override var fontScale: Float = 1f
    override var size: Size = Size.Unspecified
    override var layoutDirection: LayoutDirection = LayoutDirection.Ltr
    override var padding: Float = 0f
    override var renderEffect: RenderEffect? = null
    override var legacyFrostStrength: Float = 0f

    var backdropScale: Float = 1f
    var hasBlur: Boolean = false
    var requiresFullResolution: Boolean = false

    private val agslShaders = PrismalShaderCacheImpl()

    override fun obtainAGSLShader(key: String, string: String): PrismalShader =
        agslShaders.obtainAGSLShader(key, string)

    fun apply(block: PrismalGlassEffectProvider.() -> Unit) {
        reset()
        block()
    }

    fun reset() {
        padding = 0f
        renderEffect = null
        legacyFrostStrength = 0f
        hasBlur = false
        requiresFullResolution = false
        agslShaders.clear()
    }
}

/**
 * Applies a Gaussian blur to the backdrop sample.
 */
fun PrismalGlassEffectProvider.prismalBlur(
    @FloatRange(from = 0.0) radius: Float,
    edgeTreatment: TileMode = TileMode.Clamp
) {
    if (!isRenderEffectSupported()) {
        if (radius > 0f) {
            legacyFrostStrength = max(
                legacyFrostStrength,
                (radius / 24f).coerceIn(0f, 1f) * 0.42f
            )
        }
        return
    }
    if (radius <= 0f) return

    if (edgeTreatment != TileMode.Clamp || renderEffect != null) {
        if (radius > padding) padding = radius
    }

    val impl = this as? PrismalGlassEffectScopeImpl
    impl?.hasBlur = true
    val layerRadius = radius * (impl?.backdropScale ?: 1f)
    renderEffect = BlurEffect(renderEffect, layerRadius, layerRadius, edgeTreatment)
}

/**
 * Chains a pre-built [RenderEffect] onto the current backdrop pipeline.
 */
fun PrismalGlassEffectProvider.effect(effect: RenderEffect) {
    if (!isRenderEffectSupported()) return
    (this as? PrismalGlassEffectScopeImpl)?.requiresFullResolution = true

    renderEffect = renderEffect.chain(effect)
}

/**
 * Applies a custom AGSL runtime render effect.
 */
fun PrismalGlassEffectProvider.prismalAGSLShaderEffect(
    key: String,
    @Language("AGSL") shaderString: String,
    uniformShaderName: String = "content",
    block: PrismalShader.() -> Unit = {}
) {
    if (!isAGSLShaderSupported()) return
    (this as? PrismalGlassEffectScopeImpl)?.requiresFullResolution = true

    val effect = PrismalShaderEffect(
        runtimeShader = obtainAGSLShader(key, shaderString).apply(block),
        uniformShaderName = uniformShaderName
    )
    renderEffect = renderEffect.chain(effect)
}

/**
 * Rounded-rectangle lens refraction applied to the backdrop sample.
 */
fun PrismalGlassEffectProvider.prismalLens(
    @FloatRange(from = 0.0) refractionHeight: Float,
    @FloatRange(from = 0.0) refractionAmount: Float,
    depthEffect: Boolean = false,
    @FloatRange(from = 0.0, to = 1.0) chromaticAberration: Float = 0f
) {
    if (!isAGSLShaderSupported()) return
    if (refractionHeight <= 0f || refractionAmount <= 0f) return
    if (!size.isSpecified) return

    if (padding > 0f) {
        padding = (padding - refractionHeight).fastCoerceAtLeast(0f)
    }

    val cornerRadii = cornerRadii ?: return
    val useDispersion = chromaticAberration > 0f
    val shader = if (!useDispersion) {
        obtainAGSLShader("Refraction", AGSL_RECT_REFRACTION)
    } else {
        obtainAGSLShader("RefractionWithDispersion", AGSL_RECT_REFRACTION_DISPERSION)
    }
    shader.apply {
        setFloatUniform("size", size.width, size.height)
        setFloatUniform("offset", -padding, -padding)
        setFloatUniform("cornerRadii", cornerRadii)
        setFloatUniform("refractionHeight", refractionHeight)
        setFloatUniform("refractionAmount", -refractionAmount)
        setFloatUniform("depthEffect", if (depthEffect) 1f else 0f)
        if (useDispersion) {
            setFloatUniform("chromaticAberration", chromaticAberration)
        }
    }
    val effect = PrismalShaderEffect(shader, "content")
    effect(effect)
}

private val PrismalGlassEffectProvider.cornerRadii: FloatArray?
    get() {
        if (!size.isSpecified) return null
        return when (val s = shape) {
            is AbsoluteRoundedCornerShape -> {
                val maxRadius = size.minDimension / 2f
                val topLeft = s.topStart.toPx(size, this)
                val topRight = s.topEnd.toPx(size, this)
                val bottomRight = s.bottomEnd.toPx(size, this)
                val bottomLeft = s.bottomStart.toPx(size, this)
                floatArrayOf(
                    topLeft.fastCoerceAtMost(maxRadius),
                    topRight.fastCoerceAtMost(maxRadius),
                    bottomRight.fastCoerceAtMost(maxRadius),
                    bottomLeft.fastCoerceAtMost(maxRadius)
                )
            }
            is CornerBasedShape -> {
                val maxRadius = size.minDimension / 2f
                val isLtr = layoutDirection == LayoutDirection.Ltr
                val topLeft = if (isLtr) s.topStart.toPx(size, this) else s.topEnd.toPx(size, this)
                val topRight = if (isLtr) s.topEnd.toPx(size, this) else s.topStart.toPx(size, this)
                val bottomRight = if (isLtr) s.bottomEnd.toPx(size, this) else s.bottomStart.toPx(size, this)
                val bottomLeft = if (isLtr) s.bottomStart.toPx(size, this) else s.bottomEnd.toPx(size, this)
                floatArrayOf(
                    topLeft.fastCoerceAtMost(maxRadius),
                    topRight.fastCoerceAtMost(maxRadius),
                    bottomRight.fastCoerceAtMost(maxRadius),
                    bottomLeft.fastCoerceAtMost(maxRadius)
                )
            }
            else -> {
                val maxRadius = size.minDimension / 2f
                floatArrayOf(maxRadius, maxRadius, maxRadius, maxRadius)
            }
        }
    }

fun PrismalGlassEffectProvider.colorFilter(colorFilter: ColorFilter) {
    if (!isRenderEffectSupported()) return
    renderEffect = ColorFilterEffect(renderEffect, colorFilter)
}

fun PrismalGlassEffectProvider.colorControls(
    brightness: Float = 0f,
    contrast: Float = 1f,
    saturation: Float = 1f
) {
    if (brightness == 0f && contrast == 1f && saturation == 1f) return
    colorFilter(colorControlsColorFilter(brightness, contrast, saturation))
}

private val VibrantColorFilter = colorControlsColorFilter(saturation = 1.5f)

fun PrismalGlassEffectProvider.vibrancy() {
    colorFilter(VibrantColorFilter)
}

private fun colorControlsColorFilter(
    brightness: Float = 0f,
    contrast: Float = 1f,
    saturation: Float = 1f
): ColorFilter {
    val invSat = 1f - saturation
    val r = 0.213f * invSat
    val g = 0.715f * invSat
    val b = 0.072f * invSat

    val c = contrast
    val t = (0.5f - c * 0.5f + brightness) * 255f
    val s = saturation

    val cr = c * r
    val cg = c * g
    val cb = c * b
    val cs = c * s

    val colorMatrix = ColorMatrix(
        floatArrayOf(
            cr + cs, cg, cb, 0f, t,
            cr, cg + cs, cb, 0f, t,
            cr, cg, cb + cs, 0f, t,
            0f, 0f, 0f, 1f, 0f
        )
    )
    return ColorMatrixColorFilter(colorMatrix)
}

@Immutable
data class PrismalAdaptiveTuning(
    val minBrightness: Float = -0.1f,
    val midBrightness: Float = 0f,
    val maxBrightness: Float = 0.15f,
    val minContrast: Float = 0.9f,
    val minBlurScale: Float = 0.7f,
    val maxBlurScale: Float = 1.3f
) {
    companion object {
        val Standard = PrismalAdaptiveTuning()
        val Subtle = PrismalAdaptiveTuning(
            minBrightness = -0.05f,
            maxBrightness = 0.08f,
            minContrast = 0.95f,
            minBlurScale = 0.85f,
            maxBlurScale = 1.15f
        )
    }
}

fun PrismalGlassEffectProvider.applyPrismalGlassEffects(
    density: Density,
    adaptiveLuminance: Boolean = false,
    luminance: Float = 0.5f,
    blurRadiusPx: Float = with(density) { 8.dp.toPx() },
    refractionHeightPx: Float = with(density) { 12.dp.toPx() },
    refractionAmountPx: Float = with(density) { 12.dp.toPx() },
    brightness: Float = 0f,
    saturation: Float = 1.5f,
    depthEffect: Boolean = false,
    chromaticAberration: Float = 0.03f,
    useVibrancy: Boolean = true,
    adaptiveTuning: PrismalAdaptiveTuning = PrismalAdaptiveTuning.Standard,
) {
    if (adaptiveLuminance) {
        val l = (luminance * 2f - 1f).let { sign(it) * it * it }
        val tuning = adaptiveTuning
        colorControls(
            brightness = if (l > 0f) lerp(tuning.midBrightness, tuning.maxBrightness, l)
            else lerp(tuning.midBrightness, tuning.minBrightness, -l),
            contrast = if (l > 0f) lerp(1f, tuning.minContrast, l) else 1f,
            saturation = 1.5f
        )
        val baseBlur = if (blurRadiusPx > 0f) blurRadiusPx else with(density) { 8.dp.toPx() }
        val maxBlur = baseBlur * tuning.maxBlurScale
        val minBlur = (baseBlur * tuning.minBlurScale).coerceAtLeast(1f)
        prismalBlur(if (l > 0f) lerp(baseBlur, maxBlur, l) else lerp(baseBlur, minBlur, -l))
    } else {
        if (useVibrancy) {
            vibrancy()
        } else {
            colorControls(brightness = brightness, saturation = saturation)
        }
        if (blurRadiusPx > 0f) {
            prismalBlur(blurRadiusPx)
        }
    }

    if (PrismalGlass.supportsRefraction && refractionHeightPx > 0f && refractionAmountPx > 0f) {
        prismalLens(
            refractionHeight = refractionHeightPx,
            refractionAmount = refractionAmountPx,
            depthEffect = depthEffect,
            chromaticAberration = chromaticAberration
        )
    }
}

@RequiresApi(Build.VERSION_CODES.S)
internal fun RenderEffect?.chain(other: RenderEffect): RenderEffect {
    return if (this != null) {
        createChainEffect(
            other.asAndroidRenderEffect(),
            this.asAndroidRenderEffect()
        ).asComposeRenderEffect()
    } else {
        other
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun PrismalShaderEffect(
    runtimeShader: PrismalShader,
    uniformShaderName: String
): RenderEffect {
    return createRuntimeShaderEffect(
        runtimeShader.asPrismalShaderHost(),
        uniformShaderName
    ).asComposeRenderEffect()
}

@RequiresApi(Build.VERSION_CODES.S)
internal fun ColorFilterEffect(
    renderEffect: RenderEffect?,
    colorFilter: ColorFilter
): RenderEffect {
    return if (renderEffect != null) {
        createColorFilterEffect(
            colorFilter.asAndroidColorFilter(),
            renderEffect.asAndroidRenderEffect()
        ).asComposeRenderEffect()
    } else {
        createColorFilterEffect(
            colorFilter.asAndroidColorFilter(),
        ).asComposeRenderEffect()
    }
}
