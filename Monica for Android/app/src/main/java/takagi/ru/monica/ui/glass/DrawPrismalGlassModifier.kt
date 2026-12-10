package takagi.ru.monica.ui.glass

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil

private val DefaultSpecular = { PrismalSpecular.Default }
private val DefaultDepthShadow = { PrismalDepthShadow.Default }
private val DefaultOnDrawGlassLayer: DrawScope.(DrawScope.() -> Unit) -> Unit = { it() }

/**
 * Draws a glass surface without specular highlights, depth shadow, or depth inset.
 */
fun Modifier.drawPlainPrismalGlass(
    backdrop: PrismalBackdrop,
    shape: () -> Shape,
    effects: PrismalGlassEffectProvider.() -> Unit,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    nestedGlassSource: PrismalGlassLayer? = null,
    onDrawBehind: (DrawScope.() -> Unit)? = null,
    onDrawGlassLayer: DrawScope.(drawPrismalGlass: DrawScope.() -> Unit) -> Unit = DefaultOnDrawGlassLayer,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    onDrawFront: (DrawScope.() -> Unit)? = null
): Modifier {
    val shapeProvider = PrismalShapeLayout(shape)
    return this
        .then(
            if (layerBlock != null) {
                Modifier.graphicsLayer(layerBlock)
            } else {
                Modifier
            }
        )
        .then(
            DrawPrismalGlassElement(
                backdrop = backdrop,
                shapeProvider = shapeProvider,
                effects = effects,
                layerBlock = layerBlock,
                nestedGlassSource = nestedGlassSource,
                onDrawBehind = onDrawBehind,
                onDrawGlassLayer = onDrawGlassLayer,
                onDrawSurface = onDrawSurface,
                onDrawFront = onDrawFront
            )
        )
}

/**
 * Draws a full glass surface with optional specular edge, depth shadow, and depth inset.
 */
fun Modifier.drawPrismalGlass(
    backdrop: PrismalBackdrop,
    shape: () -> Shape,
    effects: PrismalGlassEffectProvider.() -> Unit,
    specular: (() -> PrismalSpecular?)? = DefaultSpecular,
    depthShadow: (() -> PrismalDepthShadow?)? = DefaultDepthShadow,
    depthInset: (() -> PrismalDepthInset?)? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    nestedGlassSource: PrismalGlassLayer? = null,
    onDrawBehind: (DrawScope.() -> Unit)? = null,
    onDrawGlassLayer: DrawScope.(drawPrismalGlass: DrawScope.() -> Unit) -> Unit = DefaultOnDrawGlassLayer,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    onDrawFront: (DrawScope.() -> Unit)? = null
): Modifier {
    val shapeProvider = PrismalShapeLayout(shape)
    return this
        .then(
            if (layerBlock != null) {
                Modifier.graphicsLayer(layerBlock)
            } else {
                Modifier
            }
        )
        .then(
            if (depthInset != null) {
                PrismalDepthInsetElement(shapeProvider = shapeProvider, shadow = depthInset)
            } else {
                Modifier
            }
        )
        .then(
            if (depthShadow != null) {
                PrismalDepthShadowElement(shapeProvider = shapeProvider, shadow = depthShadow)
            } else {
                Modifier
            }
        )
        .then(
            if (specular != null) {
                PrismalSpecularElement(shapeProvider = shapeProvider, specular = specular)
            } else {
                Modifier
            }
        )
        .then(
            DrawPrismalGlassElement(
                backdrop = backdrop,
                shapeProvider = shapeProvider,
                effects = effects,
                layerBlock = layerBlock,
                nestedGlassSource = nestedGlassSource,
                onDrawBehind = onDrawBehind,
                onDrawGlassLayer = onDrawGlassLayer,
                onDrawSurface = onDrawSurface,
                onDrawFront = onDrawFront
            )
        )
}

