package io.github.micheanl.rendermesh.render

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.geometry.PosedMesh
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.TextureTransform
import io.github.micheanl.rendermesh.material.entityColor
import io.github.micheanl.rendermesh.material.entityOpaque
import kotlin.math.cos
import kotlin.math.sin
import net.minecraft.util.ARGB
import org.joml.Vector2f
import org.joml.Vector3f

internal class ModelVertices(private val geometry: PosedMesh) {
    private val mesh = geometry.mesh

    fun range(part: MeshPart) = Range(part)

    inner class Range(part: MeshPart) {
        private val material = part.material
        val linearVertices = mesh.hasVertexColors && material.linearColor != null
        private val primitive = part.topology
        private val start = part.firstIndex
        private val end = start + part.indexCount
        private val uv = part.material.baseColorMap?.transform
            ?: (part.material.surface as? PackedPbr)?.primaryMap?.transform ?: TextureTransform.IDENTITY
        private val xx = cos(uv.rotation) * uv.scaleU
        private val xy = -sin(uv.rotation) * uv.scaleV
        private val yx = sin(uv.rotation) * uv.scaleU
        private val yy = cos(uv.rotation) * uv.scaleV

        fun draw(
            pose: PoseStack.Pose, output: VertexConsumer, light: Int, overlay: Int, tint: Int, topology: PrimitiveTopology,
        ) {
            if (geometry.isClosed) return
            if (primitive != Topology.TRIANGLES) {
                drawPrimitives(pose, output, tint, topology)
                return
            }
            val quads = topology == PrimitiveTopology.QUADS
            require(quads || topology == PrimitiveTopology.TRIANGLES) { "Expected a triangle or quad render type" }
            val tmp = scratch.get()
            var i = start
            while (i < end) {
                val a = mesh.indexAt(i)
                val b = mesh.indexAt(i + 1)
                val c = mesh.indexAt(i + 2)
                i += 3
                if (!mesh.hasNormals) tmp.faceNormal(geometry, a, b, c)
                emit(a, tmp, pose, output, light, overlay, tint)
                emit(b, tmp, pose, output, light, overlay, tint)
                emit(c, tmp, pose, output, light, overlay, tint)
                if (quads) {
                    val d = when {
                        !mesh.hasNormals || i == end -> -1
                        mesh.indexAt(i) == a && mesh.indexAt(i + 1) == c -> mesh.indexAt(i + 2)
                        mesh.indexAt(i) == c && mesh.indexAt(i + 2) == a -> mesh.indexAt(i + 1)
                        else -> -1
                    }
                    if (d >= 0) i += 3
                    emit(if (d < 0) c else d, tmp, pose, output, light, overlay, tint)
                }
            }
        }

        private fun drawPrimitives(pose: PoseStack.Pose, output: VertexConsumer, tint: Int, topology: PrimitiveTopology) {
            val lines = primitive == Topology.LINES
            require(if (lines) topology == PrimitiveTopology.LINES || topology == PrimitiveTopology.DEBUG_LINES
                else topology == PrimitiveTopology.POINTS)
            val tmp = scratch.get()
            val direction = tmp.normal
            for (i in start until end) {
                val vertex = mesh.indexAt(i)
                val point = pose.pose().transformPosition(geometry.position(vertex, tmp.position))
                if (lines && (i - start) % 2 == 0) {
                    pose.pose().transformPosition(geometry.position(mesh.indexAt(i + 1), direction)).sub(point)
                    if (direction.lengthSquared() > 1e-20f) direction.normalize() else direction.set(0f, 1f, 0f)
                }
                val target = output.addVertex(point.x, point.y, point.z).setColor(color(vertex, tint))
                if (lines) target.setNormal(direction.x, direction.y, direction.z)
                target.setLineWidth(1f)
            }
        }

        private fun color(vertex: Int, tint: Int) = if (mesh.hasVertexColors) {
            val raw = geometry.color(vertex)
            val color = when {
                linearVertices -> material.entityColor(raw)
                material.entityOpaque -> raw.withAlpha(255)
                else -> raw
            }
            ARGB.multiply(tint, color.argb)
        } else tint

        private fun emit(
            vertex: Int, tmp: Scratch, pose: PoseStack.Pose, output: VertexConsumer, light: Int, overlay: Int, tint: Int,
        ) {
            val point = pose.pose().transformPosition(geometry.position(vertex, tmp.position))
            val normal = geometry.normal(vertex, tmp.normal)
            if (normal.lengthSquared() < 1e-20f) {
                if (mesh.hasNormals) normal.set(0f, 1f, 0f) else normal.set(tmp.face)
            }
            pose.transformNormal(normal, normal)
            val coordinates = geometry.uv(vertex, tmp.uv)
            val u = coordinates.x
            val v = coordinates.y
            val color = color(vertex, tint)
            output.addVertex(point.x, point.y, point.z, color, xx * u + xy * v + uv.offsetU, yx * u + yy * v + uv.offsetV,
                overlay, light, normal.x, normal.y, normal.z)
        }
    }

    private class Scratch {
        val uv = Vector2f()
        val position = Vector3f()
        val normal = Vector3f()
        val face = Vector3f()

        fun faceNormal(geometry: PosedMesh, a: Int, b: Int, c: Int) {
            geometry.position(a, position)
            geometry.position(b, face).sub(position)
            geometry.position(c, normal).sub(position)
            face.cross(normal)
            if (face.lengthSquared() > 1e-20f) face.normalize() else face.set(0f, 1f, 0f)
        }
    }

    private companion object {
        val scratch = ThreadLocal.withInitial(::Scratch)
    }
}
