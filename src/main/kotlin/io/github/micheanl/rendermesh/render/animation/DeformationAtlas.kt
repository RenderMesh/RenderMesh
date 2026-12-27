package io.github.micheanl.rendermesh.render.animation

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.ffm.InstancePlan
import io.github.micheanl.rendermesh.ffm.PoseTiles
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.scene.ModelBatch

internal class DeformationAtlas(count: Int, attributes: Boolean) : AutoCloseable {
    private val device = RenderSystem.getDevice()
    val layers = if (attributes) 3 else 2
    val tiles = PoseTiles(count, GpuPoseCache.WIDTH, layers, device.deviceInfo.limits().maxTextureSizeForFormat(FORMAT))
    private var resources = GpuResources()
    lateinit var texture: GpuTextureView
        private set
    private var slots = emptyArray<Slot>()
    private var stamp = 0L
    private var color = 0

    private class Slot {
        var cache: GpuPoseCache? = null
        private var identity: Any? = null
        private var pose = 0L
        private var morph = 0L
        private var surface = 0L
        private var stamp = -1L

        fun matches(mesh: GpuMesh, frame: Long) = stamp == frame && identity === mesh.poseIdentity &&
            pose == (mesh.skin?.pose?.revision ?: 0L) && morph == (mesh.morphs?.weights?.revision ?: 0L) &&
            surface == (mesh.dynamic?.data?.revision ?: 0L)

        fun store(mesh: GpuMesh, frame: Long) {
            identity = mesh.poseIdentity
            pose = mesh.skin?.pose?.revision ?: 0L
            morph = mesh.morphs?.weights?.revision ?: 0L
            surface = mesh.dynamic?.data?.revision ?: 0L
            stamp = frame
        }
    }

    private fun grow() {
        val next = GpuResources()
        next.allocate {
            val usage = GpuTexture.USAGE_RENDER_ATTACHMENT or GpuTexture.USAGE_TEXTURE_BINDING
            val image = next.track(device.createTexture("Deformed entities", usage, FORMAT, tiles.width, tiles.height, 1, 1))
            texture = next.track(device.createTextureView(image))
            slots = Array(tiles.capacity) { Slot() }
        }
        val old = resources
        resources = next
        old.close()
    }

    fun prepare(
        template: EntityPose, plan: InstancePlan, batches: List<ModelBatch>, first: Int, size: Int, light: Int, tint: Int,
    ): Boolean {
        if (!tiles.prepare(plan, first, size)) return false
        if (tiles.capacity > slots.size) grow()
        fun mesh(i: Int) = batches[plan.group(first + i)].mesh
        fun slot(i: Int) = slots[tiles.slot(i)]
        if (color == tint && (0 until size).all { slot(it).matches(mesh(it), stamp) }) return true

        try {
            for (i in 0 until size) {
                val source = mesh(i)
                source.dynamic?.prepare()
                if (source.skin?.active == true || (source.morphs?.weights?.activeCount ?: 0) != 0) {
                    slot(i).cache = source.preparePose(1, force = true) ?: return false
                }
            }
            ++stamp
            device.createCommandEncoder().createRenderPass({ "Deform entities" }, layout, texture).use { pass ->
                for (i in 0 until size) {
                    val source = mesh(i)
                    val record = slot(i)
                    val y = tiles.slot(i) * tiles.rows
                    pass.setViewport(0, y, tiles.width, tiles.rows)
                    pass.enableScissor(0, y, tiles.width, tiles.rows)
                    template.draw(pass, source, record.cache, light, tint, layers, y)
                    record.store(source, stamp)
                }
            }
            color = tint
            return true
        } finally {
            for (i in 0 until size) slot(i).cache = null
        }
    }

    override fun close() = tiles.use { resources.close() }

    private companion object {
        val FORMAT = GpuFormat.RGBA32_FLOAT
        val layout = RenderPassLayout.simple("Deformed entities", FORMAT, 1)
    }
}
