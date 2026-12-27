package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.animation.Pose
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.joml.Matrix4fc

internal class EntityViews(arena: Arena, capacity: Int, width: Int, faces: Int, rigid: Boolean) {
    private val frame = arena.allocate(128, 16)
    private val matrices = frame.asByteBuffer().order(LITTLE_ENDIAN)
    private val layout = arena.allocateFrom(JAVA_INT, width, faces, if (rigid) 1 else 0)
    private val rows = arena.allocate(capacity.toLong() * InstancePlan.STRIDE, 16)
    private val stride = width * 16
    private val output = arena.allocate(capacity.toLong() * stride, 16)
    private val joints = output.asByteBuffer().order(LITTLE_ENDIAN)
    private var size = 0

    fun capture(plan: InstancePlan, first: Int, count: Int, parent: Matrix4fc) {
        size = count
        plan.copyRows(first, count, rows)
        parent.get(64, matrices)
    }

    fun pose(index: Int, pose: Pose) {
        val offset = index * stride
        joints.limit(offset + stride).position(offset + InstancePlan.STRIDE)
        pose.write(joints, 48)
    }

    fun surface(index: Int, slot: Int, layers: Int) {
        val offset = index * stride + InstancePlan.STRIDE
        joints.putFloat(offset + 4, slot.toFloat())
        joints.putFloat(offset + 8, layers.toFloat())
    }

    fun prepare(view: Matrix4fc): ByteBuffer {
        view.get(0, matrices)
        val target = output.asSlice(0, size.toLong() * stride)
        val source = rows.asSlice(0, size.toLong() * InstancePlan.STRIDE)
        check(views.invoke(source, frame, layout, target) == size.toLong())
        return target.asByteBuffer().order(LITTLE_ENDIAN)
    }

    private companion object {
        val views = Kernel("entity_views")
    }
}
