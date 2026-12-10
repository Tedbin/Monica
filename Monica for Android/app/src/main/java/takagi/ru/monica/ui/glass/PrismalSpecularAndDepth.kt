package takagi.ru.monica.ui.glass

import android.graphics.BlurMaskFilter
import androidx.annotation.FloatRange
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceAtMost
import kotlin.math.PI
import kotlin.math.ceil

const val PrismalDefaultTintAlpha = 0.28f

/**
 * Draws a hue-preserving glass tint that stays translucent.
 */
fun DrawScope.drawPrismalGlassTint(
    tint: Color,
    alpha: Float = PrismalDefaultTintAlpha,
) {
    if (!tint.isSpecified) return
    drawRect(tint, blendMode = BlendMode.Hue)
    drawRect(tint.copy(alpha = alpha.coerceIn(0f, 1f)))
}

@Immutable
data class PrismalSpecular(
    val width: Dp = 0.8.dp,
    val blurRadius: Dp = width / 2f,
    @param:FloatRange(from = 0.0, to = 1.0) val alpha: Float = 1f,
    val style: PrismalSpecularStyle = PrismalSpecularStyle.Default
) {
    companion object {
        @Stable
        val Default: PrismalSpecular = PrismalSpecular()

        @Stable
        val Ambient: PrismalSpecular = PrismalSpecular(style = PrismalSpecularStyle.Ambient)

        @Stable
        val Plain: PrismalSpecular = PrismalSpecular(style = PrismalSpecularStyle.Plain)
    }
}

@Immutable
interface PrismalSpecularStyle {
    val color: Color
    val blendMode: BlendMode

    fun DrawScope.createShader(
        shape: Shape,
        runtimeShaderCache: PrismalShaderCache
    ): PrismalShader?

    @Immutable
    data class Plain(
        override val color: Color = Color.White.copy(alpha = 0.38f),
        override val blendMode: BlendMode = BlendMode.Plus
    ) : PrismalSpecularStyle {
        override fun DrawScope.createShader(
            shape: Shape,
            runtimeShaderCache: PrismalShaderCache
        ): PrismalShader? = null
    }

    @Immutable
    data class Default(
        override val color: Color = Color.White.copy(alpha = 0.5f),
        override val blendMode: BlendMode = BlendMode.Plus,
        val angle: Float = 45f,
        @param:FloatRange(from = 0.0) val falloff: Float = 1f
    ) : PrismalSpecularStyle {
        override fun DrawScope.createShader(
            shape: Shape,
            runtimeShaderCache: PrismalShaderCache
        ): PrismalShader? {
            return if (isAGSLShaderSupported()) {
                runtimeShaderCache.obtainAGSLShader("Default", AGSL_DEFAULT_SPECULAR).apply {
                    setFloatUniform("size", size.width, size.height)
                    setFloatUniform("cornerRadii", getCornerRadii(shape))
                    setColorUniform("color", color.copy(alpha = 1f))
                    setFloatUniform("angle", angle * (PI / 180f).toFloat())
                    setFloatUniform("falloff", falloff)
                }
            } else {
                null
            }
        }
    }

    @Immutable
    data class Ambient(
        @param:FloatRange(from = 0.0, to = 1.0) val intensity: Float = 0.38f
    ) : PrismalSpecularStyle {
        override val color: Color = Color.White.copy(alpha = intensity)
        override val blendMode: BlendMode = DrawScope.DefaultBlendMode

        override fun DrawScope.createShader(
            shape: Shape,
            runtimeShaderCache: PrismalShaderCache
        ): PrismalShader? {
            return if (isAGSLShaderSupported()) {
                runtimeShaderCache.obtainAGSLShader("Ambient", AGSL_AMBIENT_SPECULAR).apply {
                    setFloatUniform("size", size.width, size.height)
                    setFloatUniform("cornerRadii", getCornerRadii(shape))
                    setFloatUniform("angle", 45f * (PI / 180f).toFloat())
                    setFloatUniform("falloff", 1f)
                }
            } else {
                null
            }
        }
    }

