package io.github.micheanl.rendermesh.render.backend.compute

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.GpuFence
import io.github.micheanl.rendermesh.ffm.ClothColliders
import io.github.micheanl.rendermesh.ffm.ClothProgram
import io.github.micheanl.rendermesh.geometry.DynamicSurface
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.simulation.cloth.ClothPanel
import io.github.micheanl.rendermesh.simulation.cloth.ClothSimulation
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import kotlin.math.sqrt

internal class GpuCloth private constructor(
    surface: DynamicSurface, panels: Array<ClothPanel>, private val compute: ComputeProgram,
    private val resources: GpuResources,
) : ClothSimulation.Solver {
    private val device = RenderSystem.getDevice()
    private val arena = resources.track(Arena.ofConfined())
    private val bytes = surface.vertexBytes.toLong()
    val vertices: GpuBuffer = resources.track(device.createBuffer({ "Simulated cloth" }, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER or
        GpuBuffer.USAGE_COPY_SRC or GpuBuffer.USAGE_COPY_DST, bytes))
    private val download by lazy(LazyThreadSafetyMode.NONE) {
        resources.track(device.createBuffer({ "Cloth query" }, GpuBuffer.USAGE_COPY_DST or GpuBuffer.USAGE_MAP_READ, bytes))
    }
    private val sections = Array(panels.size) { resources.track(Section(panels[it])) }

    private var pending = false
    private var tick = 0L
    private var resetAt = 0L
    private var sampledAt = -1L
    private var radius = 0f
    private var motion = 0f

    override val visibilityRadius: Float
        get() {
            if (sampledAt < resetAt) return Float.MAX_VALUE / 4f
            val age = (tick - sampledAt).toFloat()
            return (radius + age * maxOf(motion, radius * 0.125f)).coerceAtMost(Float.MAX_VALUE / 4f)
        }

    private inner class Section(panel: ClothPanel) : AutoCloseable {
        val size = panel.size * 16L
        private val plan = ClothProgram(panel, arena)
        private val base = plan.storage.remaining().toLong()
        private var memory: ComputeBuffer? = null
        private val bindings by lazy(LazyThreadSafetyMode.NONE) {
            val weights = panel.particles.sumOf { it.weights?.size?.toLong() ?: 0L }
            val length = (panel.size + 1L + Math.ceilDiv(weights, 4L)) * 16L
            Arena.ofConfined().use { scratch ->
                val bytes = scratch.allocate(length, 16).asByteBuffer().order(LITTLE_ENDIAN)
                val records = bytes.asIntBuffer()
                val stream = records.duplicate().position((panel.size + 1) * 4)
                records.put((length / 16L).toInt()).position(4)
                for (p in panel.particles) {
                    records.put(p.body).put(stream.position()).put(p.weights?.size ?: 0).put(0)
                    p.weights?.let { stream.put(it) }
                }
                resources.track(device.createBuffer({ "Cloth attachments" }, GpuBuffer.USAGE_COPY_SRC, bytes))
            }
        }

        fun upload(colliders: ClothColliders, reset: Boolean, steps: Int) {
            val frame = plan.update(colliders, reset, steps)
            val encoder = device.createCommandEncoder()
            val rig = colliders.rig as? GpuRig
            val end = base + frame.remaining()
            val needed = if (rig == null) end else end + bindings.size() + rig.clothBytes
            val previous = memory
            if (previous == null || previous.buffer.size() < needed) {
                require(needed <= compute.limit) { "Cloth exceeds the device storage limit" }
                val next = compute.allocate(needed)
                try {
                    if (previous == null) encoder.writeToBuffer(next.buffer.slice(0L, base), plan.storage.duplicate())
                    else encoder.copyToBuffer(previous.buffer.slice(0L, base), next.buffer.slice(0L, base))
                } catch (failure: Throwable) {
                    next.close()
                    throw failure
                }
                memory = next
                previous?.close()
            }
            val current = checkNotNull(memory)
            encoder.writeToBuffer(current.buffer.slice(base, frame.remaining().toLong()), frame)
            if (rig != null) {
                encoder.copyToBuffer(bindings.slice(), current.buffer.slice(end, bindings.size()))
                rig.copyCloth(current.buffer, end + bindings.size())
            }
        }

        fun solve() = checkNotNull(memory).execute(plan.dispatches)

        fun publish(offset: Long, bounds: GpuBuffer?, index: Int) {
            val encoder = device.createCommandEncoder()
            val source = checkNotNull(memory).buffer
            encoder.copyToBuffer(source.slice(64L, size), vertices.slice(offset, size))
            if (bounds != null) encoder.copyToBuffer(source.slice(64L + size, 8L), bounds.slice(index * 8L, 8L))
        }

        override fun close() {
            memory?.close()
            memory = null
        }
    }

    override fun dispatch(colliders: ClothColliders, reset: Boolean, steps: Int) {
        RenderSystem.assertOnRenderThread()
        flush()
        for (section in sections) section.upload(colliders, reset, steps)
        tick += maxOf(steps, 1)
        if (reset) resetAt = tick
        pending = true
        queue.add(this)
    }

    fun flush() {
        if (!pending) return
        compute.begin()
        try {
            for (i in queue.indices) for (section in queue[i].sections) section.solve()
        } finally {
            compute.end()
        }
        measurements.publish(queue)
        queue.clear()
    }

    private class Measurements : AutoCloseable {
        private var storage: GpuBuffer? = null
        private var fence: GpuFence? = null
        private val sources = ArrayList<GpuCloth>()
        private var ticks = LongArray(0)

        private fun poll(): Boolean {
            val ready = fence ?: return true
            if (!ready.awaitCompletion(0L)) return false
            ready.close()
            fence = null
            checkNotNull(storage).map(true, false).use { mapping ->
                val data = mapping.data().order(LITTLE_ENDIAN)
                for (i in sources.indices) {
                    val cloth = sources[i]
                    var squared = 0f
                    var movement = 0f
                    repeat(cloth.sections.size) {
                        squared = maxOf(squared, data.float)
                        movement = maxOf(movement, data.float)
                    }
                    if (squared.isFinite() && movement.isFinite()) {
                        cloth.radius = sqrt(squared)
                        cloth.motion = sqrt(movement)
                        cloth.sampledAt = ticks[i]
                    }
                }
            }
            sources.clear()
            return true
        }

        fun publish(items: List<GpuCloth>) {
            val sample = poll()
            val encoder = RenderSystem.getDevice().createCommandEncoder()
            if (sample) {
                val size = items.sumOf { it.sections.size * 8L }
                if (size > (storage?.size() ?: 0L)) {
                    val next = RenderSystem.getDevice().createBuffer({ "Cloth bounds" },
                        GpuBuffer.USAGE_COPY_DST or GpuBuffer.USAGE_MAP_READ, size)
                    storage?.close()
                    storage = next
                }
                if (items.size > ticks.size) ticks = LongArray(items.size)
            }
            var index = 0
            for (i in items.indices) {
                val cloth = items[i]
                if (sample) {
                    sources.add(cloth)
                    ticks[i] = cloth.tick
                }
                cloth.pending = false
                var offset = 0L
                for (section in cloth.sections) {
                    section.publish(offset, if (sample) storage else null, index++)
                    offset += section.size
                }
            }
            if (sample) fence = encoder.createFence()
        }

        override fun close() {
            fence?.close()
            fence = null
            storage?.close()
            storage = null
            sources.clear()
        }
    }

    override fun download(target: ByteBuffer): Float {
        RenderSystem.assertOnRenderThread()
        flush()
        val encoder = device.createCommandEncoder()
        encoder.copyToBuffer(vertices.slice(), download.slice())
        encoder.createFence().use { fence ->
            encoder.submit()
            check(fence.awaitCompletion(GpuFence.NO_TIMEOUT))
        }
        download.map(true, false).use { target.put(0, it.data(), 0, bytes.toInt()) }
        val data = target.order(LITTLE_ENDIAN)
        var squared = 0.0
        for (i in 0 until data.remaining() step 16) {
            val x = data.getFloat(i).toDouble()
            val y = data.getFloat(i + 4).toDouble()
            val z = data.getFloat(i + 8).toDouble()
            squared = maxOf(squared, x * x + y * y + z * z)
        }
        check(squared.isFinite())
        return sqrt(squared).toFloat()
    }

    override fun close() {
        if (pending) queue.remove(this)
        resources.close()
    }

    companion object {
        private val measurements = Measurements()
        private val queue = ArrayList<GpuCloth>()
        private var program: ComputeProgram? = null
        private var users = 0

        fun create(surface: DynamicSurface, panels: Array<ClothPanel>): GpuCloth? {
            if (!RenderSystem.isOnRenderThread()) return null
            val shared = program ?: ComputeProgram.create("cloth.csh") ?: return null
            program = shared
            ++users
            val resources = GpuResources()
            return resources.allocate {
                resources.track(AutoCloseable {
                    if (--users == 0) {
                        program = null
                        measurements.close()
                        shared.close()
                    }
                })
                GpuCloth(surface, panels, shared, resources)
            }
        }
    }
}