private class DrawPrismalGlassElement(
    val backdrop: PrismalBackdrop,
    val shapeProvider: PrismalShapeLayout,
    val effects: PrismalGlassEffectProvider.() -> Unit,
    val layerBlock: (GraphicsLayerScope.() -> Unit)?,
    val nestedGlassSource: PrismalGlassLayer?,
    val onDrawBehind: (DrawScope.() -> Unit)?,
    val onDrawGlassLayer: DrawScope.(drawPrismalGlass: DrawScope.() -> Unit) -> Unit,
    val onDrawSurface: (DrawScope.() -> Unit)?,
    val onDrawFront: (DrawScope.() -> Unit)?
) : ModifierNodeElement<DrawPrismalGlassNode>() {

    override fun create(): DrawPrismalGlassNode {
        return DrawPrismalGlassNode(
            backdrop = backdrop,
            shapeProvider = shapeProvider,
            effects = effects,
            layerBlock = layerBlock,
            nestedGlassSource = nestedGlassSource,
            onDrawBehind = onDrawBehind,
            onDrawGlassLayer = onDrawGlassLayer,
            onDrawSurface = onDrawSurface,
            onDrawFront = onDrawFront
        )
    }

    override fun update(node: DrawPrismalGlassNode) {
        node.backdrop = backdrop
        node.shapeProvider = shapeProvider
        node.effects = effects
        node.layerBlock = layerBlock
        if (node.nestedGlassSource != nestedGlassSource) {
            node.nestedGlassSource?.layerCoordinates = null
            node.nestedGlassSource = nestedGlassSource
        }
        node.onDrawBehind = onDrawBehind
        node.onDrawGlassLayer = onDrawGlassLayer
        node.onDrawSurface = onDrawSurface
        node.onDrawFront = onDrawFront
        node.invalidateDrawCache()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DrawPrismalGlassElement) return false
        return backdrop == other.backdrop &&
            shapeProvider == other.shapeProvider &&
            effects == other.effects &&
            layerBlock == other.layerBlock &&
            nestedGlassSource == other.nestedGlassSource &&
            onDrawBehind == other.onDrawBehind &&
            onDrawGlassLayer == other.onDrawGlassLayer &&
            onDrawSurface == other.onDrawSurface &&
            onDrawFront == other.onDrawFront
    }

    override fun hashCode(): Int {
        var result = backdrop.hashCode()
        result = 31 * result + shapeProvider.hashCode()
        result = 31 * result + effects.hashCode()
        result = 31 * result + (layerBlock?.hashCode() ?: 0)
        result = 31 * result + (nestedGlassSource?.hashCode() ?: 0)
        result = 31 * result + (onDrawBehind?.hashCode() ?: 0)
        result = 31 * result + onDrawGlassLayer.hashCode()
        result = 31 * result + (onDrawSurface?.hashCode() ?: 0)
        result = 31 * result + (onDrawFront?.hashCode() ?: 0)
        return result
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "drawPrismalGlass"
    }
}

