package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.animation.JointSampler
import io.github.micheanl.rendermesh.format.xml.*
import java.lang.foreign.Arena
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import org.joml.Matrix4f
import org.joml.Vector3f
import org.w3c.dom.Element

internal class ColladaTransform(item: Element) {
    val type = item.localName
    val name = item.getAttribute("sid").ifEmpty { type }
    val values = item.textContent.floats()
    val adjustedLookAt: Boolean
    val adjustedSkew: Boolean
    val angleOffset get() = if (type == "skew") 0 else 3

    init {
        require(values.size == when (type) {
            "matrix" -> 16
            "lookat" -> 9
            "skew" -> 7
            "rotate" -> 4
            else -> 3
        })
        require(values.all { it.isFinite() })
        adjustedLookAt = type == "lookat" && orthogonalize(values)
        adjustedSkew = type == "skew" && skew(values, null)
    }

    private fun orthogonalize(v: FloatArray): Boolean {
        val forward = Vector3f(v[3] - v[0], v[4] - v[1], v[5] - v[2])
        require(forward.lengthSquared() > 0f) { "COLLADA look-at target coincides with its origin" }
        val up = Vector3f(v[6], v[7], v[8])
        forward.normalize()
        if (up.cross(forward).lengthSquared() > 1e-12f) return false
        val axis = forward.minComponent()
        for (i in 0..2) v[6 + i] = if (i == axis) 1f else 0f
        return true
    }

    private fun skew(v: FloatArray, out: Matrix4f?): Boolean {
        val angle = Math.toRadians(v[0].toDouble())
        val length = sqrt(v[4].toDouble() * v[4] + v[5].toDouble() * v[5] + v[6].toDouble() * v[6])
        require(length > 0)
        val tx = v[4] / length
        val ty = v[5] / length
        val tz = v[6] / length
        val parallel = v[1] * tx + v[2] * ty + v[3] * tz
        val x = v[1] - tx * parallel
        val y = v[2] - ty * parallel
        val z = v[3] - tz * parallel
        val height = sqrt(x * x + y * y + z * z)
        require(height > abs(parallel) * 1e-12) { "Parallel COLLADA skew axes" }
        val separation = atan2(height, parallel)
        val remaining = separation - angle
        val singular = remaining <= 1e-7 || remaining >= Math.PI - 1e-7
        if (out == null) return singular
        val shift = if (singular) {
            require(abs(angle) < Math.PI / 2)
            tan(angle)
        } else sin(angle) / (sin(separation) * sin(remaining))
        val scale = shift / height
        out.set(
            (1 + tx * x * scale).toFloat(), (ty * x * scale).toFloat(), (tz * x * scale).toFloat(), 0f,
            (tx * y * scale).toFloat(), (1 + ty * y * scale).toFloat(), (tz * y * scale).toFloat(), 0f,
            (tx * z * scale).toFloat(), (ty * z * scale).toFloat(), (1 + tz * z * scale).toFloat(), 0f,
            0f, 0f, 0f, 1f,
        )
        return singular
    }

    fun apply(matrix: Matrix4f, v: FloatArray, scratch: Matrix4f) {
        when (type) {
            "matrix" -> {
                scratch.set(v).transpose()
                require(scratch.isAffine)
                matrix.mulAffine(scratch)
            }
            "translate" -> matrix.translate(v[0], v[1], v[2])
            "lookat" -> {
                scratch.setLookAt(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8]).invertAffine()
                matrix.mulAffine(scratch)
            }
            "rotate" -> matrix.rotate(Math.toRadians(v[3].toDouble()).toFloat(), v[0], v[1], v[2])
            "skew" -> {
                skew(v, scratch)
                matrix.mulAffine(scratch)
            }
            "scale" -> matrix.scale(v[0], v[1], v[2])
        }
    }
}

private class CurveTarget(val offset: Int, val curve: ColladaCurve)
private class Operation(val transform: ColladaTransform, val targets: Array<CurveTarget>)

private class ColladaTrack(
    node: ColladaNode, channels: Map<ColladaTransform, List<CurveTarget>>, private val start: Float,
) : JointSampler {
    private val operations = node.transforms.map { Operation(it, channels[it].orEmpty().toTypedArray()) }.toTypedArray()
    private val inverse = Matrix4f()

    init {
        val tmp = Matrix4f()
        for (transform in node.transforms) transform.apply(inverse, transform.values, tmp)
        inverse.invertAffine()
        require(inverse.isFinite)
    }

    override fun sample(seconds: Float, localDelta: Matrix4f) {
        val tmp = scratch.get()
        localDelta.set(inverse)
        for (op in operations) {
            val values = op.transform.values
            if (op.targets.isEmpty()) op.transform.apply(localDelta, values, tmp.matrix)
            else {
                values.copyInto(tmp.values)
                for (target in op.targets) target.curve.sample(seconds + start, tmp.values, target.offset)
                op.transform.apply(localDelta, tmp.values, tmp.matrix)
            }
        }
    }

    private class Scratch {
        val values = FloatArray(16)
        val matrix = Matrix4f()
    }

    private companion object {
        val scratch = ThreadLocal.withInitial(::Scratch)
    }
}

