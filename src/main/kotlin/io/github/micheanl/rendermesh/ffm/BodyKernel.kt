package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.collision.Aabb
import java.lang.foreign.Arena
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.joml.Vector3d

internal class BodyKernel(local: Aabb) {
    private val region = Arena.ofAuto()
    private val parts = MotionKernel.Boxes()
    private var shape = parts.set(local, null)
    private val frame = region.allocate(12L * Double.SIZE_BYTES, 8)
    private val output = region.allocate(7L * Double.SIZE_BYTES, 8)
    private val values = frame.asByteBuffer().order(LITTLE_ENDIAN)
    private val result = output.asByteBuffer().order(LITTLE_ENDIAN)
    private val boxes = MotionKernel.Boxes()

    fun reshape(local: List<Aabb>) {
        shape = parts.set(null, local)
    }

    val grounded get() = result.getDouble(48) != 0.0

    fun advance(
        position: Vector3d, velocity: Vector3d, obstacles: List<Aabb>, dt: Double,
        gravity: Double, drag: Double, rebound: Double, friction: Double, steps: Int,
    ) {
        values.clear().vector(position).vector(velocity).putDouble(dt).putDouble(gravity)
            .putDouble(drag).putDouble(rebound).putDouble(friction).putDouble(steps.toDouble())
        advance.invoke(shape, boxes.set(null, obstacles), frame, output)
        position.set(0, result)
        velocity.set(24, result)
    }

    private companion object {
        val advance = Kernel("advance_body")
    }
}
