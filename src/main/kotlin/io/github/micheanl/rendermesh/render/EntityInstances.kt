package io.github.micheanl.rendermesh.render

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.ffm.EntityVertices
import io.github.micheanl.rendermesh.ffm.EntityViews
import io.github.micheanl.rendermesh.ffm.InstancePlan
import io.github.micheanl.rendermesh.render.animation.DeformationAtlas
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.scene.ModelBatch
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import org.joml.Matrix4fc

internal class EntityInstances(private val skin: Skin? = null, val atlas: DeformationAtlas? = null) : AutoCloseable {
    class Skin(val vertices: EntityVertices, val weights: ByteBuffer, val joints: Int, rebuild: Boolean, single: Boolean) {
        val rigid = single && !rebuild
        val width = maxOf(256, (joints * 3 + 6) and -2)
        private val rows = Math.ceilDiv(vertices.count, if (rigid) width * 4 else width / 2)
        val faces = if (rebuild) rows else 0
        val height = rows + faces

        fun upload(image: GpuTexture, first: Int) {
            Arena.ofConfined().use { arena ->
                val data = arena.allocate(width * 16L * height, 16).asByteBuffer()
                val offset = faces * width * 16
                if (faces > 0) vertices.faces(width, data.slice(0, offset))
                vertices.weights(weights, width, joints, rigid, data.slice(offset, rows * width * 16))
                RenderSystem.getDevice().createCommandEncoder().writeToTexture(image, data, 0, 0, 0, first, width, height)
            }
        }
    }

    private var resources = GpuResources()
    private var capacity = 0
    private lateinit var views: EntityViews
    private var prepared: ByteBuffer? = null
    val matrices: ByteBuffer get() = checkNotNull(prepared)
    val stride = (skin?.width ?: if (atlas != null) 5 else 4) * 16
    lateinit var texture: GpuTextureView
        private set
    var count = 0
        private set

    private fun grow(size: Int): Boolean {
        val device = RenderSystem.getDevice()
        val format = GpuFormat.RGBA32_FLOAT
        val limit = device.deviceInfo.limits().maxTextureSizeForFormat(format)
        val width = stride / 16
        val tail = skin?.height ?: 0
        val maximum = minOf(limit - tail, Int.MAX_VALUE / stride)
        if (width > limit || tail > Int.MAX_VALUE / stride || size > maximum) return false
        val height = (Integer.highestOneBit(maxOf(size, 16) - 1) * 2).coerceAtMost(maximum)
        val next = GpuResources()
        next.allocate {
            val usage = GpuTexture.USAGE_COPY_DST or GpuTexture.USAGE_TEXTURE_BINDING
            val image = next.track(device.createTexture("Entity transforms", usage, format, width, height + tail, 1, 1))
            val view = next.track(device.createTextureView(image))
            skin?.upload(image, height)
            views = EntityViews(next.track(Arena.ofConfined()), height, width, skin?.faces ?: atlas?.tiles?.rows ?: 0, skin?.rigid == true)
            texture = view
        }
        val old = resources
        resources = next
        capacity = height
        old.close()
        return true
    }

    fun capture(
        plan: InstancePlan, first: Int, size: Int, parent: Matrix4fc, batches: List<ModelBatch>? = null,
    ): Boolean {
        if (size > capacity && !grow(size)) return false
        count = size
        prepared = null
        views.capture(plan, first, size, parent)
        if (atlas != null) {
            for (i in 0 until size) views.surface(i, atlas.tiles.slot(i), atlas.layers)
        } else if (batches != null) {
            for (i in 0 until size) {
                val pose = checkNotNull(batches[plan.group(first + i)].mesh.skin).pose
                views.pose(i, pose)
            }
        }
        return true
    }

    fun prepare(view: Matrix4fc): ByteBuffer {
        prepared?.let { return it }
        val data = views.prepare(view)
        RenderSystem.getDevice().createCommandEncoder().writeToTexture(texture.texture(), data, 0, 0, 0, 0, stride / 16, count)
        prepared = data
        return data
    }

    override fun close() = resources.close()
}
