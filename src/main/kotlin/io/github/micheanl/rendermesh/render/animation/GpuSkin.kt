package io.github.micheanl.rendermesh.render.animation

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.RenderPass
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.ffm.JointBoxes
import io.github.micheanl.rendermesh.ffm.SkinBounds
import io.github.micheanl.rendermesh.ffm.SkinUpload
import io.github.micheanl.rendermesh.render.backend.compute.GpuRig
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.lang.foreign.Arena

internal class SkinBuffers(data: Model, resources: GpuResources) {
    val layout: SkinWeightLayout
    private val weights: GpuBuffer
    private val additional: GpuBuffer?
    val hasAdditionalWeights get() = additional != null
    private val shareThreshold: Long
    private val deformations: GpuBuffer?
    val extended = data.mesh.deformations != null
    val spherical get() = deformations != null

    init {
        val device = RenderSystem.getDevice()
        val limit = device.deviceInfo.limits().maxTexelBufferElements()
        val extra = data.mesh.deformations
        val rowCount = if (extra == null) 3 else 5
        require(maxOf(data.mesh.vertexCount, requireNotNull(data.skeleton).size * rowCount) <= limit) {
            "Skin exceeds the device texel buffer limit"
        }
        val usage = GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
        val source = requireNotNull(data.mesh.weights)
        val influences = data.mesh.additionalWeights
        additional = influences?.let {
            require(it.remaining() / Int.SIZE_BYTES <= limit) { "Additional joint weights exceed the device texel buffer limit" }
            resources.track(device.createBuffer({ "Additional joint weights" }, usage, it.duplicate()))
        }
        Arena.ofConfined().use { arena ->
            val upload = SkinUpload.prepare(arena, source, extra, influences)
            layout = SkinWeightLayout.ofStride(upload.stride)
            shareThreshold = upload.shareThreshold
            deformations = upload.anchors?.let {
                require(it.remaining() / ROW_BYTES <= limit) { "Spherical weights exceed the device texel buffer limit" }
                resources.track(device.createBuffer({ "Spherical weights" }, usage, it))
            }
            weights = resources.track(device.createBuffer({ "Joint weights" }, usage, upload.weights))
        }
    }

    fun shouldShare(instances: Int) = instances >= shareThreshold

    fun bind(pass: RenderPass) {
        pass.setUniform("JointWeights", weights)
        additional?.let { pass.setUniform("AdditionalWeights", it) }
        deformations?.let { pass.setUniform("Deformations", it) }
    }

    private companion object {
        const val ROW_BYTES = 4 * Float.SIZE_BYTES
    }
}

internal class GpuSkin(
    data: Model, val pose: Pose, resources: GpuResources, boxes: JointBoxes?, private val skin: SkinBuffers,
) {
    val layout get() = skin.layout
    val extended get() = skin.extended
    val spherical get() = skin.spherical
    val hasAdditionalWeights get() = skin.hasAdditionalWeights
    private val stride = (if (extended) 5 else 3) * 4 * Float.SIZE_BYTES
    private val rows by lazy(LazyThreadSafetyMode.NONE) {
        AnimationBuffer(resources, "Joint matrices", pose.skeleton.size * stride)
    }
    private val resident by lazy(LazyThreadSafetyMode.NONE) {
        val usage = GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER or GpuBuffer.USAGE_COPY_DST
        resources.track(RenderSystem.getDevice().createBuffer({ "Simulated joints" }, usage, pose.skeleton.size.toLong() * stride))
    }
    private var rig: GpuRig? = null
    private var current: GpuBuffer? = null
    private val bounds = SkinBounds(data.mesh.bounds, data.mesh.sphericalMargin, extended, boxes)
    val currentBounds get() = if (active && rig == null) bounds.current else null
    private var revision = -1L
    private var uploaded = -1L
    var active = false
        private set
    val margin get() = if (rig == null) bounds.margin else Float.MAX_VALUE / 4f
    val maxScale get() = bounds.maxScale

    fun shouldShare(instances: Int) = skin.shouldShare(instances)

    fun updateBounds() {
        if (revision == pose.revision) return
        rig = pose.devicePose as? GpuRig
        active = rig != null || pose.bounds(bounds)
        revision = pose.revision
    }

    fun upload() {
        if (!active || uploaded == revision) return
        val device = rig
        current = if (device == null) {
            rows.upload { pose.write(it, stride) }
            rows.current
        } else {
            device.copyJoints(resident, extended)
            resident
        }
        uploaded = revision
    }

    fun bind(pass: RenderPass) {
        skin.bind(pass)
        pass.setUniform("JointRows", checkNotNull(current))
    }
}
