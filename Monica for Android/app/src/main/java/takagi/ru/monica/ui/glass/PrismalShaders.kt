package takagi.ru.monica.ui.glass

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.toArgb
import org.intellij.lang.annotations.Language

/**
 * Common AGSL SDF functions for rounded rectangle metrics, signed distance, and normals.
 */
@Language("AGSL")
const val AGSL_ROUNDED_RECT_SDF = """
float prismalCornerRadiusAt(float2 coord, float4 radii) {
    if (coord.x >= 0.0) {
        if (coord.y <= 0.0) return radii.y;
        else return radii.z;
    } else {
        if (coord.y <= 0.0) return radii.x;
        else return radii.w;
    }
}

float prismalSdRoundRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    float outside = length(max(cornerCoord, 0.0)) - radius;
    float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
    return outside + inside;
}

float2 prismalGradSdRoundRect(float2 coord, float2 halfSize, float radius) {
    float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
    if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
        return sign(coord) * normalize(max(cornerCoord, 0.0));
    } else {
        float gradX = step(cornerCoord.y, cornerCoord.x);
        return sign(coord) * float2(gradX, 1.0 - gradX);
    }
}
"""

/**
 * Standard SDF rounded-rectangle lens refraction.
 */
@Language("AGSL")
val AGSL_RECT_REFRACTION = AGSL_ROUNDED_RECT_SDF + """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;

float prismalArcLift(float x) {
    return 1.0 - sqrt(1.0 - x * x);
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = prismalCornerRadiusAt(coord, cornerRadii);
    
    float sd = prismalSdRoundRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return content.eval(coord);
    }
    sd = min(sd, 0.0);
    
    float d = prismalArcLift(1.0 - -sd / refractionHeight) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = normalize(prismalGradSdRoundRect(centeredCoord, halfSize, gradRadius) + depthEffect * normalize(centeredCoord));
    
    float2 refractedCoord = coord + d * grad;
    return content.eval(refractedCoord);
}
"""

/**
 * Lens refraction with chromatic dispersion (RGB spectral separation).
 */
@Language("AGSL")
val AGSL_RECT_REFRACTION_DISPERSION = AGSL_ROUNDED_RECT_SDF + """
uniform shader content;

uniform float2 size;
uniform float2 offset;
uniform float4 cornerRadii;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float chromaticAberration;

float prismalArcLift(float x) {
    return 1.0 - sqrt(1.0 - x * x);
}

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = (coord + offset) - halfSize;
    float radius = prismalCornerRadiusAt(coord, cornerRadii);
    
    float sd = prismalSdRoundRect(centeredCoord, halfSize, radius);
    if (-sd >= refractionHeight) {
        return content.eval(coord);
    }
    sd = min(sd, 0.0);
    
    float d = prismalArcLift(1.0 - -sd / refractionHeight) * refractionAmount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = normalize(prismalGradSdRoundRect(centeredCoord, halfSize, gradRadius) + depthEffect * normalize(centeredCoord));
    
    float2 refractedCoord = coord + d * grad;
    half4 base = content.eval(refractedCoord);
    if (chromaticAberration <= 0.001) {
        return base;
    }

    // Keep one alpha/color source and only separate the red/blue samples slightly.
    // Splitting every channel independently darkened the refraction band and produced
    // a visible hard seam where the lens faded into its unrefracted centre.
    float2 dispersedCoord = grad * (d * chromaticAberration);
    half4 red = content.eval(refractedCoord + dispersedCoord);
    half4 violet = content.eval(refractedCoord - dispersedCoord);
    return half4(red.r, base.g, violet.b, base.a);
}
"""

/**
 * Directional specular highlight along rounded rect edges.
 */
@Language("AGSL")
val AGSL_DEFAULT_SPECULAR = AGSL_ROUNDED_RECT_SDF + """
uniform float2 size;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float angle;
uniform float falloff;

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = prismalCornerRadiusAt(coord, cornerRadii);
    
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = prismalGradSdRoundRect(centeredCoord, halfSize, gradRadius);
    float2 normal = float2(cos(angle), sin(angle));
    float d = dot(grad, normal);
    float intensity = pow(abs(d), falloff);
    return color * intensity;
}
"""

/**
 * Soft ambient rim highlight derived from surface normals.
 */
