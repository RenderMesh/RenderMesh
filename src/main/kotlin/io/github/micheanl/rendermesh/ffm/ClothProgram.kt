package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.simulation.cloth.ClothPanel
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

internal class ClothProgram(panel: ClothPanel, private val arena: Arena) {
    private val state = panel.state
    private val pins = if (panel.pinned.isEmpty()) MemorySegment.NULL else arena.allocateFrom(JAVA_INT, *panel.pinned)
    private val inputs = arrayOf(state.layout, state.points, pins, MemorySegment.NULL, MemorySegment.NULL)
    private val program: MemorySegment
    val storage: ByteBuffer
    private var dynamic = arena.allocate(32, 16)
    private var work = MemorySegment.NULL
    private var previous = -1
    lateinit var dispatches: ByteBuffer
        private set

    init {
        val bytes = build.invoke(state.layout, state.state, MemorySegment.NULL, MemorySegment.NULL)
        val memory = arena.allocate(bytes, 16)
        program = memory.asSlice(0, build.invoke(state.layout, state.state, MemorySegment.NULL, memory))
        storage = program.asByteBuffer().order(LITTLE_ENDIAN)
    }

    fun update(colliders: ClothColliders, reset: Boolean, steps: Int): ByteBuffer {
        val scene = colliders.data
        val variant = steps * 4 + (if (reset) 1 else 0) + (if (scene.byteSize() != 0L || colliders.rig != null) 2 else 0)
        if (previous != variant) {
            val length = schedule.invoke(state.layout, program, scene, MemorySegment.NULL)
            if (length > work.byteSize()) work = arena.allocate(maxOf(length, 2 * work.byteSize()), 16)
            val commands = work.asSlice(0, length)
            check(schedule.invoke(state.layout, program, scene, commands) == length)
            dispatches = commands.asByteBuffer().order(LITTLE_ENDIAN)
            previous = variant
        }
        inputs[3] = scene
        inputs[4] = MemorySegment.NULL
        val size = upload.invoke(inputs)
        if (size > dynamic.byteSize()) {
            val next = arena.allocate(maxOf(size, 2 * dynamic.byteSize()), 16)
            MemorySegment.copy(dynamic, 0, next, 0, 32)
            dynamic = next
        }
        inputs[4] = dynamic
        return dynamic.asSlice(32, upload.invoke(inputs)).asByteBuffer().order(LITTLE_ENDIAN)
    }

    private companion object {
        val build = Kernel("cloth_storage")
        val schedule = Kernel("cloth_dispatches")
        val upload = StreamKernel("cloth_frame", 4)
    }
}
