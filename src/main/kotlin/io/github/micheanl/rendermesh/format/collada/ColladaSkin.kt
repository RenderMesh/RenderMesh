package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ffm.ColladaStreams
import io.github.micheanl.rendermesh.ffm.NumericArrays
import io.github.micheanl.rendermesh.format.xml.*
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.IntBuffer
import java.util.StringTokenizer
import org.joml.Matrix4f
import org.w3c.dom.Element

internal class ColladaSkin(skin: Element, instance: Element, rig: ColladaRig, arena: Arena) {
    val transform = Matrix4f(rig.base)
    private val binding: MemorySegment

    init {
        skin.child("bind_shape_matrix")?.let { transform.mulAffine(it.matrix()) }
        val sources = skin.children("source").associateBy { it.id() }
        val bindings = requireNotNull(skin.child("joints")).inputs()
        val names = sources.getValue(bindings.getValue("JOINT").ref("source"))
        val references = names.child("IDREF_array")
        val lookup = rig.resolve(instance, references != null)
        val ids = StringTokenizer((references ?: requireNotNull(names.child("Name_array"))).textContent)
        val matrices = bindings["INV_BIND_MATRIX"]?.let { ColladaInputs.Values(sources.getValue(it.ref("source")), arena) }
        val components = FloatArray(16)
        val indices = IntArray(ids.countTokens()) { i ->
            val node = lookup.getValue(ids.nextToken())
            val inverse = matrices?.let {
                for (k in components.indices) components[k] = it[i, k]
                Matrix4f().set(components).transpose().also { matrix -> require(matrix.isAffine && matrix.isFinite) }
            }
            rig.bind(node, inverse)
        }
        val vertices = requireNotNull(skin.child("vertex_weights"))
        val inputs = vertices.inputs()
        val joint = inputs.getValue("JOINT")
        val weight = inputs.getValue("WEIGHT")
        require(joint.ref("source") == names.id())
        val values = ColladaInputs.Values(sources.getValue(weight.ref("source")), arena)
        val stride = Math.addExact(1, inputs.values.maxOf { it.int("offset", 0) })
        require(stride > 0)
        val unbound = rig.unboundIndex
        val layout = intArrayOf(
            stride, joint.int("offset", 0), weight.int("offset", 0), unbound, values.start, values.step, values.count,
        )
        binding = Arena.ofConfined().use { scratch ->
            val counts = NumericArrays.indices(scratch, requireNotNull(vertices.child("vcount")).textContent)
            require(counts.remaining() == vertices.int("count", counts.remaining()))
            val data = NumericArrays.indices(scratch, vertices.child("v")?.textContent.orEmpty())
            ColladaStreams.binding(arena, counts, data, indices, MemorySegment.ofBuffer(values.values), layout) {
                rig.bindShape(unbound)
            }
        }
    }

    fun emit(mesh: ModelBuilder, first: Int, points: IntBuffer) = ColladaStreams.weights(mesh, first, binding, points)
}

internal fun Element.inputs() = children("input").associateBy { it.getAttribute("semantic") }
