package io.github.micheanl.rendermesh.format

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.animation.ExpressionGroup
import io.github.micheanl.rendermesh.animation.ExpressionOverride
import io.github.micheanl.rendermesh.animation.Joint
import io.github.micheanl.rendermesh.animation.Skeleton
import io.github.micheanl.rendermesh.dynamics.ClothPatch
import io.github.micheanl.rendermesh.dynamics.ModelDynamics
import io.github.micheanl.rendermesh.dynamics.RigidBody
import io.github.micheanl.rendermesh.dynamics.RigidBodyJoint
import io.github.micheanl.rendermesh.ffm.ImportedScene
import java.nio.ByteBuffer
import org.joml.Matrix4f
import org.joml.Vector3f

internal fun ImportedScene.attachRig(mesh: ModelBuilder) {
    bones?.let { data ->
        mesh.skeleton = Skeleton(List(data.remaining() / 152) {
            val name = string(data)
            val role = string(data).ifEmpty { null }
            val parent = data.int
            val bound = data.int != 0
            val rest = Matrix4f(data)
            data.position(data.position() + 64)
            val inverse = if (bound) Matrix4f(data) else null
            data.position(data.position() + 64)
            Joint(name, parent, rest, inverse, role)
        })
    }
    expressions?.let { data ->
        while (data.hasRemaining()) {
            val name = string(data)
            mesh.expression(name) {
                val flags = data.int
                isFlip = flags and 1 != 0
                isBinary = flags and 2 != 0
                group = ExpressionGroup.entries[flags ushr 2 and 3]
                overrideBlink = ExpressionOverride.entries[flags ushr 4 and 3]
                overrideMouth = ExpressionOverride.entries[flags ushr 6 and 3]
                overrideLookAt = ExpressionOverride.entries[flags ushr 8 and 3]
                repeat(data.int) { add(data.int, data.float) }
            }
        }
    }
    val bodies = bodies
    val constraints = constraints
    val cloth = cloth
    if (bodies != null || constraints != null || cloth != null) {
        mesh.dynamics = ModelDynamics(
            bodies?.records(84) { body(it) }.orEmpty(),
            constraints?.records(116) { constraint(it) }.orEmpty(),
            if (cloth == null) emptyList() else buildList { while (cloth.hasRemaining()) add(patch(cloth)) },
        )
    }
}

private inline fun <T> ByteBuffer.records(stride: Int, read: (ByteBuffer) -> T) = List(remaining() / stride) { read(this) }

private fun ByteBuffer.vector() = Vector3f(float, float, float)

private fun ImportedScene.body(data: ByteBuffer) = RigidBody(
    string(data), data.int, data.int, data.int, RigidBody.Shape.entries[data.int],
    data.vector(), data.vector(), data.vector(), data.float, data.float, data.float, data.float, data.float,
    RigidBody.Mode.entries[data.int],
)

private fun ImportedScene.constraint(data: ByteBuffer) = RigidBodyJoint(
    string(data), RigidBodyJoint.Type.entries[data.int], data.int, data.int, data.vector(), data.vector(),
    data.vector(), data.vector(), data.vector(), data.vector(), data.vector(), data.vector(),
)

private fun ImportedScene.patch(data: ByteBuffer) = ClothPatch(
    string(data), data.int, data.int != 0, data.int, data.int, data.float, data.float, data.float, data.float, data.float,
    data.float, data.int, data.float, data.float,
    List(data.int) { ClothPatch.Anchor(data.int, data.int, data.int != 0) }, IntArray(data.int) { data.int },
)
