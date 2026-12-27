package io.github.micheanl.rendermesh.render.backend.compute

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.GpuFence
import io.github.micheanl.rendermesh.ffm.RigidProgram
import io.github.micheanl.rendermesh.ffm.RigidWorld
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import org.joml.Vector3dc

internal class GpuRig private constructor(
    initial: MemorySegment, state: MemorySegment, val count: Int, layout: MemorySegment, private val batch: Batch,
    private val resources: GpuResources,
) : RigidWorld.Solver {
    private val plan = resources.track(RigidProgram(initial, state, layout, resources.track(Arena.ofConfined())))
    private val base = plan.storage.remaining().toLong()
    private val bytes = count * 32L
    private var storage: ComputeBuffer? = null
    private var offset = -1L
    private fun slice(start: Long, length: Long) = if (offset < 0L) {
        checkNotNull(storage).buffer.slice(start, length)
    } else batch.shared.slice(offset + start, length)

    private var queued = false
    private var dirty = false
    override var closed = false
        private set
    val joints get() = plan.joints
    private val paletteBase = (3L + (count + 1L) * 2L) * 16L

    private val attachments get() = paletteBase + 128L * joints
    private val colliderBytes get() = (count + 1L) * 48L + count * 80L
    val clothBytes get() = colliderBytes + joints * 48L

    fun copyCloth(target: GpuBuffer, offset: Long) {
        if (queued) batch.solve()
        val encoder = RenderSystem.getDevice().createCommandEncoder()
        encoder.copyToBuffer(slice(attachments, colliderBytes), target.slice(offset, colliderBytes))
        if (joints > 0) encoder.copyToBuffer(slice(paletteBase, joints * 48L),
            target.slice(offset + colliderBytes, joints * 48L))
    }

    fun copyJoints(target: GpuBuffer, extended: Boolean) {
        if (queued) batch.solve()
        val start = paletteBase + if (extended) joints * 48L else 0L
        val length = joints * if (extended) 80L else 48L
        RenderSystem.getDevice().createCommandEncoder().copyToBuffer(
            slice(start, length), target.slice(0, length),
        )
    }

    override fun impulse(index: Int, point: Vector3dc, force: Vector3dc) {
        RenderSystem.assertOnRenderThread()
        plan.impulse(index, point, force)
    }

    override fun update(data: MemorySegment, palette: MemorySegment, overrides: MemorySegment) {
        RenderSystem.assertOnRenderThread()
        if (queued) batch.solve()
        val frame = plan.prepare(data, palette, overrides)
        val encoder = RenderSystem.getDevice().createCommandEncoder()
        val size = base + frame.remaining()
        val existing = storage
        if (existing == null || existing.buffer.size() < size) {
            require(size <= batch.program.limit) { "Rigid bodies exceed device storage limit" }
            val next = batch.program.allocate(size)
            try {
                if (existing == null) encoder.writeToBuffer(next.buffer.slice(0L, base), plan.storage.duplicate())
                else encoder.copyToBuffer(slice(0L, base), next.buffer.slice(0L, base))
            } catch (failure: Throwable) {
                next.close()
                throw failure
            }
            if (offset >= 0L) batch.remove(this)
            storage = next
            existing?.close()
        }
        encoder.writeToBuffer(slice(base, frame.remaining().toLong()), frame)
        batch.queue.add(this)
        queued = true
    }

    override fun complete() {
        if (queued || dirty) batch.collect()
    }

    override fun close() {
        closed = true
        if (offset >= 0L) batch.remove(this)
        if (queued) batch.queue.remove(this)
        if (dirty) batch.results.remove(this)
        queued = false
        dirty = false
        storage.use { resources.close() }
    }

    private class Batch(val program: ComputeProgram) : AutoCloseable {
        val queue = ArrayList<GpuRig>()
        val results = ArrayList<GpuRig>()
        private var staging: GpuBuffer? = null
        private var packed: ComputeBuffer? = null
        private val members = ArrayList<GpuRig>()
        private var width = 0
        val shared get() = checkNotNull(packed).buffer
        var users = 0

        fun remove(rig: GpuRig) {
            members.remove(rig)
            rig.offset = -1L
        }

        private fun restore() {
            if (members.isEmpty()) return
            val encoder = RenderSystem.getDevice().createCommandEncoder()
            for (i in members.indices) {
                val rig = members[i]
                val target = checkNotNull(rig.storage).buffer
                encoder.copyToBuffer(rig.slice(0L, target.size()), target.slice())
                rig.offset = -1L
            }
            members.clear()
        }

        fun solve() {
            if (queue.isEmpty()) return
            var first = 0
            while (first < queue.size) {
                val head = queue[first]
                val source = checkNotNull(head.storage)
                val bytes = source.buffer.size()
                val commands = head.plan.commands
                var end = first + 1
                while (end < queue.size && end - first < 65535 && bytes * (end - first + 1) <= program.limit) {
                    val next = queue[end]
                    if (checkNotNull(next.storage).buffer.size() != bytes || commands.mismatch(next.plan.commands) != -1) break
                    ++end
                }
                if (first == 0 && end == width && end == queue.size && members == queue) {
                    execute(checkNotNull(packed), head, end)
                } else {
                    restore()
                    if (end == first + 1) execute(source, head, 1)
                    else grouped(first, end, bytes)
                }
                for (i in first until end) {
                    val rig = queue[i]
                    rig.queued = false
                    if (!rig.dirty) results.add(rig)
                    rig.dirty = true
                }
                first = end
            }
            queue.clear()
        }

        private fun execute(buffer: ComputeBuffer, rig: GpuRig, instances: Int) {
            program.begin()
            try {
                buffer.execute(rig.plan.commands, instances)
            } finally {
                program.end()
            }
        }

        private fun grouped(first: Int, end: Int, bytes: Long) {
            val count = end - first
            if ((packed?.buffer?.size() ?: 0L) < bytes * count) {
                val next = program.allocate(bytes * count)
                packed?.close()
                packed = next
            }
            val batch = checkNotNull(packed)
            val stride = batch.buffer.size() / 16L / count * 16L
            val encoder = RenderSystem.getDevice().createCommandEncoder()
            for (i in first until end) {
                val offset = stride * (i - first)
                encoder.copyToBuffer(checkNotNull(queue[i].storage).buffer.slice(), batch.buffer.slice(offset, bytes))
            }
            execute(batch, queue[first], count)
            if (count == queue.size) {
                width = count
                members.addAll(queue)
                for (i in members.indices) members[i].offset = stride * i
                return
            }
            for (i in first until end) {
                val offset = stride * (i - first)
                val rig = queue[i]
                val length = rig.plan.motionBytes
                encoder.copyToBuffer(batch.buffer.slice(offset, length), checkNotNull(rig.storage).buffer.slice(0, length))
            }
        }

        fun collect() {
            RenderSystem.assertOnRenderThread()
            solve()
            val bytes = results.sumOf { it.bytes }
            if (bytes == 0L) return
            val device = RenderSystem.getDevice()
            val encoder = device.createCommandEncoder()
            if ((staging?.size() ?: 0L) < bytes) {
                val next = device.createBuffer({ "Rigid transforms" },
                    GpuBuffer.USAGE_COPY_DST or GpuBuffer.USAGE_MAP_READ, bytes)
                staging?.close()
                staging = next
            }
            val target = checkNotNull(staging)
            var offset = 0L
            for (i in results.indices) {
                val rig = results[i]
                encoder.copyToBuffer(rig.slice(48L, rig.bytes), target.slice(offset, rig.bytes))
                offset += rig.bytes
            }
            encoder.createFence().use { fence ->
                encoder.submit()
                check(fence.awaitCompletion(GpuFence.NO_TIMEOUT))
            }
            target.map(true, false).use { view ->
                val source = MemorySegment.ofBuffer(view.data())
                offset = 0L
                for (i in results.indices) {
                    val rig = results[i]
                    rig.plan.collect(source.asSlice(offset, rig.bytes))
                    rig.dirty = false
                    offset += rig.bytes
                }
            }
            results.clear()
        }

        override fun close() {
            packed.use { staging.use { program.close() } }
        }
    }

    companion object {
        private var active: Batch? = null

        fun create(initial: MemorySegment, state: MemorySegment, count: Int, layout: MemorySegment): GpuRig? {
            if (!RenderSystem.isOnRenderThread()) return null
            val shared = active ?: Batch(ComputeProgram.create("rigid.csh") ?: return null).also { active = it }
            ++shared.users
            val resources = GpuResources()
            return resources.allocate {
                resources.track(AutoCloseable {
                    if (--shared.users == 0) {
                        active = null
                        shared.close()
                    }
                })
                GpuRig(initial, state, count, layout, shared, resources)
            }
        }
    }
}
