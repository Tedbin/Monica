package takagi.ru.monica.ui.glass

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.asComposeRenderEffect

/**
 * AGSL (Android Graphics Shading Language) Liquid Glass Shaders for Android 13+ (API 33+).
 *
 * Implements real-time physical optics:
 * - Refraction displacement along geometric boundaries and organic wave currents.
 * - Specular reflection / Fresnel edge lighting.
 * - Subtle chromatic dispersion (RGB channel separation on curved edges).
 * - Animated specular light sweep.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
object LiquidGlassShader {

    /**
     * Complete AGSL Fragment Shader for Liquid Glass.
     */
    const val LIQUID_GLASS_AGSL = """
        uniform shader content;
        uniform float2 size;
        uniform float progress;         // 0.0 to 1.0 (light sweep phase)
        uniform float refraction;       // Refraction magnitude in pixels (e.g. 4.0 - 8.0)
        uniform float dispersion;       // Chromatic dispersion spread (e.g. 1.5)
        uniform float specularPower;    // Specular highlight strength (e.g. 0.35)
        uniform float4 tintColor;       // Glass base tint color (pre-multiplied or standard)
        uniform float isStatic;         // 1.0 = static (no sweep), 0.0 = animated sweep

        half4 main(float2 fragCoord) {
            float2 uv = fragCoord / size;
            
            // Calculate edge proximity (Fresnel falloff)
            float distToEdgeX = min(fragCoord.x, size.x - fragCoord.x);
            float distToEdgeY = min(fragCoord.y, size.y - fragCoord.y);
            float edgeDist = min(distToEdgeX, distToEdgeY);
            
            // Normalized edge gradient (0 at border, 1 deep inside)
            float edgeFactor = clamp(edgeDist / 24.0, 0.0, 1.0);
            float fresnel = pow(1.0 - edgeFactor, 2.5);
            
            // Liquid wave contour distortion based on position and edge curvature
            float wave = sin(fragCoord.x * 0.05 + progress * 6.28318) * cos(fragCoord.y * 0.05) * (1.0 - edgeFactor);
            float2 normal = float2(
                (fragCoord.x < size.x * 0.5 ? -1.0 : 1.0) * (1.0 - edgeFactor) + wave * 0.2,
                (fragCoord.y < size.y * 0.5 ? -1.0 : 1.0) * (1.0 - edgeFactor) + wave * 0.2
            );
            
            // Optical chromatic dispersion sampling
            float2 rOffset = normal * (refraction + dispersion);
            float2 gOffset = normal * refraction;
            float2 bOffset = normal * (refraction - dispersion);
            
            half r = content.eval(fragCoord + rOffset).r;
            half g = content.eval(fragCoord + gOffset).g;
            half b = content.eval(fragCoord + bOffset).b;
            half a = content.eval(fragCoord).a;
            half4 baseSample = half4(r, g, b, a);
            
            // Specular reflection from a virtual light source at top-left (-1.0, -1.0)
            float lightDot = max(0.0, dot(normalize(float2(1.0, 1.0)), -normal));
            float specular = pow(lightDot, 4.0) * specularPower * fresnel;
            
            // Diagonal fluid light sweep across the surface
            float sweep = 0.0;
            if (isStatic < 0.5) {
                float diag = (fragCoord.x + fragCoord.y) / (size.x + size.y + 0.001);
                float sweepDist = abs(diag - progress);
                sweep = exp(-pow(sweepDist / 0.08, 2.0)) * 0.25;
            }
            
            // Blend base sample with tint and add specular / Fresnel highlights
            half4 tinted = mix(baseSample, tintColor, tintColor.a);
            half highlight = half(specular + sweep);
            
            return half4(
                clamp(tinted.r + highlight, 0.0, 1.0),
                clamp(tinted.g + highlight, 0.0, 1.0),
                clamp(tinted.b + highlight, 0.0, 1.0),
                tinted.a
            );
        }
    """

    /**
     * Lightweight Frosted Blur AGSL Shader.
     * Focuses on high-performance specular edge sheen and tinting without multi-tap texture fetching.
     */
    const val FROSTED_SHEEN_AGSL = """
        uniform shader content;
        uniform float2 size;
        uniform float progress;
        uniform float specularPower;
        uniform float4 tintColor;

        half4 main(float2 fragCoord) {
            half4 sampleColor = content.eval(fragCoord);
            
            // Edge calculation
            float distToEdgeX = min(fragCoord.x, size.x - fragCoord.x);
            float distToEdgeY = min(fragCoord.y, size.y - fragCoord.y);
            float edgeFactor = clamp(min(distToEdgeX, distToEdgeY) / 16.0, 0.0, 1.0);
            float fresnel = pow(1.0 - edgeFactor, 3.0) * specularPower;
            
            // Fluid light sheen across the surface
            float diag = (fragCoord.x + fragCoord.y) / (size.x + size.y + 0.001);
            float sweep = exp(-pow(abs(diag - progress) / 0.10, 2.0)) * 0.18;
            
            half4 tinted = mix(sampleColor, tintColor, tintColor.a);
            half glare = half(fresnel + sweep);
            
            return half4(
                clamp(tinted.r + glare, 0.0, 1.0),
                clamp(tinted.g + glare, 0.0, 1.0),
                clamp(tinted.b + glare, 0.0, 1.0),
                tinted.a
            );
        }
    """

    fun createRuntimeShader(source: String = LIQUID_GLASS_AGSL): RuntimeShader {
        return RuntimeShader(source)
    }

    /**
     * Create a composite RenderEffect combining hardware blur and liquid AGSL shader.
     */
    fun createLiquidGlassRenderEffect(
        shader: RuntimeShader,
        blurRadius: Float = 30f
    ): androidx.compose.ui.graphics.RenderEffect {
        val shaderEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
        return if (blurRadius > 0.5f) {
            val blurEffect = RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP)
            RenderEffect.createChainEffect(shaderEffect, blurEffect).asComposeRenderEffect()
        } else {
            shaderEffect.asComposeRenderEffect()
        }
    }
}
