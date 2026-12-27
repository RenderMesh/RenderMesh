package io.github.micheanl.rendermesh.internal.storage

import io.github.micheanl.rendermesh.animation.MorphTarget
import io.github.micheanl.rendermesh.ffm.Geometry
import io.github.micheanl.rendermesh.ffm.ImportedScene
import io.github.micheanl.rendermesh.geometry.Mesh
import java.nio.ByteBuffer
import org.joml.Vector2fc
import org.joml.Vector3fc
import org.joml.Vector4fc

internal class MorphDeltaBuffer : AutoCloseable {
    private val starts = NativeBuffer()
    private val offsets = NativeBuffer()
    private val vectors = NativeBuffer()
    private val surface = NativeBuffer()
    private val names = ArrayList<String>()
    private val ends = ArrayList<Int>()
    private val weights = ArrayList<Float>()
    private var layers: MutableMap<Int, IntRange>? = null
    private var imported: List<MorphTarget>? = null
    val count get() = imported?.size ?: names.size
    fun indexOf(name: String) = names.indexOf(name)
    val ranges get() = starts.optionalView()
    val deltas get() = offsets.optionalView()
    val directions get() = vectors.optionalView()
    val attributes get() = surface.optionalView()

    fun offset(vertex: Int, x: Float, y: Float, z: Float) {
        require(x.isFinite() && y.isFinite() && z.isFinite())
        offsets.reserve(STRIDE).putInt(vertex).putFloat(x).putFloat(y).putFloat(z)
    }

    fun offset(
        vertex: Int, position: Vector3fc, normal: Vector3fc?, tangent: Vector3fc?, uv: Vector2fc?, color: Vector4fc?,
    ) {
        offset(vertex, position.x(), position.y(), position.z())
        val count = offsets.data.position() / STRIDE
        if (normal != null || tangent != null) {
            val target = vectors.attribute(count, STRIDE)
            target.putVector(normal)
            target.putVector(tangent)
        }
        if (uv != null || color != null) {
            val target = surface.attribute(count, STRIDE)
            if (color == null) target.putLong(0L) else {
                target.putHalf(color.x())
                target.putHalf(color.y())
                target.putHalf(color.z())
                target.putHalf(color.w())
            }
            target.putHalf(uv?.x() ?: 0f)
            target.putHalf(uv?.y() ?: 0f)
            target.putInt(0)
        }
    }

    private fun ByteBuffer.putVector(value: Vector3fc?) {
        if (value == null) putLong(0L) else {
            putHalf(value.x())
            putHalf(value.y())
            putHalf(value.z())
            putShort(0)
        }
    }

    private fun ByteBuffer.putHalf(value: Float) {
        require(value in -65504f..65504f)
        putShort(java.lang.Float.floatToFloat16(value))
    }

    fun end(name: String, defaultWeight: Float, reducedBy: IntRange? = null) {
        require(defaultWeight.isFinite())
        if (reducedBy != null) {
            require(!reducedBy.isEmpty() && reducedBy.first > count)
            val map = layers ?: HashMap<Int, IntRange>().also { layers = it }
            map[count] = reducedBy
        }
        names.add(name)
        weights.add(defaultWeight)
        ends.add(offsets.data.position() / STRIDE)
    }

    fun attach(scene: ImportedScene) {
        val targets = scene.targets ?: return
        scene.ranges?.let(starts::attach)
        scene.deltas?.let(offsets::attach)
        scene.directions?.let(vectors::attach)
        scene.attributes?.let(surface::attach)
        imported = List(targets.remaining() / 24) {
            val name = scene.string(targets)
            val radius = targets.float
            val weight = targets.float
            val first = targets.int
            val end = targets.int
            MorphTarget(name, radius, weight, if (end > first) first until end else null)
        }
    }

    fun finish(vertices: Int): List<MorphTarget> {
        imported?.let { return it }
        val bytes = offsets.data.position()
        require(bytes / STRIDE == (ends.lastOrNull() ?: 0)) { "Unfinished morph" }
        val radii = FloatArray(names.size)
        if (bytes > 0) {
            val ranges = starts.block(0, Math.addExact(vertices, 1), Int.SIZE_BYTES)
            val positions = offsets.readOnly()
            offsets.replace(bytes) { target ->
                vectors.reorder(bytes) { normals, directions ->
                    surface.reorder(bytes) { colors, attributes ->
                        Geometry.morphs(ends, positions, normals, colors, ranges, target, directions, attributes, radii)
                    }
                }
            }
        }
        return names.mapIndexed { i, name ->
            val layer = layers?.get(i)
            require(layer == null || layer.last < count)
            MorphTarget(name, radii[i], weights[i], layer)
        }
    }

    private inline fun NativeBuffer.reorder(bytes: Int, write: (ByteBuffer?, ByteBuffer?) -> Unit) {
        if (data.position() == 0) return write(null, null)
        pad(bytes / STRIDE, STRIDE)
        val source = readOnly()
        replace(bytes) { write(source, it) }
    }

    override fun close() {
        starts.close()
        offsets.close()
        vectors.close()
        surface.close()
    }

    companion object {
        const val STRIDE = Mesh.MORPH_WORDS * Int.SIZE_BYTES
    }
}