    companion object {
        @Stable
        val Default: Default = Default()
        @Stable
        val Ambient: Ambient = Ambient()
        @Stable
        val Plain: Plain = Plain()
    }
}

private fun DrawScope.getCornerRadii(shape: Shape): FloatArray {
    val size = size
    val maxRadius = size.minDimension / 2f
    return when (shape) {
        is CornerBasedShape -> {
            val isLtr = layoutDirection == LayoutDirection.Ltr
            val topLeft = if (isLtr) shape.topStart.toPx(size, this) else shape.topEnd.toPx(size, this)
            val topRight = if (isLtr) shape.topEnd.toPx(size, this) else shape.topStart.toPx(size, this)
            val bottomRight = if (isLtr) shape.bottomEnd.toPx(size, this) else shape.bottomStart.toPx(size, this)
            val bottomLeft = if (isLtr) shape.bottomStart.toPx(size, this) else shape.bottomEnd.toPx(size, this)
            floatArrayOf(
                topLeft.fastCoerceAtMost(maxRadius),
                topRight.fastCoerceAtMost(maxRadius),
                bottomRight.fastCoerceAtMost(maxRadius),
                bottomLeft.fastCoerceAtMost(maxRadius)
            )
        }
        else -> FloatArray(4) { maxRadius }
    }
}

@Immutable
data class PrismalDepthShadow(
    val radius: Dp = 16.dp,
    val offset: DpOffset = DpOffset(0.dp, 4.dp),
    val color: Color = Color.Black.copy(alpha = 0.12f),
    @param:FloatRange(from = 0.0, to = 1.0) val alpha: Float = 1f,
    val blendMode: BlendMode = DrawScope.DefaultBlendMode
) {
    companion object {
        @Stable
        val Default: PrismalDepthShadow = PrismalDepthShadow()
    }
}

@Immutable
data class PrismalDepthInset(
    val radius: Dp = 16.dp,
    val offset: DpOffset = DpOffset(0.dp, 16.dp),
    val color: Color = Color.Black.copy(alpha = 0.15f),
    @param:FloatRange(from = 0.0, to = 1.0) val alpha: Float = 1f,
    val blendMode: BlendMode = DrawScope.DefaultBlendMode
) {
    companion object {
        @Stable
        val Default: PrismalDepthInset = PrismalDepthInset()
    }
}

@Immutable
internal class PrismalShapeLayout(val shapeBlock: () -> Shape) {
    private var _shape: Shape? = null
    private var _outline: Outline? = null
    private var _size: Size = Size.Unspecified
    private var _layoutDirection: LayoutDirection? = null
    private var _density: Float? = null

    val innerShape get() = shapeBlock()

    val shape = object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
            val s = shapeBlock()
            if (_shape != s) {
                _shape = s
                _outline = null
            }
            if (_outline == null || _size != size || _layoutDirection != layoutDirection || _density != density.density) {
                _size = size
                _layoutDirection = layoutDirection
                _density = density.density
                _outline = s.createOutline(size, layoutDirection, density)
            }
            return _outline!!
        }
    }
}

internal fun Canvas.clipOutline(outline: Outline, path: Path?) {
    when (outline) {
        is Outline.Rectangle -> clipRect(outline.rect)
        is Outline.Rounded -> {
            path!!.rewind()
            path.addRoundRect(outline.roundRect)
            clipPath(path)
        }
        is Outline.Generic -> clipPath(outline.path)
    }
}

internal fun Paint.blur(radius: Float) {
    this.asFrameworkPaint().maskFilter =
        if (radius > 0f) BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL) else null
}

internal fun Paint.setAGSLShader(runtimeShader: PrismalShader?) {
    this.asFrameworkPaint().shader = runtimeShader?.asPrismalShaderHost()
}

internal class PrismalSpecularElement(
    val shapeProvider: PrismalShapeLayout,
    val specular: () -> PrismalSpecular?
) : ModifierNodeElement<PrismalSpecularNode>() {

    override fun create(): PrismalSpecularNode = PrismalSpecularNode(shapeProvider, specular)

    override fun update(node: PrismalSpecularNode) {
        node.shapeProvider = shapeProvider
        node.specular = specular
        node.invalidateDraw()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PrismalSpecularElement) return false
        return shapeProvider == other.shapeProvider && specular == other.specular
    }

    override fun hashCode(): Int = 31 * shapeProvider.hashCode() + specular.hashCode()

    override fun InspectorInfo.inspectableProperties() {
        name = "prismalSpecular"
    }
}

