package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.collada.ColladaInputs.Values
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.io.ImportIssue
import java.nio.IntBuffer
import java.util.StringTokenizer
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Vector2f
import org.joml.Vector3f
import org.joml.Vector4f
import org.w3c.dom.Element

internal class ColladaMorphs(
    private val base: ColladaMesh, operations: List<Element>, geometries: Map<String, ColladaMesh>,
    first: Int, register: (String, IntRange) -> Unit,
) {
    private class Target(val name: String, val geometry: ColladaMesh, val weight: Float)
    private class Layer(val targets: List<Target>, val range: IntRange, val relative: Boolean) {
        var reducedBy: IntRange? = null
    }
    private class Instance(val first: Int, val indices: IntBuffer, val transform: Matrix4f) {
        val normals = transform.normal(Matrix3f())
    }

    private val layers = ArrayList<Layer>()
    private val instances = ArrayList<Instance>()
    private val repaired = ArrayList<String>()
    val end: Int

    init {
        var index = first
        for (morph in operations) {
            val owner = (morph.parentNode as Element).id()
            val sources = morph.children("source").associateBy { it.id() }
            val inputs = requireNotNull(morph.child("targets")).inputs()
            fun source(key: String) = sources.getValue(inputs.getValue(key).ref("source"))
            val ids = source("MORPH_TARGET")
            val names = ids.column(ids.child("IDREF_array") ?: requireNotNull(ids.child("Name_array")), "MORPH_TARGET")
            val channel = source("MORPH_WEIGHT")
            val values = channel.column(requireNotNull(channel.child("float_array")), "MORPH_WEIGHT")
            require(names.isNotEmpty() && values.size == names.size) { "Mismatched targets and weights on $owner" }
            val targets = names.mapIndexed { i, name ->
                val id = name.removePrefix("#")
                val target = requireNotNull(geometries[id]) { "Missing morph target $id on $owner" }
                Target("$owner/$id", target, values[i].toFloat())
            }
            val range = index until Math.addExact(index, names.size)
            val keys = mutableSetOf(channel.id(), channel.child("float_array")?.id(), "$owner/weights", "$owner/${channel.id()}")
            if (channel.hasAttribute("sid")) keys.add("$owner/${channel.getAttribute("sid")}")
            for (key in keys) if (!key.isNullOrEmpty()) register(key, range)
            val method = morph.getAttribute("method").ifEmpty { "NORMALIZED" }
            require(method == "RELATIVE" || method == "NORMALIZED") { "Unsupported morph method $method" }
            layers.add(Layer(targets, range, method == "RELATIVE"))
            index += targets.size
        }
        end = index
        var outer: IntRange? = null
        for (i in layers.indices.reversed()) {
            val layer = layers[i]
            layer.reducedBy = outer
            if (!layer.relative) outer = layer.range
        }
    }

    private fun Element.column(array: Element, semantic: String): List<String> {
        val tokens = StringTokenizer(array.textContent)
        val entries = List(tokens.countTokens()) { tokens.nextToken() }
        val accessor = child("technique_common")?.child("accessor") ?: return entries
        val column = accessor.children("param").indexOfFirst { it.getAttribute("name") == semantic }.coerceAtLeast(0)
        val step = accessor.int("stride", 1)
        val start = Math.addExact(accessor.int("offset", 0), column)
        require(start in 0..entries.size && column < step)
        val available = Math.ceilDiv(entries.size - start, step)
        val count = accessor.int("count", available)
        require(count >= 0)
        if (count > available) repaired.add("Limited ${id()} to $available array entries instead of $count")
        return List(minOf(count, available)) { entries[start + it * step] }
    }

    fun record(transform: Matrix4f, first: Int, points: IntBuffer) {
        if (points.hasRemaining()) instances.add(Instance(first, points, transform))
    }

    fun emit(mesh: ModelBuilder) {
        for (message in repaired) mesh.report(ImportIssue.Kind.REPAIRED, message)
        for (layer in layers) {
            check(mesh.morphCount == layer.range.first)
            for (target in layer.targets) {
                val delta = Delta(base.vertices, target.geometry.vertices, layer.relative)
                for (instance in instances) delta.emit(mesh, instance)
                mesh.endMorph(target.name, target.weight, layer.reducedBy)
            }
        }
    }

    private class Delta(base: Map<String, Values>, target: Map<String, Values>, private val relative: Boolean) {
        private val positions = Channel(base.getValue("POSITION"), target.getValue("POSITION"), relative)
        private val normals = channel(base, target, "NORMAL", relative)
        private val texCoords = channel(base, target, "TEXCOORD", relative)
        private val colors = channel(base, target, "COLOR", relative)
        private val p = Vector3f()
        private val n = Vector3f()
        private val rest = Vector3f()
        private val uv = Vector2f()
        private val color = Vector4f()

        fun emit(mesh: ModelBuilder, instance: Instance) {
            for (v in 0 until instance.indices.limit()) {
                val i = instance.indices[v]
                instance.transform.transformDirection(positions[i, 0], positions[i, 1], positions[i, 2], p)
                val normal = normals?.run {
                    instance.normals.transform(base[i, 0], base.axis(i, 1), base.axis(i, 2), rest)
                    instance.normals.transform(target[i, 0], target.axis(i, 1), target.axis(i, 2), n)
                    if (!relative) n.sub(rest)
                    if (rest.lengthSquared() > 0f) n.div(rest.length())
                    n.takeUnless { it.lengthSquared() == 0f }
                }
                val coordinates = texCoords?.run {
                    uv.set(get(i, 0), -get(i, 1)).takeUnless { it.lengthSquared() == 0f }
                }
                val tint = colors?.run {
                    color.set(get(i, 0), get(i, 1), get(i, 2), alpha(i)).takeUnless { it.lengthSquared() == 0f }
                }
                if (normal == null && coordinates == null && tint == null && p.lengthSquared() == 0f) continue
                mesh.morphOffset(instance.first + v, p, normal, null, coordinates, tint)
            }
        }

        private fun channel(base: Map<String, Values>, target: Map<String, Values>, key: String, relative: Boolean): Channel? {
            val source = base[key] ?: return null
            return Channel(source, target[key] ?: return null, relative)
        }
    }

    private class Channel(val base: Values, val target: Values, private val relative: Boolean) {
        init {
            require(target.count >= base.count) { "Too few vertices in COLLADA morph target" }
        }

        operator fun get(index: Int, axis: Int) =
            target.axis(index, axis) - if (relative) 0f else base.axis(index, axis)

        fun alpha(index: Int): Float {
            val original = if (relative) 0f else if (base.stride > 3) base[index, 3] else 1f
            return if (target.stride > 3) target[index, 3] - original else 0f
        }
    }
}