private class DrawPrismalGlassNode(
    var backdrop: PrismalBackdrop,
    var shapeProvider: PrismalShapeLayout,
    var effects: PrismalGlassEffectProvider.() -> Unit,
    var layerBlock: (GraphicsLayerScope.() -> Unit)?,
    var nestedGlassSource: PrismalGlassLayer?,
    var onDrawBehind: (DrawScope.() -> Unit)?,
    var onDrawGlassLayer: DrawScope.(drawPrismalGlass: DrawScope.() -> Unit) -> Unit,
    var onDrawSurface: (DrawScope.() -> Unit)?,
    var onDrawFront: (DrawScope.() -> Unit)?
) : LayoutModifierNode, DrawModifierNode, GlobalPositionAwareModifierNode, ObserverModifierNode, Modifier.Node() {

    private val effectScope = object : PrismalGlassEffectScopeImpl() {
        override val shape: Shape get() = shapeProvider.innerShape
    }

    private var graphicsLayer: GraphicsLayer? = null

    private val layoutLayerBlock: GraphicsLayerScope.() -> Unit = {
        clip = true
        shape = shapeProvider.shape
        compositingStrategy = if (isRenderEffectSupported()) CompositingStrategy.Offscreen else CompositingStrategy.Auto
    }

    private var layoutCoordinates: LayoutCoordinates? by mutableStateOf(null, neverEqualPolicy())
    private var padding by mutableFloatStateOf(0f)
    private var backdropScale by mutableFloatStateOf(1f)

    private val recordBackdropBlock: (DrawScope.() -> Unit) = {
        val canvas = drawContext.canvas
        val p = padding
        if (p != 0f) {
            canvas.translate(p, p)
        }
        onDrawGlassLayer {
            with(backdrop) {
                drawPrismalGlass(
                    density = effectScope,
                    coordinates = layoutCoordinates,
                    layerBlock = layerBlock
                )
            }
        }
        if (p != 0f) {
            canvas.translate(-p, -p)
        }
    }

    private val recordPrismalGlassLayer: DrawScope.() -> Unit = {
        val layer = graphicsLayer
        if (layer != null) {
            val p = padding
            val sampleScale = backdropScale
            val fullWidth = size.width.toInt() + p.toInt() * 2
            val fullHeight = size.height.toInt() + p.toInt() * 2

            if (sampleScale < 1f) {
                capturePrismalLayer(
                    node = this@DrawPrismalGlassNode,
                    layer = layer,
                    size = IntSize(ceil(fullWidth * sampleScale).toInt(), ceil(fullHeight * sampleScale).toInt()),
                    block = {
                        val canvas = drawContext.canvas
                        canvas.save()
                        canvas.scale(sampleScale, sampleScale)
                        recordBackdropBlock()
                        canvas.restore()
                    }
                )
                layer.topLeft = IntOffset.Zero
            } else {
                capturePrismalLayer(
                    node = this@DrawPrismalGlassNode,
                    layer = layer,
                    size = IntSize(fullWidth, fullHeight),
                    block = recordBackdropBlock
                )
                layer.topLeft = if (p != 0f) IntOffset(-p.toInt(), -p.toInt()) else IntOffset.Zero
            }
        }
    }

    private val drawPrismalGlassLayer: DrawScope.() -> Unit = {
        graphicsLayer?.let { layer ->
            val sampleScale = backdropScale
            if (sampleScale < 1f) {
                val offset = -padding.toInt().toFloat()
                withTransform({
                    translate(offset, offset)
                    scale(1f / sampleScale, 1f / sampleScale, Offset.Zero)
                }) {
                    drawLayer(layer)
                }
            } else {
                drawLayer(layer)
            }
        }
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            placeable.placeWithLayer(IntOffset.Zero, layerBlock = layoutLayerBlock)
        }
    }

    override fun ContentDrawScope.draw() {
        val isCyclic = (backdrop as? PrismalGlassLayer)?.isRecording == true
        if (isCyclic) {
            onDrawBehind?.invoke(this)
            onDrawSurface?.invoke(this)
            drawContent()
            onDrawFront?.invoke(this)
            return
        }

        if (!effectScope.size.isSpecified || effectScope.size != size || effectScope.density != density) {
            effectScope.size = size
            effectScope.density = density
            effectScope.fontScale = fontScale
            effectScope.layoutDirection = layoutDirection
            observeEffects()
        }

        onDrawBehind?.invoke(this)
        recordPrismalGlassLayer()
        drawPrismalGlassLayer()
        if (!isRenderEffectSupported() && effectScope.legacyFrostStrength > 0f) {
            drawRect(Color.White.copy(alpha = effectScope.legacyFrostStrength))
        }
        onDrawSurface?.invoke(this)
        drawContent()
        onDrawFront?.invoke(this)

        nestedGlassSource?.let { source ->
            capturePrismalLayer(node = this@DrawPrismalGlassNode, layer = source.graphicsLayer) {
                onDrawBehind?.invoke(this)
                drawPrismalGlassLayer()
                onDrawSurface?.invoke(this)
                onDrawFront?.invoke(this)
            }
            source.notifyContentRecorded()
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            if (backdrop.isCoordinatesDependent) {
                layoutCoordinates = coordinates
            } else {
                layoutCoordinates = null
            }
            nestedGlassSource?.layerCoordinates = coordinates
        }
    }

    override fun onObservedReadsChanged() {
        invalidateDraw()
        invalidateDrawCache()
    }

    fun invalidateDrawCache() {
        observeEffects()
    }

    private fun observeEffects() {
        observeReads {
            backdrop.readSamplingState()
            updateEffects()
        }
    }

    private fun updateEffects() {
        if (!effectScope.size.isSpecified) return

        val canDownsample = isRenderEffectSupported() && !isAGSLShaderSupported()
        effectScope.backdropScale = if (canDownsample) DownsampledBackdropScale else 1f
        effectScope.apply(effects)
        if (effectScope.backdropScale < 1f && (!effectScope.hasBlur || effectScope.requiresFullResolution)) {
            effectScope.backdropScale = 1f
            effectScope.apply(effects)
        }
        backdropScale = effectScope.backdropScale
        padding = effectScope.padding
        if (isRenderEffectSupported()) {
            graphicsLayer?.renderEffect = effectScope.renderEffect
        } else {
            graphicsLayer?.renderEffect = null
        }
    }

    override fun onAttach() {
        val graphicsContext = requireGraphicsContext()
        graphicsLayer = graphicsContext.createGraphicsLayer()
        observeEffects()
    }

    override fun onDetach() {
        val graphicsContext = requireGraphicsContext()
        graphicsLayer?.let { layer ->
            graphicsContext.releaseGraphicsLayer(layer)
            graphicsLayer = null
        }
        effectScope.reset()
        layoutCoordinates = null
        nestedGlassSource?.layerCoordinates = null
    }
}

private const val DownsampledBackdropScale = 0.5f
