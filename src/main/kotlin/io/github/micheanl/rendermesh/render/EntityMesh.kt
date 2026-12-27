package io.github.micheanl.rendermesh.render

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.pipeline.IndexType
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import io.github.micheanl.rendermesh.compat.InstanceBinding
import io.github.micheanl.rendermesh.compat.IrisLoader
import io.github.micheanl.rendermesh.ffm.EntityDrawPlan
import io.github.micheanl.rendermesh.ffm.EntityVertices
import io.github.micheanl.rendermesh.ffm.InstancePlan
import io.github.micheanl.rendermesh.ffm.copySegment
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.render.animation.DeformationAtlas
import io.github.micheanl.rendermesh.render.animation.EntityPose
import io.github.micheanl.rendermesh.render.animation.GpuPoseCache
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.material.LayerBatch
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.resource.closeInReverse
import io.github.micheanl.rendermesh.scene.ModelBatch
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import net.fabricmc.fabric.api.client.rendering.v1.FabricOrderedSubmitNodeCollector
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhases
import net.minecraft.client.renderer.StagedVertexBuffer.ExecuteInfo
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.util.LightCoordsUtil
import org.joml.Matrix4f
import org.joml.Matrix4fc

internal class EntityGeometry(private val resources: GpuResources) {
    lateinit var indices: GpuBuffer
        private set
    class Range(val type: RenderType, val first: Int, val count: Int, val solid: Boolean)
    lateinit var ranges: List<Range>
        private set
    class Detail(val indices: GpuBuffer, val counts: IntArray, val error: Float)
    private var candidates: ByteBuffer? = null
    private var reduction: CompletableFuture<EntityVertices.Detail?>? = null
    private var reduced: Detail? = null
    private var vertices: EntityVertices? = null
    private var template: EntityPose.Template? = null
    val mainProbe = InstanceBinding.Probe()
    val shadowProbe = InstanceBinding.Probe()

    fun template(geometry: EntityVertices): EntityPose.Template? = template ?: EntityPose.create(
        resources, geometry, OverlayTexture.NO_OVERLAY, LightCoordsUtil.FULL_BRIGHT,
    )?.also { template = it }

    fun detail(weights: ByteBuffer): Detail? {
        reduced?.let { return it }
        candidates?.let { data ->
            val packed = checkNotNull(vertices)
            val width = if (packed.shorts) Short.SIZE_BYTES else Int.SIZE_BYTES
            reduction = packed.reduce(weights, data, width, IntArray(ranges.size) { ranges[it].count })
            candidates = null
        }
        val pending = reduction ?: return null
        if (!pending.isDone) return null
        reduction = null
        val detail = pending.getNow(null) ?: return null
        val device = RenderSystem.getDevice()
        val buffer = resources.track(device.createBuffer({ "Entity detail indices" }, GpuBuffer.USAGE_INDEX, detail.indices))
        return Detail(buffer, detail.counts, detail.error).also { reduced = it }
    }

    fun prepare(mesh: GpuMesh, renderer: ModelRenderer, codes: ShortArray?, solidPart: (Int) -> Boolean): EntityVertices =
        vertices ?: resources.allocate {
            EntityVertices.prepare(renderer.geometry.mesh, renderer.parts, resources.track(Arena.ofShared()), mesh.dynamic?.data, codes) { packed, data, width ->
                ranges = buildList {
                    val binding = { i: Int -> renderer.renderType(i).takeUnless { it.hasBlending() } }
                    EntityDrawPlan.prepare(renderer.parts, data, width, binding) { i, first, count ->
                        val material = renderer.parts[i].material
                        if (material.alphaMode != AlphaMode.BLEND || material.baseColor.alpha != 0) {
                            add(Range(renderer.renderType(i), first, count, solidPart(i)))
                        }
                    }
                }
                val device = RenderSystem.getDevice()
                indices = resources.track(device.createBuffer({ "Entity indices" }, GpuBuffer.USAGE_INDEX, data))
                val source = renderer.geometry.mesh
                if (mesh.skin != null && !mesh.skin.extended && !mesh.skin.hasAdditionalWeights &&
                    mesh.dynamic == null && mesh.morphs == null && source.hasNormals && !packed.rebuildTangents &&
                    source.indexCount >= 12288 && renderer.parts.all { it.material.alphaMode == AlphaMode.OPAQUE } &&
                    ranges.all { it.solid } && ranges.sumOf { it.count } == source.indexCount) {
                    candidates = Arena.ofAuto().copySegment(MemorySegment.ofBuffer(data)).asByteBuffer()
                }
            }
        }.also { vertices = it }
}

