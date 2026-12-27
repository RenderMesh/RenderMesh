package io.github.micheanl.rendermesh.collision

import kotlin.math.sqrt
import kotlin.math.withSign
import org.joml.Vector3d
import org.joml.Vector3dc

sealed class Shape {
    internal abstract fun support(x: Double, y: Double, z: Double, out: Vector3d): Vector3d

    class Cuboid(val x: Double, val y: Double, val z: Double) : Shape() {
        init {
            require(x > 0 && y > 0 && z > 0 && (x + y + z).isFinite())
        }

        override fun support(x: Double, y: Double, z: Double, out: Vector3d): Vector3d =
            out.set(this.x.withSign(x), this.y.withSign(y), this.z.withSign(z))
    }

    class Sphere(val radius: Double) : Shape() {
        init {
            require(radius > 0 && radius.isFinite())
        }

        override fun support(x: Double, y: Double, z: Double, out: Vector3d): Vector3d =
            out.set(x, y, z).normalize(radius)
    }

    class Capsule(val radius: Double, val halfLength: Double) : Shape() {
        init {
            require(radius > 0 && halfLength >= 0 && (radius + halfLength).isFinite())
        }

        override fun support(x: Double, y: Double, z: Double, out: Vector3d): Vector3d =
            out.set(x, y, z).normalize(radius).add(0.0, halfLength.withSign(y), 0.0)
    }

    class Cylinder(val radius: Double, val halfHeight: Double) : Shape() {
        init {
            require(radius > 0 && halfHeight > 0 && (radius + halfHeight).isFinite())
        }

        override fun support(x: Double, y: Double, z: Double, out: Vector3d): Vector3d {
            val r = x * x + z * z
            val factor = if (r == 0.0) 0.0 else radius / sqrt(r)
            return out.set(x * factor, halfHeight.withSign(y), z * factor)
        }
    }

    class Hull(points: List<Vector3dc>) : Shape() {
        private val vertices = DoubleArray(points.size * 3) { i -> points[i / 3][i % 3] }

        init {
            require(points.size >= 4 && vertices.all(Double::isFinite))
        }

        override fun support(x: Double, y: Double, z: Double, out: Vector3d): Vector3d {
            var best = Double.NEGATIVE_INFINITY
            var index = 0
            for (i in vertices.indices step 3) {
                val dot = x * vertices[i] + y * vertices[i + 1] + z * vertices[i + 2]
                if (dot > best) {
                    best = dot
                    index = i
                }
            }
            return out.set(vertices[index], vertices[index + 1], vertices[index + 2])
        }
    }
}
