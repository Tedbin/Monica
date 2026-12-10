package takagi.ru.monica.ui.glass

import android.annotation.SuppressLint
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Active rendering tier selected automatically from the device API level.
 */
enum class PrismalGlassPipeline {
    /** API 25–30: sampled backdrop with a frosted surface treatment. */
    Legacy,
    /** API 31–32: backdrop blur and color filters via [androidx.compose.ui.graphics.RenderEffect]. */
    Standard,
    /** API 33+: full liquid glass with AGSL refraction and shader effects. */
    Liquid
}

private var pipelineOverrideState by mutableStateOf<PrismalGlassPipeline?>(null)

private fun allowsPipeline(tier: PrismalGlassPipeline): Boolean {
    val override = pipelineOverrideState ?: return true
    return override.ordinal >= tier.ordinal
}

/**
 * Returns `true` when [androidx.compose.ui.graphics.RenderEffect] is available (API 31+)
 * and not disabled by [PrismalGlass.pipelineOverride].
 */
@ChecksSdkIntAtLeast(Build.VERSION_CODES.S)
fun isRenderEffectSupported(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && allowsPipeline(PrismalGlassPipeline.Standard)

/**
 * Returns `true` when AGSL runtime shaders are available (API 33+) and not disabled by
 * [PrismalGlass.pipelineOverride].
 */
@ChecksSdkIntAtLeast(Build.VERSION_CODES.TIRAMISU)
fun isAGSLShaderSupported(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && allowsPipeline(PrismalGlassPipeline.Liquid)

/**
 * Whether the platform can clip a layer to an arbitrary path outline natively (API 33+).
 */
@ChecksSdkIntAtLeast(Build.VERSION_CODES.TIRAMISU)
internal fun canClipToPathOutline(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/**
 * Whether glass surfaces must re-record when a [PrismalGlassLayer] they sample is re-recorded.
 */
internal fun needsGlassLayerRefresh(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU

/**
 * Platform capability checks and pipeline selection for the Prismal glass stack.
 */
object PrismalGlass {

    const val MIN_SDK = 26

    val devicePipeline: PrismalGlassPipeline
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> PrismalGlassPipeline.Liquid
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> PrismalGlassPipeline.Standard
            else -> PrismalGlassPipeline.Legacy
        }

    var pipelineOverride: PrismalGlassPipeline?
        get() = pipelineOverrideState
        set(value) {
            pipelineOverrideState = value
        }

    val pipeline: PrismalGlassPipeline
        get() = when {
            isAGSLShaderSupported() -> PrismalGlassPipeline.Liquid
            isRenderEffectSupported() -> PrismalGlassPipeline.Standard
            else -> PrismalGlassPipeline.Legacy
        }

    @ChecksSdkIntAtLeast(api = MIN_SDK)
    @SuppressLint("ObsoleteSdkInt")
    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= MIN_SDK

    val supportsBackdropBlur: Boolean
        get() = pipeline != PrismalGlassPipeline.Legacy

    val supportsRefraction: Boolean
        get() = pipeline == PrismalGlassPipeline.Liquid

    val supportsAgslEffects: Boolean
        get() = pipeline == PrismalGlassPipeline.Liquid
}
