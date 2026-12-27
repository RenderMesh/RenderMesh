package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ffm.NumericArrays
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.io.ImportIssue
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import org.w3c.dom.Element

internal class ColladaInputs(mesh: Element, private val arena: Arena) {
    class Values(element: Element, val values: FloatBuffer, semantic: String, repair: ModelBuilder? = null) {
        constructor(element: Element, arena: Arena, repair: ModelBuilder? = null) : this(
            element, array(requireNotNull(element.child("float_array")), arena), "", repair,
        )

        private val accessor = element.child("technique_common")?.child("accessor")
        val step = (accessor?.int("stride", 1) ?: 1).also { require(it > 0) }
        val start = accessor?.int("offset", 0) ?: 0
        private val columns = columns(semantic)
        val stride = columns?.size ?: step
        val count: Int

        init {
            val width = (columns?.maxOrNull()?.plus(1) ?: step).coerceAtMost(step)
            require(start in 0..values.limit())
            val remaining = values.limit() - start
            val available = if (remaining < width) 0 else 1 + (remaining - width) / step
            val declared = accessor?.int("count", remaining / step) ?: available
            require(declared >= 0)
            if (declared > available) {
                requireNotNull(repair).report(ImportIssue.Kind.REPAIRED,
                    "Limited COLLADA accessor ${element.id()} to $available of $declared rows")
            }
            count = minOf(declared, available)
        }

        private fun columns(semantic: String): IntArray? {
            if (semantic.isEmpty() || accessor == null) return null
            val parameters = accessor.children("param").take(step).map { it.getAttribute("name").uppercase() }.toList()
            if (parameters.size < 2 || parameters.all(String::isEmpty)) return null
            val names = when (semantic) {
                "POSITION", "NORMAL" -> "XYZ"
                "TEXCOORD" -> when {
                    "S" in parameters -> "ST"
                    "U" in parameters -> "UV"
                    else -> "XY"
                }
                "COLOR" -> "RGBA"
                else -> return null
            }
            val slots = names.map { parameters.indexOf(it.toString()) }.toIntArray()
            if (slots.all { it < 0 }) return parameters.indices.filter { parameters[it].isNotEmpty() }.toIntArray()
            return slots.copyOf(slots.indexOfLast { it >= 0 } + 1)
        }

        operator fun get(index: Int, component: Int): Float {
            require(index in 0 until count && component in 0 until stride)
            val offset = columns?.get(component) ?: component
            return if (offset < 0) 0f else values[start + index * step + offset]
        }

        fun axis(index: Int, component: Int): Float = if (component < stride) get(index, component) else 0f

        fun describe(header: ByteBuffer, slot: Int) {
            header.putInt(slot).putInt(count).putInt(start).putInt(step)
            repeat(4) { axis ->
                header.putInt(if (axis >= stride) -1 else columns?.get(axis) ?: axis)
            }
        }
    }

    class Attribute(val offset: Int, val values: Values)
    private val sources = mesh.children("source").associateBy { it.id() }
    private val vertices = mesh.children("vertices").associateBy { it.id() }
    private val arrays by lazy(LazyThreadSafetyMode.NONE) {
        sources.values.mapNotNull { it.child("float_array") }.associateBy { it.id() }
    }
    private val buffers = mutableMapOf<Element, FloatBuffer>()
    private val loaded = mutableMapOf<Pair<String, String>, Values>()

    private fun values(input: Element): Values {
        val key = input.getAttribute("semantic")
        val refId = input.ref("source")
        val id = if (refId in sources) refId else refId.substringAfterLast('/')
        return loaded.getOrPut(id to key) {
            val source = sources.getValue(id)
            val local = source.child("float_array")
            val ref = source.child("technique_common")?.child("accessor")?.ref("source")
            val data = if (ref.isNullOrBlank() || ref == local?.id()) requireNotNull(local) else {
                arrays[ref] ?: requireNotNull(local)
            }
            Values(source, buffers.getOrPut(data) { array(data, arena) }, key)
        }
    }

    fun vertices(): Map<String, Values> = buildMap {
        for (vertex in vertices.values) {
            for (input in vertex.children("input")) {
                val key = input.getAttribute("semantic")
                if (key in supported && input.int("set", 0) == 0) putIfAbsent(key, values(input))
            }
        }
    }

    fun positions(): Values? = vertices.values.firstNotNullOfOrNull { element ->
        element.children("input").firstOrNull { it.getAttribute("semantic") == "POSITION" }?.let(::values)
    }

    fun attributes(primitive: Element, out: ModelBuilder): Map<String, Attribute> {
        val inputs = mutableMapOf<String, Attribute>()
        fun bind(input: Element, offset: Int) {
            require(offset >= 0)
            val key = input.getAttribute("semantic")
            if (key == "VERTEX") {
                val id = input.ref("source")
                val vertex = vertices[id] ?: vertices[id.substringAfterLast('/')] ?: requireNotNull(vertices.values.singleOrNull()) {
                    "Unresolved COLLADA vertices $id"
                }.also {
                    out.report(ImportIssue.Kind.REPAIRED, "Bound missing vertices $id to the unique source ${it.id()}")
                }
                for (attr in vertex.children("input")) {
                    require(attr.getAttribute("semantic") != "VERTEX")
                    bind(attr, offset)
                }
            } else if (input.int("set", 0) == 0 && key in supported) {
                inputs[key] = Attribute(offset, values(input))
            }
        }
        for (input in primitive.children("input")) bind(input, input.int("offset", 0))
        return inputs
    }

    private companion object {
        val supported = setOf("POSITION", "NORMAL", "TEXCOORD", "COLOR")

        fun array(element: Element, arena: Arena): FloatBuffer =
            NumericArrays.floats(arena, element.textContent, element.getAttribute("count").toIntOrNull() ?: 0)
    }
}