internal class PrismalSpecularNode(
    var shapeProvider: PrismalShapeLayout,
    var specular: () -> PrismalSpecular?
) : DrawModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false
    private var specularLayer: GraphicsLayer? = null
    private val paint = Paint().apply { style = PaintingStyle.Stroke }
    private var clipPath: Path? = null
    private val agslShaderCache = PrismalShaderCacheImpl()
    private var blurRadius = Float.NaN

    override fun ContentDrawScope.draw() {
        val s = specular()
        if (s == null || s.width.value <= 0f) {
            return drawContent()
        }

        drawContent()

        val layer = specularLayer
        if (layer != null) {
            val size = size
            val density: Density = this
            val layoutDirection = layoutDirection
            val outline = shapeProvider.shape.createOutline(size, layoutDirection, density)

            layer.alpha = s.alpha
            layer.blendMode = s.style.blendMode

            val safeSize = IntSize(ceil(size.width).toInt() + 2, ceil(size.height).toInt() + 2)
            val path = if (outline is Outline.Rounded) clipPath ?: Path().also { clipPath = it } else null

            paint.color = s.style.color
            paint.strokeWidth = ceil(s.width.toPx().fastCoerceAtMost(size.minDimension / 2f)) * 2f
            val radius = if (isRenderEffectSupported()) s.blurRadius.toPx() else 0f
            if (radius != blurRadius) {
                paint.blur(radius)
                blurRadius = radius
            }
            if (isAGSLShaderSupported()) {
                val shader = with(s.style) {
                    createShader(shape = shapeProvider.innerShape, runtimeShaderCache = agslShaderCache)
                }
                paint.setAGSLShader(shader)
            }

            layer.record(safeSize) {
                translate(1f, 1f) {
                    val canvas = drawContext.canvas
                    canvas.save()
                    canvas.clipOutline(outline, path)
                    canvas.drawOutline(outline, paint)
                    canvas.restore()
                }
            }

            translate(-1f, -1f) {
                drawLayer(layer)
            }
        }
    }

    override fun onAttach() {
        specularLayer = requireGraphicsContext().createGraphicsLayer()
    }

    override fun onDetach() {
        specularLayer?.let {
            requireGraphicsContext().releaseGraphicsLayer(it)
            specularLayer = null
        }
        clipPath = null
        agslShaderCache.clear()
        blurRadius = Float.NaN
    }
}

internal class PrismalDepthShadowElement(
    val shapeProvider: PrismalShapeLayout,
    val shadow: () -> PrismalDepthShadow?
) : ModifierNodeElement<PrismalDepthShadowNode>() {

    override fun create(): PrismalDepthShadowNode = PrismalDepthShadowNode(shapeProvider, shadow)

    override fun update(node: PrismalDepthShadowNode) {
        node.shapeProvider = shapeProvider
        node.shadow = shadow
        node.invalidateDraw()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PrismalDepthShadowElement) return false
        return shapeProvider == other.shapeProvider && shadow == other.shadow
    }

    override fun hashCode(): Int = 31 * shapeProvider.hashCode() + shadow.hashCode()

    override fun InspectorInfo.inspectableProperties() {
        name = "prismalDepthShadow"
    }
}

