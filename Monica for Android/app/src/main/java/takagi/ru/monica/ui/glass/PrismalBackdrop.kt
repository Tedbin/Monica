package takagi.ru.monica.ui.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.DefaultCameraDistance
import androidx.compose.ui.graphics.DefaultShadowColor
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * CompositionLocal providing ambient glass backdrop to nested composables.
 */
val LocalGlassBackdrop = staticCompositionLocalOf<PrismalBackdrop?> { null }

/**
 * Backdrop that records the on-screen page content (plus the ambient aurora) so chrome
 * floating above it can blur what is actually scrolling underneath. Only provide this
 * around siblings of the recorded content; providing it to content that is itself
 * recorded would make the glass sample its own output.
 */
val LocalGlassContentBackdrop = staticCompositionLocalOf<PrismalBackdrop?> { null }

/**
 * Backdrop intended for consumers that render in a separate window (popup menus, dialogs).
 * Sampling a layer from another window is only safe when the consumer is not part of the
 * recorded content, which is why this is kept separate from [LocalGlassContentBackdrop].
 */
val LocalGlassMenuBackdrop = staticCompositionLocalOf<PrismalBackdrop?> { null }

/**
 * A pixel source sampled by glass surfaces through [drawPrismalGlass].
 */
interface PrismalBackdrop {

    val isCoordinatesDependent: Boolean

    fun readSamplingState() {}

    fun DrawScope.drawPrismalGlass(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)? = null
    )
}

private val DefaultOnDraw: ContentDrawScope.() -> Unit = { drawContent() }

/**
 * Remembers a layer-backed [PrismalBackdrop] that records composable content via [prismalGlassLayer].
 */
@Composable
fun rememberPrismalGlassLayer(
    graphicsLayer: GraphicsLayer = rememberGraphicsLayer(),
    onDraw: ContentDrawScope.() -> Unit = DefaultOnDraw
): PrismalGlassLayer {
    return remember(graphicsLayer, onDraw) {
        PrismalGlassLayer(graphicsLayer, onDraw)
    }
}

/**
 * Layer-backed [PrismalBackdrop] created by [rememberPrismalGlassLayer].
 */
@Stable
class PrismalGlassLayer internal constructor(
    val graphicsLayer: GraphicsLayer,
    internal val onDraw: ContentDrawScope.() -> Unit
) : PrismalBackdrop {

    override val isCoordinatesDependent: Boolean = true

    internal var isRecording: Boolean = false

    internal var layerCoordinates: LayoutCoordinates? by mutableStateOf(null)

    private var contentVersion by mutableIntStateOf(0)

    private var inverseLayerScope: PrismalLayerTransformScope? = null

    internal fun notifyContentRecorded() {
        if (!needsGlassLayerRefresh()) return
        Snapshot.withoutReadObservation { contentVersion++ }
    }

    override fun readSamplingState() {
        layerCoordinates
    }

    override fun DrawScope.drawPrismalGlass(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?
    ) {
        if (isRecording) {
            // Anti-recursion: Never draw this backdrop if it is currently recording
            return
        }
        if (needsGlassLayerRefresh()) contentVersion
        val coordinates = coordinates ?: return
        val layerCoordinates = layerCoordinates
        withTransform({
            if (layerBlock != null) {
                with(obtainPrismalLayerTransformScope()) { inverseTransform(density, layerBlock) }
            }
            if (layerCoordinates != null) {
                val offset =
                    try {
                        layerCoordinates.localPositionOf(coordinates)
                    } catch (_: Exception) {
                        coordinates.positionInWindow() - layerCoordinates.positionInWindow()
                    }
                translate(-offset.x, -offset.y)
            }
        }) {
            drawLayer(graphicsLayer)
        }
    }

    private fun obtainPrismalLayerTransformScope(): PrismalLayerTransformScope {
        return inverseLayerScope?.apply { reset() }
            ?: PrismalLayerTransformScope().also { inverseLayerScope = it }
    }
}

/**
 * Records this composable's drawn content into [backdrop] so glass surfaces can sample it.
 */
fun Modifier.prismalGlassLayer(backdrop: PrismalGlassLayer): Modifier =
    this then PrismalGlassLayerElement(backdrop)

private class PrismalGlassLayerElement(
    val backdrop: PrismalGlassLayer
) : ModifierNodeElement<PrismalGlassLayerNode>() {

    override fun create(): PrismalGlassLayerNode {
        return PrismalGlassLayerNode(backdrop)
    }

    override fun update(node: PrismalGlassLayerNode) {
        if (node.backdrop != backdrop) {
            node.backdrop.layerCoordinates = null
            node.backdrop = backdrop
        }
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "prismalGlassLayer"
        properties["backdrop"] = backdrop
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PrismalGlassLayerElement) return false
        return backdrop == other.backdrop
    }

    override fun hashCode(): Int = backdrop.hashCode()
}

