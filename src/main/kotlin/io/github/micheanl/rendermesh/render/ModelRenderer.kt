package io.github.micheanl.rendermesh.render

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelDisplay
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.material.MaterialFrames
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.compat.ShaderLoaders
import io.github.micheanl.rendermesh.render.texture.GpuTextures
import io.github.micheanl.rendermesh.render.texture.PbrUvMesh
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.geometry.PosedMesh
import io.github.micheanl.rendermesh.geometry.indexNames
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.entityColor
import net.minecraft.client.renderer.OrderedSubmitNodeCollector
import net.minecraft.client.renderer.SubmitNodeCollector.CustomGeometryRenderer
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.Identifier
import net.minecraft.util.ARGB
import net.minecraft.util.LightCoordsUtil
import net.minecraft.world.item.ItemDisplayContext
import org.joml.Matrix4fc

class ModelRenderer private constructor(
    internal val model: Model,
    val state: ModelState,
    private val resources: GpuResources,
    images: Array<Identifier>, textures: GpuTextures, shared: GpuMesh? = null,
) : AutoCloseable {
    val geometry = resources.track(PosedMesh(model, state))
    val parts = state.materials?.parts ?: model.parts
    val namedParts by lazy(LazyThreadSafetyMode.NONE) { parts.indexNames() }
    private val transforms = model.display
    private val vertices = ModelVertices(geometry)
    private val initial = Array(parts.size) { i -> Layer(vertices, model.parts[i], images[i]) }
    private val frames = state.materials?.let { animation ->
        resources.track(MaterialFrames(animation, initial, RenderSystem::queueFencedTask) { sampled, owner ->
            val ids = ModelRenderer.images(model, textures, owner, shared, parts = sampled, initial = images)
            Array(sampled.size) { i ->
                if (sampled[i] === model.parts[i]) initial[i] else Layer(vertices, sampled[i], ids[i])
            }
        })
    }
    private val layers get() = frames?.current() ?: initial

    fun texture(part: Int): Identifier = layers[part].texture

    fun renderType(part: Int): RenderType = layers[part].type

    fun display(context: ItemDisplayContext): Matrix4fc? =
        displaySlots[context.ordinal]?.let { transforms[it] }

    @JvmOverloads
    fun submitItem(
        collector: OrderedSubmitNodeCollector, poses: PoseStack, context: ItemDisplayContext,
        light: Int = LightCoordsUtil.FULL_BRIGHT, overlay: Int = OverlayTexture.NO_OVERLAY, tint: Int = -1,
    ) {
        if (tint ushr 24 == 0) return
        poses.pushPose()
        try {
            val transform = display(context)
            if (transform == null) poses.translate(-0.5f, -0.5f, -0.5f) else poses.mulPose(transform)
            submit(collector, poses, light, overlay, tint)
        } finally {
            poses.popPose()
        }
    }

    @JvmOverloads
    fun submit(
        collector: OrderedSubmitNodeCollector,
        poses: PoseStack,
        light: Int = LightCoordsUtil.FULL_BRIGHT,
        overlay: Int = OverlayTexture.NO_OVERLAY,
        tint: Int = -1,
    ) {
        if (tint ushr 24 == 0) return
        geometry.prepare()
        for (layer in layers) layer.submit(collector, poses, light, overlay, tint)
    }

    @JvmOverloads
    fun submitPart(
        name: String, collector: OrderedSubmitNodeCollector, poses: PoseStack,
        light: Int = LightCoordsUtil.FULL_BRIGHT, overlay: Int = OverlayTexture.NO_OVERLAY, tint: Int = -1,
    ) {
        if (tint ushr 24 == 0) return
        val selection = namedParts.getValue(name)
        geometry.prepare()
        val current = layers
        for (i in selection.indices) current[selection[i]].submit(collector, poses, light, overlay, tint)
    }

    @JvmOverloads
    fun submitPart(
        part: Int, collector: OrderedSubmitNodeCollector, poses: PoseStack,
        light: Int = LightCoordsUtil.FULL_BRIGHT, overlay: Int = OverlayTexture.NO_OVERLAY, tint: Int = -1,
        type: RenderType = layers[part].typeFor(tint),
    ) {
        if (tint ushr 24 == 0) return
        geometry.prepare()
        layers[part].submit(collector, poses, light, overlay, tint, type)
    }

    @JvmOverloads
    fun draw(
        part: Int, pose: PoseStack.Pose, output: VertexConsumer,
        light: Int = LightCoordsUtil.FULL_BRIGHT, overlay: Int = OverlayTexture.NO_OVERLAY, tint: Int = -1,
        topology: PrimitiveTopology = renderType(part).primitiveTopology(),
    ) {
        geometry.prepare()
        layers[part].draw(pose, output, light, overlay, tint, topology)
    }

    override fun close() {
        RenderSystem.assertOnRenderThread()
        resources.close()
    }

    private class Layer(vertices: ModelVertices, part: MeshPart, val texture: Identifier) {
        private val primitive = part.topology
        private val material = part.material
        private val data = vertices.range(part)
        private val color = if (data.linearVertices) -1 else material.entityColor().argb
        private val blended = material.alphaMode == AlphaMode.BLEND || material.hasTransmission
        val type: RenderType = when {
            primitive == Topology.POINTS -> RenderTypes.debugPoint()
            primitive == Topology.LINES -> if (blended) RenderTypes.linesTranslucent() else RenderTypes.lines()
            blended -> translucent()
            material.doubleSided -> RenderTypes.entityCutout(texture)
            material.alphaMode == AlphaMode.MASK -> RenderTypes.entityCutoutCull(texture)
            else -> RenderTypes.entitySolid(texture)
        }
        private val faded by lazy(LazyThreadSafetyMode.NONE) {
            when (primitive) {
                Topology.POINTS -> type
                Topology.LINES -> RenderTypes.linesTranslucent()
                Topology.TRIANGLES -> translucent()
            }
        }
        private val fullBright = CustomGeometryRenderer { pose, output ->
            draw(pose, output, LightCoordsUtil.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, -1, type.primitiveTopology())
        }

        private fun translucent() = if (material.doubleSided) RenderTypes.entityTranslucent(texture)
            else RenderTypes.entityTranslucentCull(texture)

        fun typeFor(tint: Int): RenderType = if (tint ushr 24 < 255 && !blended) faded else type

        fun submit(
            collector: OrderedSubmitNodeCollector, poses: PoseStack, light: Int, overlay: Int, tint: Int,
            renderType: RenderType = typeFor(tint),
        ) {
            if (tint ushr 24 == 0 || material.transparent && material.alphaMode == AlphaMode.BLEND) return
            val renderer = if (tint == -1 && overlay == OverlayTexture.NO_OVERLAY && light == LightCoordsUtil.FULL_BRIGHT &&
                renderType === type) fullBright else CustomGeometryRenderer { pose, output ->
                draw(pose, output, light, overlay, tint, renderType.primitiveTopology())
            }
            collector.submitCustomGeometry(poses, renderType, renderer)
        }

        fun draw(
            pose: PoseStack.Pose, output: VertexConsumer, light: Int, overlay: Int, tint: Int, topology: PrimitiveTopology,
        ) {
            data.draw(pose, output, if (material.unlit) LightCoordsUtil.FULL_BRIGHT else light, overlay,
                if (tint == -1) color else ARGB.multiply(color, tint), topology)
        }
    }

    companion object {
        private val displaySlots = ItemDisplayContext.entries.map { context ->
            ModelDisplay.entries.find { it.key == context.serializedName }
        }.toTypedArray()

        internal fun images(
            model: Model, textures: GpuTextures, resources: GpuResources, shared: GpuMesh? = null, entityCodes: ShortArray? = null,
            parts: List<MeshPart> = model.parts, initial: Array<Identifier>? = null,
        ): Array<Identifier> = GpuResources().use { temporary ->
            val pbr = ShaderLoaders.materialLoaders.isNotEmpty()
            val secondary = parts.any {
                val material = it.material
                material.secondaryUv != null && (material.hasTransmission || pbr && material.shaderSurface != null)
            }
            val uvMesh = if (secondary) PbrUvMesh(model, shared, temporary, parts) else null
            val images = ModelTextures(textures, resources, uvMesh, entityCodes, initial != null)
            Array(parts.size) { i ->
                val material = parts[i].material
                val original = model.parts[i].material
                if (initial != null && material.reusesEntityTexture(original, pbr)) initial[i] else images[i, material].id
            }
        }

        @JvmStatic
        @JvmOverloads
        fun upload(model: Model, state: ModelState = model.newState()): ModelRenderer {
            require(model.isRenderable) { "This model contains no drawable geometry" }
            RenderSystem.assertOnRenderThread()
            val resources = GpuResources()
            val textures = GpuTextures(resources)
            return resources.allocate { ModelRenderer(model, state, resources, images(model, textures, resources), textures) }
        }

        internal fun shared(
            model: Model, state: ModelState, mesh: GpuMesh, images: Array<Identifier>, textures: GpuTextures,
        ): ModelRenderer {
            val resources = mesh.resources.track(GpuResources())
            return ModelRenderer(model, state, resources, images, textures, mesh)
        }
    }
}
