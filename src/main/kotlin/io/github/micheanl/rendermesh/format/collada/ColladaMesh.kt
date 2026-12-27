package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ffm.ColladaStreams
import io.github.micheanl.rendermesh.ffm.NumericArrays
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.io.ImportIssue
import io.github.micheanl.rendermesh.material.Material
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.w3c.dom.Element

internal class ColladaMesh(private val mesh: Element, private val arena: Arena) {
    private val inputs = ColladaInputs(mesh, arena)
    val vertices by lazy(LazyThreadSafetyMode.NONE) { inputs.vertices() }

    private enum class Primitive(val tag: String, val kind: Topology = Topology.TRIANGLES, val expansion: Int = 1) {
        CLOUD("", Topology.POINTS),
        POINTS("points", Topology.POINTS),
        LINES("lines", Topology.LINES),
        LINE_STRIP("linestrips", Topology.LINES, 2),
        TRIANGLES("triangles"),
        STRIP("tristrips", expansion = 3),
        FAN("trifans", expansion = 3),
        POLYGONS("polygons", expansion = 3),
        POLYLIST("polylist", expansion = 3),
    }

    fun emit(
        out: ModelBuilder, transform: Matrix4f, bindings: Map<String, String>, materials: ColladaMaterials,
        name: String, skin: ColladaSkin? = null, rigid: Int = -1, morphs: ColladaMorphs? = null,
    ) {
        fun write(mode: Primitive, element: Element?, attributes: Map<String, ColladaInputs.Attribute>) =
            Arena.ofConfined().use { scratch ->
                val stride = element?.let { Math.addExact(1, it.children("input").maxOf { input -> input.int("offset", 0) }) } ?: 1
                require(stride > 0)
                val faces = if (element == null) MemorySegment.NULL else {
                    val text = element.children("p").joinToString("\u0001") { it.textContent }
                    val data = scratch.allocateFrom(text)
                    data.asSlice(0, data.byteSize() - 1)
                }
                val positions = attributes.getValue("POSITION").values
                val capacity = if (element == null) positions.count else {
                    val size = NumericArrays.indexCount(faces)
                    require(size % stride == 0)
                    size / stride
                }
                if (capacity == 0) return@use
                val counts = if (mode == Primitive.POLYLIST) {
                    NumericArrays.indices(scratch, requireNotNull(element?.child("vcount")).textContent)
                } else null
                val first = out.vertexCount
                val header = scratch.allocate(208, 4).asByteBuffer().order(LITTLE_ENDIAN)
                transform.get(0, header)
                header.position(64).putInt(first).putInt(stride).putInt(mode.ordinal)
                header.putInt(if (transform.properties() and Matrix4fc.PROPERTY_ORTHONORMAL.toInt() != 0) 1 else 0)
                val sources = Array(semantics.size) { i ->
                    val attribute = attributes[semantics[i]]
                    if (attribute == null) {
                        header.putInt(-1).position(header.position() + 28)
                        MemorySegment.NULL
                    } else {
                        attribute.values.describe(header, attribute.offset)
                        MemorySegment.ofBuffer(attribute.values.values)
                    }
                }
                val entries = if (skin == null && morphs == null) 0 else capacity
                val mapping = (if (morphs == null) scratch else arena).allocate(4L + entries * 4L, 4)
                ColladaStreams.geometry(
                    out, mode.kind, capacity, Math.multiplyExact(capacity, mode.expansion),
                    header.flip(), faces, counts, sources, mapping,
                )
                if (mapping.get(JAVA_INT, 0) and 1 != 0) {
                    out.report(ImportIssue.Kind.REPAIRED, "Projected missing or non-finite UV coordinates on $name")
                }
                if (out.vertexCount > first) {
                    if (entries > 0) {
                        val points = mapping.asSlice(4, (out.vertexCount - first) * 4L).asByteBuffer().order(LITTLE_ENDIAN).asIntBuffer()
                        skin?.emit(out, first, points)
                        morphs?.record(transform, first, points)
                    }
                    if (skin == null && rigid >= 0) out.rigidWeights(first, rigid)
                }
            }

        var indexed = false
        for (primitive in mesh.children()) {
            val type = primitives[primitive.localName] ?: continue
            indexed = true
            write(type, primitive, inputs.attributes(primitive, out))
            val symbol = primitive.getAttribute("material")
            out.endPart(materials[bindings[symbol] ?: symbol], name)
        }
        if (!indexed) {
            val positions = inputs.positions() ?: return
            if (positions.count == 0) return
            write(Primitive.CLOUD, null, mapOf("POSITION" to ColladaInputs.Attribute(0, positions)))
            out.endPart(Material.DEFAULT, name)
        }
    }

    private companion object {
        val semantics = arrayOf("POSITION", "NORMAL", "TEXCOORD", "COLOR")
        val primitives = Primitive.entries.associateBy { it.tag }
    }
}
