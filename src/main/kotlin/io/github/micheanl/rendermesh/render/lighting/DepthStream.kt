package io.github.micheanl.rendermesh.render.lighting

import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.ffm.DepthPlan
import io.github.micheanl.rendermesh.ffm.LightPlan
import io.github.micheanl.rendermesh.render.draw.DepthMode
import io.github.micheanl.rendermesh.render.resource.UploadStream

internal class DepthStream(private val depth: DepthPass) : AutoCloseable {
    private val revisions = ArrayList<GeometryRevision>()
    private val vertices = UploadStream.vertices("Projected instances")
    private var plan: DepthPlan? = null
    private var rows: GpuBufferSlice? = null
    private var glow = false
    private var valid = false

    fun prepare(lights: LightPlan? = null, emission: Boolean = false, filter: Boolean = false): Boolean {
        val scene = depth.instances
        val batches = depth.batches
        if (!scene.populated || lights?.faces == 0) {
            val clear = !valid || plan != null
            if (plan != null) close()
            valid = true
            return clear
        }
        var dirty = !valid || glow != emission || lights?.changed == true
        valid = false
        glow = emission
        if (revisions.size > batches.size) revisions.subList(batches.size, revisions.size).clear()
        for (i in batches.indices) {
            if (i == revisions.size) revisions.add(GeometryRevision())
            revisions[i].refresh(batches[i]) { dirty = true }
        }
        val frame = plan ?: DepthPlan().also { plan = it }
        val changed = frame.prepare(scene, lights, dirty, filter)
        if (changed) {
            if (lights != null) {
                for (i in batches.indices) {
                    val batch = batches[i]
                    if (batch.count > 0) continue
                    var count = 0
                    for (face in 0 until lights.faces) count = maxOf(count, frame.count(face, i))
                    if (count > 0) {
                        batch.cachedPose = batch.mesh.preparePose(count)
                        batch.mesh.dynamic?.prepare()
                    }
                }
            }
            rows = if (frame.instanced) {
                val data = frame.transforms
                vertices.upload(data)
                vertices.current.slice(0, data.limit().toLong())
            } else null
        }
        valid = true
        return changed
    }

    fun draw(
        pass: RenderPass, face: Int = 0, mode: DepthMode = if (glow) DepthMode.EMISSION else DepthMode.VISIBILITY,
        closer: GpuTextureView? = null,
    ) {
        plan?.let { depth.draw(pass, it, rows, face, mode, closer) }
    }

    override fun close() {
        valid = false
        rows = null
        revisions.clear()
        val frame = plan
        plan = null
        frame.use { vertices.close() }
    }
}
