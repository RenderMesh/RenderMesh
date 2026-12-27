package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.joml.Vector3dc

internal class RigidProgram(
    initial: MemorySegment, private val state: MemorySegment, layout: MemorySegment, arena: Arena,
) : AutoCloseable {
    private val impulses = NativeBuffer()
    private val work = NativeBuffer()
    private val dynamic = NativeBuffer()
    private val inputs = Array(5) { MemorySegment.NULL }
    private val program: MemorySegment
    val storage: ByteBuffer
    val joints get() = storage.getInt(40)
    val motionBytes get() = storage.getInt(12) * 16L
    private var previous = -1
    private var overrides = MemorySegment.NULL
    lateinit var commands: ByteBuffer
        private set

    init {
        val bytes = build.invoke(initial, layout, state, MemorySegment.NULL)
        val memory = arena.allocate(bytes, 16)
        program = memory.asSlice(0, build.invoke(initial, layout, state, memory))
        storage = program.asByteBuffer().order(LITTLE_ENDIAN)
        inputs[3] = state
    }

    fun impulse(index: Int, point: Vector3dc, force: Vector3dc) {
        val packet = impulses.reserve(72)
        packet.position(packet.position() + 16).putLong(index.toLong()).vector(point).vector(force)
    }

    fun prepare(frame: MemorySegment, palette: MemorySegment, targets: MemorySegment): ByteBuffer {
        inputs[0] = frame
        inputs[1] = palette
        inputs[2] = if (impulses.data.position() == 0) MemorySegment.NULL else impulses.readOnly().segment()
        inputs[4] = MemorySegment.NULL
        val bytes = Math.toIntExact(upload.invoke(inputs))
        if (dynamic.data.capacity() < bytes) {
            val old = dynamic.data
            dynamic.replace(bytes) { if (old.capacity() > 0) it.put(0, old, 0, 32) }
        }
        inputs[4] = dynamic.data.segment()
        val result = upload.invoke(inputs)
        impulses.data.clear()
        val steps = (result ushr 32).toInt()
        if (steps != previous) {
            work.data.clear()
            val size = Math.toIntExact(schedule.invoke(frame, program, MemorySegment.NULL, MemorySegment.NULL))
            val commandsData = work.reserve(size).slice(0, size).order(LITTLE_ENDIAN)
            check(schedule.invoke(frame, program, MemorySegment.NULL, commandsData.segment()) == size.toLong())
            commands = commandsData
            previous = steps
        }
        overrides = targets
        return dynamic.data.slice(32, result.toInt()).order(LITTLE_ENDIAN)
    }

    fun collect(results: MemorySegment) {
        collect.invoke(inputs[0], results, overrides, state)
        overrides = MemorySegment.NULL
    }

    override fun close() {
        impulses.close()
        dynamic.close()
        work.close()
    }

    private companion object {
        val build = Kernel("rig_storage", true)
        val upload = StreamKernel("rig_frame", 3, 2)
        val schedule = Kernel("rig_dispatches")
        val collect = Kernel("collect_rig", true)
    }
}