@Language("AGSL")
val AGSL_AMBIENT_SPECULAR = AGSL_ROUNDED_RECT_SDF + """
uniform float2 size;
uniform float4 cornerRadii;
uniform float angle;
uniform float falloff;

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = prismalCornerRadiusAt(coord, cornerRadii);
    
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = prismalGradSdRoundRect(centeredCoord, halfSize, gradRadius);
    float2 normal = float2(cos(angle), sin(angle));
    float d = dot(grad, normal);
    float intensity = pow(abs(d), falloff);
    float t = step(0.0, d);
    return half4(t, t, t, 1.0) * intensity;
}
"""

/**
 * Interactive press ripple highlight.
 */
@Language("AGSL")
const val AGSL_PRESS_RIPPLE = """
uniform float2 size;
layout(color) uniform half4 color;
uniform float radius;
uniform float2 position;

half4 main(float2 coord) {
    float dist = distance(coord, position);
    float intensity = smoothstep(radius, radius * 0.5, dist);
    return color * intensity;
}
"""

/**
 * Wrapper around [android.graphics.RuntimeShader] with Compose-friendly uniform setters.
 */
interface PrismalShader {
    fun setFloatUniform(name: String, value: Float)
    fun setFloatUniform(name: String, value1: Float, value2: Float)
    fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float)
    fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float, value4: Float)
    fun setFloatUniform(name: String, values: FloatArray)

    fun setIntUniform(name: String, value: Int)
    fun setIntUniform(name: String, value1: Int, value2: Int)
    fun setIntUniform(name: String, value1: Int, value2: Int, value3: Int)
    fun setIntUniform(name: String, value1: Int, value2: Int, value3: Int, value4: Int)
    fun setIntUniform(name: String, values: IntArray)

    fun setColorUniform(name: String, color: Color)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
fun PrismalShader(@Language("AGSL") shaderString: String): PrismalShader {
    val shader = RuntimeShader(shaderString)
    return PrismalShaderHost(shader)
}

fun PrismalShader.asComposeShader(): Shader {
    return this.asPrismalShaderHost()
}

fun PrismalShader.asPrismalShaderHost(): RuntimeShader {
    return (this as PrismalShaderHost).shader
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class PrismalShaderHost(val shader: RuntimeShader) : PrismalShader {
    override fun setFloatUniform(name: String, value: Float) {
        shader.setFloatUniform(name, value)
    }

    override fun setFloatUniform(name: String, value1: Float, value2: Float) {
        shader.setFloatUniform(name, value1, value2)
    }

    override fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float) {
        shader.setFloatUniform(name, value1, value2, value3)
    }

    override fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float, value4: Float) {
        shader.setFloatUniform(name, value1, value2, value3, value4)
    }

    override fun setFloatUniform(name: String, values: FloatArray) {
        shader.setFloatUniform(name, values)
    }

    override fun setIntUniform(name: String, value: Int) {
        shader.setIntUniform(name, value)
    }

    override fun setIntUniform(name: String, value1: Int, value2: Int) {
        shader.setIntUniform(name, value1, value2)
    }

    override fun setIntUniform(name: String, value1: Int, value2: Int, value3: Int) {
        shader.setIntUniform(name, value1, value2, value3)
    }

    override fun setIntUniform(name: String, value1: Int, value2: Int, value3: Int, value4: Int) {
        shader.setIntUniform(name, value1, value2, value3, value4)
    }

    override fun setIntUniform(name: String, values: IntArray) {
        shader.setIntUniform(name, values)
    }

    override fun setColorUniform(name: String, color: Color) {
        shader.setColorUniform(name, color.toArgb())
    }
}

/** Cache for reusing compiled [PrismalShader] instances within a single glass draw pass. */
interface PrismalShaderCache {
    fun obtainAGSLShader(key: String, @Language("AGSL") string: String): PrismalShader
}

internal class PrismalShaderCacheImpl : PrismalShaderCache {
    private val agslShaders = mutableMapOf<String, PrismalShader>()

    override fun obtainAGSLShader(key: String, string: String): PrismalShader {
        return agslShaders.getOrPut(key) { PrismalShader(string) }
    }

    fun clear() {
        agslShaders.clear()
    }
}
