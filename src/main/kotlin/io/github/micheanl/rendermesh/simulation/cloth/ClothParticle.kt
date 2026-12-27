package io.github.micheanl.rendermesh.simulation.cloth

import io.github.micheanl.rendermesh.animation.MorphWeights
import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.ffm.RigidWorld
import io.github.micheanl.rendermesh.geometry.Mesh
import org.joml.Matrix4x3dc
import org.joml.Vector3d

internal class ClothParticle(
    val rest: Vector3d,
    val weights: IntArray?,
    private val morphs: IntArray?,
) {
    var body = -1
    var pinned = false

    fun attach(
        pose: Pose?, root: Matrix4x3dc, expressions: MorphWeights?, world: RigidWorld?,
        source: Vector3d, target: Vector3d, temp: Vector3d,
    ) {
        source.set(rest)
        if (morphs != null && expressions != null) {
            for (i in morphs.indices step Mesh.MORPH_WORDS) {
                val weight = expressions.influence(morphs[i]).toDouble()
                if (weight == 0.0) continue
                temp.set(Float.fromBits(morphs[i + 1]).toDouble(), Float.fromBits(morphs[i + 2]).toDouble(),
                    Float.fromBits(morphs[i + 3]).toDouble())
                source.fma(weight, temp)
            }
        }
        if (world != null && body in 0 until world.count) {
            world.attach(body, source, target)
        } else {
            target.set(source)
            if (weights != null && pose != null) {
                target.zero()
                var total = 0
                for (packed in weights) {
                    val amount = packed ushr 16
                    if (amount == 0) continue
                    val matrix = pose.matrix(packed and 65535)
                    val x = source.x
                    val y = source.y
                    val z = source.z
                    temp.set(matrix.m00() * x + matrix.m10() * y + matrix.m20() * z + matrix.m30(),
                        matrix.m01() * x + matrix.m11() * y + matrix.m21() * z + matrix.m31(),
                        matrix.m02() * x + matrix.m12() * y + matrix.m22() * z + matrix.m32())
                    target.fma(amount.toDouble(), temp)
                    total += amount
                }
                if (total == 0) target.set(source) else target.div(total.toDouble())
            }
            root.transformPosition(target)
        }
    }
}