internal class EntityMesh(
    private val mesh: GpuMesh, private val renderer: ModelRenderer, private val layers: LayerBatch?,
) : AutoCloseable {
    private val source = renderer.geometry.mesh
    private val entries = ArrayList<Entry>()
    private val shared = GpuResources()
    private val ranges get() = mesh.entities.ranges
    private val geometry by lazy(LazyThreadSafetyMode.NONE) { mesh.entities.prepare(mesh, renderer, layers?.entityCodes, ::solidPart) }
    private val orderedRows by lazy(LazyThreadSafetyMode.NONE) {
        geometry.orderedRows(renderer.parts, GpuPoseCache.WIDTH, ::solidPart)
    }
    private val mainInstances by lazy(LazyThreadSafetyMode.NONE) { shared.track(EntityInstances()) }
    private val shadowInstances by lazy(LazyThreadSafetyMode.NONE) { shared.track(EntityInstances()) }
    fun solidPart(index: Int): Boolean {
        val material = renderer.parts[index].material
        return material.alphaMode != AlphaMode.BLEND && !material.hasTransmission && !renderer.renderType(index).hasBlending()
    }

    private val solid by lazy(LazyThreadSafetyMode.NONE) { renderer.parts.indices.any(::solidPart) }
    val hasOrderedParts by lazy(LazyThreadSafetyMode.NONE) {
        renderer.parts.indices.any { i ->
            val material = renderer.parts[i].material
            !solidPart(i) && (material.alphaMode != AlphaMode.BLEND || material.baseColor.alpha != 0)
        }
    }
    private val skin by lazy(LazyThreadSafetyMode.NONE) {
        EntityInstances.Skin(
            geometry, checkNotNull(source.weights), checkNotNull(mesh.skin).pose.skeleton.size,
            !source.hasNormals || geometry.rebuildTangents, checkNotNull(mesh.skin).layout.influences == 1,
        )
    }
    private val complex = mesh.dynamic != null || mesh.morphs != null ||
        mesh.skin?.extended == true || mesh.skin?.hasAdditionalWeights == true
    private val atlas by lazy(LazyThreadSafetyMode.NONE) {
        shared.track(DeformationAtlas(geometry.count, mesh.morphs?.hasAttributes == true))
    }
    private val deformed get() = complex || mesh.skin?.pose?.devicePose != null
    private val mainPoses by lazy(LazyThreadSafetyMode.NONE) { shared.track(EntityInstances(skin)) }
    private val shadowPoses by lazy(LazyThreadSafetyMode.NONE) { shared.track(EntityInstances(skin)) }
    private val mainSurfaces by lazy(LazyThreadSafetyMode.NONE) { shared.track(EntityInstances(atlas = atlas)) }
    private val shadowSurfaces by lazy(LazyThreadSafetyMode.NONE) { shared.track(EntityInstances(atlas = atlas)) }
    val canSharePoseMesh: Boolean
        get() = source.trianglesOnly && solid && (deformed || mesh.skin?.active == true)

    private var reducedMain = false
    private var reducedShadow = false
    private var frame = 0L
    private var bytes = 0L
    private var layout: VertexFormat? = null
    private var animated = false
    private var poser: EntityPose? = null

    private class Entry(
        val light: Int, val tint: Int, val vertices: GpuBuffer, val animated: Boolean, val draws: Array<ExecuteInfo>,
        var last: Long, private val resources: GpuResources,
    ) : AutoCloseable {
        val size = vertices.size()
        var detail: Array<ExecuteInfo>? = null
        var combined: ExecuteInfo? = null
        var poseRevision = -1L
        var morphRevision = -1L
        var surfaceRevision = -1L
        var partial = false
        override fun close() = resources.close()
    }

    fun begin(): Boolean {
        if (!source.trianglesOnly) return false
        ++frame
        for (i in entries.lastIndex downTo 0) {
            val entry = entries[i]
            if (frame - entry.last <= 2) continue
            bytes -= entry.size
            entries.removeAt(i).close()
        }
        animated = mesh.dynamic != null || mesh.skin?.active == true || (mesh.morphs?.weights?.activeCount ?: 0) > 0
        if (source.indexCount > Int.MAX_VALUE / EntityVertices.STRIDE) return false
        val format = renderer.renderType(0).format()
        if (format === layout) return true
        if (format.vertexSize != EntityVertices.STRIDE || format.getElement("iris_Entity")?.offset() != 36 ||
            format.getElement("mc_midTexCoord")?.offset() != 44 || format.getElement("at_tangent")?.offset() != 52 ||
            renderer.parts.indices.any { renderer.renderType(it).format() != format }
        ) return false
        layout = format
        return true
    }

    fun probe(shadow: Boolean) = if (shadow) mesh.entities.shadowProbe else mesh.entities.mainProbe

    fun submitInstances(
        collector: FabricOrderedSubmitNodeCollector, plan: InstancePlan, first: Int, count: Int,
        transform: Matrix4fc, light: Int, tint: Int, shadow: Boolean, batches: List<ModelBatch>? = null,
    ): Boolean {
        if (!solid || plan.compatible(first) == 0) return false
        val instances = if (batches != null) {
            if (!probe(shadow).ready) return false
            if (deformed) {
                val template = template() ?: return false
                if (!atlas.prepare(template, plan, batches, first, count, light, tint)) return false
                if (shadow) shadowSurfaces else mainSurfaces
            } else if (shadow) shadowPoses else mainPoses
        } else if (shadow) shadowInstances else mainInstances
        if (!instances.capture(plan, first, count, transform, batches)) return false
        val entry = resolve(light, tint, animated && batches == null) ?: return false
        val detail = if (plan.pixelError > 0f && batches != null && !deformed) {
            mesh.entities.detail(checkNotNull(source.weights))
        } else null
        val reduced = detail != null && batches != null &&
            plan.detail(first, count, detail.error, if (shadow) reducedShadow else reducedMain) { index, buffer ->
                val skin = batches[index].mesh.skin ?: return@detail false
                val box = skin.currentBounds ?: return@detail false
                val start = buffer.position()
                buffer.put(start, box, 0, 24).position(start + 24).putFloat(skin.maxScale)
                true
            }
        if (shadow) reducedShadow = reduced else reducedMain = reduced
        val draws = if (reduced) reducedDraws(entry, checkNotNull(detail)) else entry.draws
        for (i in draws.indices) {
            if (!ranges[i].solid) continue
            val draw = EntityFeature.Draw(ranges[i].type, transform, draws[i], 0f, instances)
            collector.submitCustom(SubmitRenderPhases.SOLID, draw)
        }
        return true
    }

    private fun reducedDraws(entry: Entry, detail: EntityGeometry.Detail): Array<ExecuteInfo> {
        entry.detail?.let { return it }
        val type = if (geometry.shorts) IndexType.SHORT else IndexType.INT
        var first = 0
        return Array(ranges.size) { i ->
            val count = detail.counts[i]
            val draw = ExecuteInfo(entry.vertices, detail.indices, type, 0, first, count, PrimitiveTopology.TRIANGLES)
            first += count
            draw
        }.also { entry.detail = it }
    }

    private fun resolve(light: Int, tint: Int, posed: Boolean, orderedOnly: Boolean = false): Entry? {
        val entry = entries.firstOrNull { it.light == light && it.tint == tint && it.animated == posed }
            ?: upload(light, tint, posed) ?: return null
        if (entry.animated && !animate(entry, orderedOnly)) return null
        entry.last = frame
        return entry
    }

    fun submit(
        collector: FabricOrderedSubmitNodeCollector, transform: Matrix4fc, distance: Float, light: Int, tint: Int,
        probe: InstanceBinding.Probe? = null, orderedOnly: Boolean = false, shadow: Boolean = false,
    ): Boolean {
        val entry = resolve(light, tint, animated, orderedOnly) ?: return false
        probe?.start(ranges.count { it.solid })
        val pose = Matrix4f(transform)
        val sections = ranges
        if (layers?.entityCodes != null && !orderedOnly && probe == null &&
            layout?.getElement("iris_Entity")?.format() == GpuFormat.RGBA16_UINT &&
            IrisLoader.supportsLayers(sections.first().type, shadow)) {
            val buffers = entry.combined ?: ExecuteInfo(entry.vertices, mesh.entities.indices, entry.draws.first().indexType(),
                0, 0, source.indexCount, PrimitiveTopology.TRIANGLES).also { entry.combined = it }
            val draw = EntityFeature.Draw(sections.first().type, pose, buffers, distance, layers = layers.view)
            collector.submitCustom(SubmitRenderPhases.SOLID, draw)
            return true
        }
        for (i in entry.draws.indices) {
            val section = sections[i]
            if (orderedOnly && section.solid) continue
            val type = section.type
            val draw = EntityFeature.Draw(type, pose, entry.draws[i], distance, probe = if (section.solid) probe else null)
            if (type.hasBlending()) collector.submitCustom(SubmitRenderPhases.TRANSLUCENT_MODELS, draw)
            else collector.submitCustom(SubmitRenderPhases.SOLID, draw)
        }
        return true
    }

    private fun animate(entry: Entry, orderedOnly: Boolean): Boolean {
        val pose = mesh.skin?.pose?.revision ?: 0L
        val morph = mesh.morphs?.weights?.revision ?: 0L
        val surface = mesh.dynamic?.data?.revision ?: 0L
        if (entry.poseRevision == pose && entry.morphRevision == morph && entry.surfaceRevision == surface &&
            (orderedOnly || !entry.partial)) return true
        val cache = if (mesh.skin?.active == true || (mesh.morphs?.weights?.activeCount ?: 0) > 0) {
            mesh.preparePose(1, force = true) ?: return false
        } else null
        val rows = if (orderedOnly) orderedRows else null
        checkNotNull(poser).write(entry.vertices, cache, entry.light, entry.tint, rows)
        entry.partial = rows != null
        entry.poseRevision = pose
        entry.morphRevision = morph
        entry.surfaceRevision = surface
        return true
    }

    private fun template(): EntityPose? = poser ?: mesh.entities.template(geometry)?.let {
        EntityPose(mesh, it).also { pose -> poser = pose }
    }

    private fun upload(light: Int, tint: Int, animated: Boolean): Entry? {
        if (entries.size >= MAX_VARIANTS) return null
        val packed = geometry
        val size = if (animated) template()?.bytes ?: return null else packed.count.toLong() * EntityVertices.STRIDE
        if (entries.isNotEmpty() && bytes + size > MAX_BYTES) return null
        val device = RenderSystem.getDevice()
        val resources = GpuResources()
        return resources.allocate {
            val vertices = resources.track(if (animated) {
                device.createBuffer({ "Posed entity vertices" }, GpuBuffer.USAGE_VERTEX or GpuBuffer.USAGE_COPY_DST, size)
            } else Arena.ofConfined().use { arena ->
                val data = packed.pack(arena, light, tint, OverlayTexture.NO_OVERLAY, LightCoordsUtil.FULL_BRIGHT, false)
                device.createBuffer({ "Entity vertices" }, GpuBuffer.USAGE_VERTEX, data.vertices)
            })
            val type = if (packed.shorts) IndexType.SHORT else IndexType.INT
            val draws = Array(ranges.size) {
                val range = ranges[it]
                ExecuteInfo(vertices, mesh.entities.indices, type, 0, range.first, range.count, PrimitiveTopology.TRIANGLES)
            }
            Entry(light, tint, vertices, animated, draws, frame, resources).also {
                bytes += it.size
                entries.add(it)
            }
        }
    }

    override fun close() {
        shared.use { closeInReverse(entries) }
        entries.clear()
        bytes = 0
    }

    private companion object {
        const val MAX_VARIANTS = 16
        const val MAX_BYTES = 64L * 1024 * 1024
    }
}