private class PrismalGlassLayerNode(
    var backdrop: PrismalGlassLayer
) : DrawModifierNode, GlobalPositionAwareModifierNode, Modifier.Node() {

    override fun ContentDrawScope.draw() {
        drawContent()
        if (backdrop.isRecording) return
        try {
            backdrop.isRecording = true
            capturePrismalLayer(this@PrismalGlassLayerNode, backdrop.graphicsLayer) {
                backdrop.onDraw(this@draw)
            }
        } finally {
            backdrop.isRecording = false
        }
        backdrop.notifyContentRecorded()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            val wasUnset = backdrop.layerCoordinates == null
            backdrop.layerCoordinates = coordinates
            if (wasUnset) {
                invalidateDraw()
            }
        }
    }

    override fun onDetach() {
        backdrop.layerCoordinates = null
    }
}

internal fun DrawScope.capturePrismalLayer(
    node: DelegatableNode,
    layer: GraphicsLayer,
    size: IntSize = this.size.toIntSize(),
    block: DrawScope.() -> Unit
) {
    val density = node.requireDensity()
    layer.record(size) {
        val prevDensity = drawContext.density
        drawContext.density = density
        try {
            this.block()
        } finally {
            drawContext.density = prevDensity
        }
    }
}

internal class PrismalLayerTransformScope : GraphicsLayerScope {

    override var size: Size = Size.Unspecified
    override var density: Float = 1f
    override var fontScale: Float = 1f

    override var scaleX: Float = 1f
    override var scaleY: Float = 1f
    override var alpha: Float = 0f
    override var translationX: Float = 0f
    override var translationY: Float = 0f
    override var shadowElevation: Float = 0f
    override var ambientShadowColor: Color = DefaultShadowColor
    override var spotShadowColor: Color = DefaultShadowColor
    override var rotationX: Float = 0f
    override var rotationY: Float = 0f
    override var rotationZ: Float = 0f
    override var cameraDistance: Float = DefaultCameraDistance
    override var transformOrigin: TransformOrigin = TransformOrigin.Center
    override var shape: Shape = RectangleShape
    override var clip: Boolean = false
    override var renderEffect: RenderEffect? = null
    override var compositingStrategy: CompositingStrategy = CompositingStrategy.Auto

    private var matrix: Matrix? = null

    fun DrawTransform.inverseTransform(
        density: Density,
        layerBlock: GraphicsLayerScope.() -> Unit
    ) {
        this@PrismalLayerTransformScope.size = size
        this@PrismalLayerTransformScope.density = density.density
        fontScale = density.fontScale

        layerBlock()

        inverseTransformAtTopLeft(
            rotationZ = rotationZ,
            scaleX = scaleX,
            scaleY = scaleY
        )
    }

    fun reset() {
        size = Size.Unspecified
        density = 1f
        fontScale = 1f

        scaleX = 1f
        scaleY = 1f
        alpha = 1f
        translationX = 0f
        translationY = 0f
        shadowElevation = 0f
        ambientShadowColor = DefaultShadowColor
        spotShadowColor = DefaultShadowColor
        rotationX = 0f
        rotationY = 0f
        rotationZ = 0f
        cameraDistance = DefaultCameraDistance
        transformOrigin = TransformOrigin.Center
        shape = RectangleShape
        clip = false
        renderEffect = null
        compositingStrategy = CompositingStrategy.Auto

        matrix = null
    }

    private fun DrawTransform.inverseTransformAtTopLeft(
        rotationZ: Float = 0f,
        scaleX: Float = 1f,
        scaleY: Float = 1f
    ) {
        if (rotationZ == 0f) {
            if (scaleX != 0f && scaleY != 0f) {
                scale(1f / scaleX, 1f / scaleY, Offset.Zero)
            }
            return
        }

        val matrix = matrix ?: Matrix().also { matrix = it }
        if (matrix.values.size < 16) return

        val rz = rotationZ * (PI / 180.0)
        val rsz = sin(rz).toFloat()
        val rcz = cos(rz).toFloat()

        val a00 = rcz * scaleX
        val a01 = rsz * scaleY
        val a10 = -rsz * scaleX
        val a11 = rcz * scaleY

        val det = a00 * a11 - a01 * a10
        if (det == 0f) return
        val invDet = 1f / det
        matrix[0, 0] = a11 * invDet
        matrix[0, 1] = -a01 * invDet
        matrix[1, 0] = -a10 * invDet
        matrix[1, 1] = a00 * invDet

        transform(matrix)
    }
}

/**
 * Convenient wrapper composable that sets up a [PrismalGlassLayer], provides it via [LocalGlassBackdrop],
 * and marks the background content to be sampled by any glass surface inside [content].
 */
@Composable
fun GlassBackdropProvider(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.(backdrop: PrismalGlassLayer) -> Unit
) {
    val backdrop = rememberPrismalGlassLayer()
    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
        Box(modifier = modifier) {
            content(backdrop)
        }
    }
}

/** Empty fallback backdrop when none is provided. */
fun emptyGlassSource(): PrismalBackdrop = EmptyGlassBackdrop

private object EmptyGlassBackdrop : PrismalBackdrop {
    override val isCoordinatesDependent: Boolean = false
    override fun DrawScope.drawPrismalGlass(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?
    ) {}
}