internal class PrismalDepthShadowNode(
    var shapeProvider: PrismalShapeLayout,
    var shadow: () -> PrismalDepthShadow?
) : DrawModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false
    private var shadowLayer: GraphicsLayer? = null
    private val paint = Paint()
    private var blurRadius = Float.NaN

    override fun ContentDrawScope.draw() {
        val s = shadow() ?: return drawContent()

        val layer = shadowLayer
        if (layer != null) {
            val size = size
            val density: Density = this
            val outline = shapeProvider.shape.createOutline(size, layoutDirection, density)

            val radius = s.radius.toPx()
            layer.alpha = s.alpha
            layer.blendMode = s.blendMode

            val offsetX = s.offset.x.toPx()
            val offsetY = s.offset.y.toPx()
            val shadowSize = IntSize(
                ceil(size.width + radius * 4f + offsetX).toInt(),
                ceil(size.height + radius * 4f + offsetY).toInt()
            )

            paint.color = s.color
            if (radius != blurRadius) {
                paint.blur(radius)
                blurRadius = radius
            }

            layer.record(shadowSize) {
                translate(radius * 2f + offsetX, radius * 2f + offsetY) {
                    val canvas = drawContext.canvas
                    canvas.drawOutline(outline, paint)
                    canvas.translate(-offsetX, -offsetY)
                    canvas.drawOutline(outline, MaskPaint)
                    canvas.translate(offsetX, offsetY)
                }
            }

            translate(-radius * 2f, -radius * 2f) {
                drawLayer(layer)
            }
        }

        drawContent()
    }

    override fun onAttach() {
        shadowLayer = requireGraphicsContext().createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }

    override fun onDetach() {
        shadowLayer?.let {
            requireGraphicsContext().releaseGraphicsLayer(it)
            shadowLayer = null
        }
        blurRadius = Float.NaN
    }
}

private val MaskPaint = Paint().apply { blendMode = BlendMode.Clear }

internal class PrismalDepthInsetElement(
    val shapeProvider: PrismalShapeLayout,
    val shadow: () -> PrismalDepthInset?
) : ModifierNodeElement<PrismalDepthInsetNode>() {

    override fun create(): PrismalDepthInsetNode = PrismalDepthInsetNode(shapeProvider, shadow)

    override fun update(node: PrismalDepthInsetNode) {
        node.shapeProvider = shapeProvider
        node.shadow = shadow
        node.invalidateDraw()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PrismalDepthInsetElement) return false
        return shapeProvider == other.shapeProvider && shadow == other.shadow
    }

    override fun hashCode(): Int = 31 * shapeProvider.hashCode() + shadow.hashCode()

    override fun InspectorInfo.inspectableProperties() {
        name = "prismalDepthInset"
    }
}

internal class PrismalDepthInsetNode(
    var shapeProvider: PrismalShapeLayout,
    var shadow: () -> PrismalDepthInset?
) : DrawModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false
    private var shadowLayer: GraphicsLayer? = null
    private val paint = Paint()
    private var clipPath: Path? = null
    private var prevRadius = Float.NaN

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!isRenderEffectSupported()) return

        val s = shadow() ?: return
        val layer = shadowLayer
        if (layer != null) {
            val size = size
            val outline = shapeProvider.shape.createOutline(size, layoutDirection, this)
            val path = if (outline is Outline.Rounded) clipPath ?: Path().also { clipPath = it } else null
            val radius = s.radius.toPx()

            layer.alpha = s.alpha
            layer.blendMode = s.blendMode
            if (prevRadius != radius) {
                layer.renderEffect = if (radius > 0f) BlurEffect(radius, radius, TileMode.Decal) else null
                prevRadius = radius
            }

            paint.color = s.color
            val offsetX = s.offset.x.toPx()
            val offsetY = s.offset.y.toPx()

            layer.record {
                val canvas = drawContext.canvas
                canvas.save()
                canvas.clipOutline(outline, path)
                canvas.drawOutline(outline, paint)
                canvas.translate(offsetX, offsetY)
                canvas.drawOutline(outline, MaskPaint)
                canvas.translate(-offsetX, -offsetY)
                canvas.restore()
            }

            val canvas = drawContext.canvas
            canvas.save()
            canvas.clipOutline(outline, path)
            drawLayer(layer)
            canvas.restore()
        }
    }

    override fun onAttach() {
        shadowLayer = requireGraphicsContext().createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }

    override fun onDetach() {
        shadowLayer?.let {
            requireGraphicsContext().releaseGraphicsLayer(it)
            shadowLayer = null
        }
        prevRadius = Float.NaN
        clipPath = null
    }
}
