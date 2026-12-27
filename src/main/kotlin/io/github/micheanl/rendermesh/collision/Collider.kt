package io.github.micheanl.rendermesh.collision

import org.joml.Matrix4x3d
import org.joml.Matrix4x3dc
import org.joml.Vector3d

class Collider(val shape: Shape, transform: Matrix4x3dc = Matrix4x3d()) {
    private val frame = Matrix4x3d()
    private val point = Vector3d()
    var bounds = update(transform)
        private set

    fun place(transform: Matrix4x3dc) {
        bounds = update(transform)
    }

    private fun update(transform: Matrix4x3dc): Aabb {
        require(transform.isFinite && transform.determinant() != 0.0)
        frame.set(transform)
        return Aabb(
            support(-1.0, 0.0, 0.0, point).x, support(0.0, -1.0, 0.0, point).y, support(0.0, 0.0, -1.0, point).z,
            support(1.0, 0.0, 0.0, point).x, support(0.0, 1.0, 0.0, point).y, support(0.0, 0.0, 1.0, point).z
        )
    }

    internal fun support(x: Double, y: Double, z: Double, out: Vector3d): Vector3d {
        shape.support(
            frame.m00() * x + frame.m01() * y + frame.m02() * z,
            frame.m10() * x + frame.m11() * y + frame.m12() * z,
            frame.m20() * x + frame.m21() * y + frame.m22() * z,
            out
        )
        return frame.transformPosition(out)
    }
}