internal class ColladaAnimations(
    root: Element, private val nodes: List<ColladaNode>, private val arena: Arena,
    private val morphs: Map<String, List<IntRange>>,
) {
    private val sources = HashMap<String, Element>()
    private val samplers = HashMap<String, Element>()
    private val animations = HashMap<String, Element>()
    private val curves = HashMap<Pair<String, Int>, ColladaCurve>()
    private val libraries = root.children("library_animations").toList()
    private val clips = root.children("library_animation_clips").flatMap { it.children("animation_clip") }.toList()
    private val targets = nodes.groupBy { it.source.id() }

    init {
        val pending = ArrayDeque(libraries)
        while (pending.isNotEmpty()) {
            val group = pending.removeFirst()
            for (element in group.children()) {
                when (element.localName) {
                    "source" -> sources[element.id()] = element
                    "sampler" -> samplers[element.id()] = element
                    "animation" -> {
                        if (element.hasAttribute("id")) animations[element.id()] = element
                        pending.addLast(element)
                    }
                }
            }
        }
    }

    fun emit(mesh: ModelBuilder, rig: ColladaRig) {
        if (clips.isEmpty()) {
            val single = libraries.singleOrNull()?.children("animation")?.singleOrNull()
            val name = single?.getAttribute("name").orEmpty().ifEmpty { single?.id().orEmpty().ifEmpty { "animation" } }
            emit(mesh, rig, name, 0f, null, libraries)
        } else for ((index, clip) in clips.withIndex()) {
            val name = clip.getAttribute("name").ifEmpty { clip.id().ifEmpty { "animation_$index" } }
            val start = clip.float("start")
            val end = if (clip.hasAttribute("end")) clip.float("end") else null
            val parts = clip.children("instance_animation").map { animations.getValue(it.ref()) }.toList()
            emit(mesh, rig, name, start, end, parts)
        }
    }

    private fun emit(
        mesh: ModelBuilder, rig: ColladaRig, name: String, start: Float, end: Float?, groups: List<Element>,
    ) {
        val tracks = LinkedHashMap<ColladaNode, MutableMap<ColladaTransform, MutableList<CurveTarget>>>()
        val weights = LinkedHashMap<Int, CurveTarget>()
        var last = start
        for (group in groups) {
            val channels = group.getElementsByTagNameNS("*", "channel")
            for (i in 0 until channels.length) {
                val channel = channels.item(i) as Element
                val target = channel.getAttribute("target")
                val path = target.substringBeforeLast('/').split('/')
                val destination = target.substringAfterLast('/')
                val sid = destination.substringBefore('(').substringBefore('.')
                val component = component(destination) ?: continue
                val id = channel.ref("source")
                fun curve(width: Int) = curves.getOrPut(id to width) {
                    ColladaCurve(samplers.getValue(id), sources, arena, width)
                }.also { last = maxOf(last, it.end) }
                val ranges = morphs[target.substringBefore('(')]
                if (ranges != null) {
                    for (range in ranges) {
                        val first = range.first + maxOf(component, 0)
                        require(first in range)
                        val width = if (component < 0) range.last - first + 1 else 1
                        val curve = curve(width)
                        repeat(width) { weights[first + it] = CurveTarget(it, curve) }
                    }
                    continue
                }
                for (node in targetsFor(path)) {
                    val transform = node.transforms.firstOrNull { it.name == sid } ?: continue
                    val offset = if (destination.endsWith(".ANGLE")) transform.angleOffset else maxOf(component, 0)
                    val width = if (component < 0) transform.values.size else 1
                    require(offset < transform.values.size)
                    val curve = curve(width)
                    val operations = tracks.getOrPut(node) { HashMap() }
                    operations.getOrPut(transform) { ArrayList() }.add(CurveTarget(offset, curve))
                }
            }
        }
        if (tracks.isEmpty() && weights.isEmpty()) return
        val duration = (end ?: last) - start
        mesh.animation(name) {
            for ((node, track) in tracks) joint(rig.register(node), duration, ColladaTrack(node, track, start))
            for ((index, track) in weights) {
                weights(index, 1, duration) { time, _ -> track.curve.value(time + start, track.offset) }
            }
        }
    }

    private fun targetsFor(path: List<String>): List<ColladaNode> {
        if (path.size == 1) return targets[path[0]].orEmpty()
        return nodes.filter { target ->
            var node: ColladaNode? = target
            for (i in path.lastIndex downTo 1) {
                if (node?.source?.getAttribute("sid") != path[i]) return@filter false
                node = node.parent
            }
            node?.source?.id() == path[0]
        }
    }

    private fun component(destination: String): Int? {
        if ('(' in destination) {
            val parts = destination.substringAfter('(').dropLast(1).replace(")(", " ").ints()
            if (parts.size == 1) return parts[0].takeIf { it >= 0 }
            if (parts.size == 2 && parts.all { it in 0..3 }) return parts[0] + parts[1] * 4
            return null
        }
        return when (destination.substringAfter('.', "")) {
            "" -> -1
            "X" -> 0
            "Y" -> 1
            "Z" -> 2
            "ANGLE", "W" -> 3
            else -> null
        }
    }
}
