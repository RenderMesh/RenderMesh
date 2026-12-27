package io.github.micheanl.rendermesh.render

import com.mojang.blaze3d.platform.Lighting
import com.mojang.blaze3d.vertex.PoseStack
import io.github.micheanl.rendermesh.ModelDsl
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.util.LightCoordsUtil
import org.joml.Matrix3x2f
import org.joml.Matrix3x2fc
import org.joml.Matrix4f
import org.joml.Vector3f

inline fun GuiGraphicsExtractor.model(
    renderer: ModelRenderer, x: Int, y: Int, width: Int, height: Int, configure: GuiModel.() -> Unit = {},
) {
    require(width > 0 && height > 0)
    val preview = GuiModel(renderer, this, x, y, width, height)
    if (preview.bounds() == null) return
    preview.configure()
    preview.submit(this)
}

@ModelDsl
class GuiModel @PublishedApi internal constructor(
    internal val renderer: ModelRenderer, graphics: GuiGraphicsExtractor,
    private val x: Int, private val y: Int, width: Int, height: Int,
) : PictureInPictureRenderState {
    private val right = Math.addExact(x, width)
    private val bottom = Math.addExact(y, height)
    private val pose = Matrix3x2f(graphics.pose())
    private val clip = graphics.scissorStack.peek()
    private val bounds = PictureInPictureRenderState.getBounds(x, y, right, bottom, pose, clip)
    private val sphere = renderer.geometry.mesh.bounds
    val center = Vector3f(sphere.x, sphere.y, sphere.z)
    val transform = Matrix4f()
    var scale = minOf(width, height) * 0.45f / maxOf(sphere.radius, 1e-6f)
    var tint = -1
    var light = LightCoordsUtil.FULL_BRIGHT
    var overlay = OverlayTexture.NO_OVERLAY
    var part: Int? = null

    override fun x0() = x
    override fun y0() = y
    override fun x1() = right
    override fun y1() = bottom
    override fun scale() = scale
    override fun pose(): Matrix3x2fc = pose
    override fun bounds(): ScreenRectangle? = bounds
    override fun scissorArea(): ScreenRectangle? = clip

    @PublishedApi
    internal fun submit(graphics: GuiGraphicsExtractor) {
        if (tint ushr 24 == 0) return
        require(scale > 0f && scale.isFinite() && center.isFinite && transform.isAffine && transform.isFinite)
        part?.let { require(it in renderer.parts.indices) }
        graphics.guiRenderState.addPicturesInPictureState(this)
    }
}

internal class GuiModelRenderer : PictureInPictureRenderer<GuiModel>() {
    override fun getRenderStateClass() = GuiModel::class.java
    override fun getTextureLabel() = "rendermesh"
    override fun getTranslateY(height: Int, scale: Int) = height * 0.5f

    override fun renderToTexture(state: GuiModel, poses: PoseStack, collector: SubmitNodeCollector) {
        if (state.renderer.geometry.isClosed) return
        Minecraft.getInstance().gameRenderer.lighting().setupFor(Lighting.Entry.ENTITY_IN_UI)
        poses.scale(1f, -1f, -1f)
        poses.mulPose(state.transform)
        poses.translate(-state.center.x, -state.center.y, -state.center.z)
        val part = state.part
        if (part == null) state.renderer.submit(collector, poses, state.light, state.overlay, state.tint)
        else state.renderer.submitPart(part, collector, poses, state.light, state.overlay, state.tint)
    }
}
