package io.github.micheanl.rendermesh.scene

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import io.github.micheanl.rendermesh.camera.renderProjection
import io.github.micheanl.rendermesh.ffm.InstancePlan
import net.minecraft.client.renderer.MappableRingBuffer
import net.minecraft.client.renderer.state.level.CameraRenderState
import org.joml.Matrix4f
import org.joml.Matrix4fc

internal class InstanceStream : AutoCloseable {
    val plan = InstancePlan()
    private var ring: MappableRingBuffer? = null
    private var capacity = 0
    private var texelBuffer = false
    val sorted = ArrayList<ModelInstance>()
    var baseInstance = false
        private set
    var visibleCount = 0
        private set
    var refractionLod = -1f
        private set
    var sortTranslucent = false
        private set
    var sortGlass = false
        private set
    lateinit var buffer: GpuBufferSlice
        private set

    fun prepare(models: List<ModelBatch>, camera: CameraRenderState, sort: Boolean) {
        val pos = camera.pos
        val fog = camera.fogData
        val start = if (fog.color.w == 0f) Double.POSITIVE_INFINITY
        else minOf(fog.environmentalStart, fog.renderDistanceStart).toDouble()
        prepare(models, camera.viewRotationMatrix, camera.renderProjection, pos.x, pos.y, pos.z, sort, start, false)
    }

    fun prepare(
        models: List<ModelBatch>, view: Matrix4f, projection: Matrix4fc,
        x: Double, y: Double, z: Double, sort: Boolean, fogStart: Double = Double.POSITIVE_INFINITY, custom: Boolean = true,
    ) {
        sorted.clear()
        visibleCount = 0
        refractionLod = -1f
        sortTranslucent = sort
        sortGlass = sort && custom
        var total = 0
        var useMesh = false
        for (i in models.indices) {
            val model = models[i]
            if (model.instances.isNotEmpty()) model.prepareMaterials()
            model.count = 0
            if (model.mesh.meshlets != null) useMesh = true
            total = Math.addExact(total, model.instances.size)
        }
        if (total == 0) {
            plan.reset()
            return
        }
        baseInstance = RenderSystem.getDevice().deviceInfo.features().nonZeroFirstInstance()
        if (total > capacity || (useMesh && !texelBuffer)) {
            val size = if (total <= capacity) capacity else maxOf(total, capacity * 2, 64)
            val usage = GpuBuffer.USAGE_VERTEX or GpuBuffer.USAGE_MAP_WRITE or
                (if (useMesh) GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER else 0)
            val next = MappableRingBuffer({ "Model instances" }, usage,
                Math.multiplyExact(size, STRIDE))
            val previous = ring
            ring = next
            capacity = size
            texelBuffer = useMesh
            previous?.close()
        } else {
            ring!!.rotate()
        }
        val current = ring!!.currentBuffer()
        val meshAllowed = texelBuffer && current.size() / 16 <= RenderSystem.getDevice().deviceInfo.limits().maxTexelBufferElements()
        plan.begin(
            total, models.size, view, projection, x, y, z, fogStart, 0.0, false,
            RenderSystem.getDevice().deviceInfo.isZZeroToOne,
        )
        plan.collect(models, sort, sortGlass)
        current.map(false, true).use { mapping -> plan.execute(mapping.data()) }
        visibleCount = plan.visible
        if (visibleCount == 0) return
        buffer = current.slice(0, visibleCount.toLong() * STRIDE)
        for (i in models.indices) {
            val model = models[i]
            model.firstInstance = plan.first(i)
            model.count = plan.count(i)
            if (model.count == 0) continue
            refractionLod = maxOf(refractionLod, model.draws.refractionLod)
            model.fogged = plan.fogged(i)
            model.useMesh = meshAllowed && model.draws.shouldUseMesh(model.count, plan.clipped(i))
            model.cachedPose = model.mesh.preparePose(model.count)
            model.mesh.dynamic?.prepare()
            model.mesh.lights?.prepare()
            model.draws.commands?.prepare(model.count, if (baseInstance) model.firstInstance else 0)
            model.draws.prepare(view, model.firstInstance)
        }
        for (draw in 0 until plan.draws) {
            val instance = models[plan.group(draw)].instances[plan.source(draw)]
            instance.firstInstance = plan.row(draw)
            sorted.add(instance)
        }
    }

    fun remove(batch: ModelBatch, remaining: List<ModelBatch>) {
        sorted.removeIf { it.model === batch }
        if (batch.count == 0) return
        visibleCount -= batch.count
        if (batch.draws.refractionLod == refractionLod && refractionLod >= 0f) {
            refractionLod = -1f
            for (i in remaining.indices) {
                val model = remaining[i]
                if (model.count > 0) refractionLod = maxOf(refractionLod, model.draws.refractionLod)
            }
        }
    }

    override fun close() {
        val previous = ring
        ring = null
        sorted.clear()
        capacity = 0
        visibleCount = 0
        refractionLod = -1f
        plan.close()
        previous?.close()
    }

    companion object {
        const val STRIDE = InstancePlan.STRIDE
    }
}
