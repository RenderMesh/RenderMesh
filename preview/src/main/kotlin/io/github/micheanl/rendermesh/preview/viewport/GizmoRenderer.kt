package io.github.micheanl.rendermesh.preview.viewport

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.renderpearl.api.textures.FilterMode
import io.github.micheanl.rendermesh.preview.scene.Tool
import io.github.micheanl.rendermesh.preview.ui.EditorCanvas
import io.github.micheanl.rendermesh.render.ModelRenderer
import java.util.IdentityHashMap
import kotlin.math.ceil
import kotlin.math.round
import kotlin.math.sqrt
import net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.state.gui.BlitRenderState
import net.minecraft.client.renderer.state.gui.GuiRenderState
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState
import org.joml.Matrix3x2f
import org.joml.Matrix3x2fc
import org.joml.Matrix4f
import org.joml.Matrix4fc

internal class GizmoProjection(pose: Matrix3x2fc, guiScale: Int, axes: Matrix4fc, cx: Double, cy: Double) {
    val model = Matrix4f(axes)
    val pose = Matrix3x2f(pose).translate(cx.toFloat(), cy.toFloat())
    val scale: Float
    val radius: Int

    init {
        fun squared(x: Float, y: Float, z: Float) = x * x + y * y + z * z
        val extent = sqrt(maxOf(
            squared(axes.m00(), axes.m10(), axes.m20()),
            squared(axes.m01(), axes.m11(), axes.m21()),
            squared(axes.m02(), axes.m12(), axes.m22()),
        )) * 1.08f + 4f
        val half = maxOf(128f, ceil(extent / 64f) * 64f)
        val limit = 960 / guiScale / 2 * 2
        scale = minOf(pose.m00() * 2f, limit / half)
        radius = minOf(limit, ceil(half * scale / 2f).toInt() * 2)

        val x = round(this.pose.m20() * guiScale) / guiScale
        val y = round(this.pose.m21() * guiScale) / guiScale
        model.m30((this.pose.m20() - x) / pose.m00()).m31((y - this.pose.m21()) / pose.m11())
        this.pose.setTranslation(x, y).scale(1f / scale)
    }
}

internal class GizmoRenderer : AutoCloseable {
    private val models = IdentityHashMap<GizmoMesh, ModelRenderer>()

    fun draw(c: EditorCanvas, shape: GizmoMesh, transform: Matrix4fc, cx: Double, cy: Double, selected: Int) {
        val g = c.g ?: return
        val projection = GizmoProjection(g.pose(), Minecraft.getInstance().window.guiScale, transform, cx, cy)
        val r = projection.radius
        val clip = g.scissorStack.peek()
        val bounds = PictureInPictureRenderState.getBounds(-r, -r, r, r, projection.pose, clip) ?: return
        if (bounds.right() <= 0 || bounds.bottom() <= 0 || bounds.left() >= g.guiWidth() || bounds.top() >= g.guiHeight()) return
        val renderer = models.getOrPut(shape) { ModelRenderer.upload(shape.model) }
        g.guiRenderState.addPicturesInPictureState(GizmoState(renderer, shape.tool, projection, selected, shape.drawParts(transform, selected), clip, bounds))
    }

    override fun close() {
        models.values.forEach(ModelRenderer::close)
        models.clear()
    }

    companion object {
        fun register() = PictureInPictureRendererRegistry.register { GizmoPass() }
    }
}

private class GizmoState(
    val renderer: ModelRenderer, val tool: Tool, val projection: GizmoProjection, val selected: Int,
    val visible: Int, private val clip: ScreenRectangle?, private val bounds: ScreenRectangle,
) : PictureInPictureRenderState {
    override fun x0() = -projection.radius
    override fun y0() = -projection.radius
    override fun x1() = projection.radius
    override fun y1() = projection.radius
    override fun scale() = projection.scale
    override fun pose(): Matrix3x2fc = projection.pose
    override fun scissorArea() = clip
    override fun bounds() = bounds
}

private class GizmoPass : PictureInPictureRenderer<GizmoState>() {
    private var previous: GizmoProjection? = null
    private var tool: Tool? = null
    private var selected = -1
    private var visible = 0
    private val blit = object : GuiRenderState() {
        var source: BlitRenderState? = null
        override fun addBlitToCurrentLayer(state: BlitRenderState) { source = state }
    }

    override fun getRenderStateClass() = GizmoState::class.java
    override fun getTextureLabel() = "rendermesh_preview/gizmo"
    override fun getTranslateY(height: Int, scale: Int) = height * .5f

    override fun textureIsReadyToBlit(state: GizmoState) =
        tool == state.tool && selected == state.selected && visible == state.visible && previous?.scale == state.scale() &&
            previous?.model == state.projection.model && !state.renderer.geometry.isClosed

    override fun renderToTexture(state: GizmoState, poses: PoseStack, collector: SubmitNodeCollector) {
        previous = null
        val renderer = state.renderer
        if (renderer.geometry.isClosed) return
        poses.scale(1f, -1f, -1f)
        poses.mulPose(state.projection.model)
        for (i in renderer.parts.indices) {
            if (state.visible and (1 shl i) == 0) continue
            renderer.submitPart(i, collector, poses, tint = GizmoMesh.tint(i, state.selected),
                type = RenderTypes.beaconBeam(renderer.texture(i), false))
        }
        previous = state.projection
        tool = state.tool
        selected = state.selected
        visible = state.visible
    }

    override fun blitTexture(state: GizmoState, target: GuiRenderState) {
        super.blitTexture(state, blit)
        val source = checkNotNull(blit.source)
        blit.source = null
        val sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)
        val texture = TextureSetup.singleTexture(checkNotNull(source.textureSetup().texure0()), sampler)
        target.addBlitToCurrentLayer(BlitRenderState(
            source.pipeline(), texture, source.pose(), source.x0(), source.y0(), source.x1(), source.y1(),
            source.u0(), source.u1(), source.v0(), source.v1(), source.color(), source.scissorArea(), source.bounds(),
        ))
    }
}
