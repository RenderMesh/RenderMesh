package io.github.micheanl.rendermesh.preview.material

import io.github.micheanl.rendermesh.preview.ui.tr
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

internal enum class Signal { COLOR, VALUE, IMAGE, NORMAL, SURFACE }

internal enum class Port(private val signal: Signal, private val texture: Boolean = false) {
    SURFACE(Signal.SURFACE),
    ALBEDO(Signal.COLOR, true),
    METALLIC(Signal.VALUE, true),
    ROUGHNESS(Signal.VALUE, true),
    NORMAL(Signal.NORMAL, true),
    EMISSION(Signal.COLOR, true),
    POWER(Signal.VALUE),
    IMAGE(Signal.IMAGE),
    A(Signal.COLOR), B(Signal.COLOR), FACTOR(Signal.VALUE),
    LEFT(Signal.VALUE), RIGHT(Signal.VALUE);

    fun accepts(type: Signal?) = signal == type || texture && type == Signal.IMAGE
}

internal enum class NodeType(val output: Signal?, vararg ports: Port) {
    TEXTURE(Signal.IMAGE),
    RGB(Signal.COLOR),
    VALUE(Signal.VALUE),
    MIX(Signal.COLOR, Port.A, Port.B, Port.FACTOR),
    MULTIPLY(Signal.VALUE, Port.LEFT, Port.RIGHT),
    ADD(Signal.VALUE, Port.LEFT, Port.RIGHT),
    NORMAL(Signal.NORMAL, Port.IMAGE),
    BSDF(Signal.SURFACE, Port.ALBEDO, Port.METALLIC, Port.ROUGHNESS, Port.NORMAL, Port.EMISSION, Port.POWER),
    EMISSION(Signal.SURFACE, Port.EMISSION, Port.POWER),
    NOTE(null),
    SUBGRAPH(Signal.SURFACE),
    OUTPUT(null, Port.SURFACE);

    val inputs = ports.toList()
}

@Serializable
internal data class MaterialNode(
    val id: Int, val type: NodeType, val x: Int, val y: Int,
    val file: String = "", val color: Int = 0xffbb70, val value: Float = 1f,
    val parameters: Map<Port, Float> = emptyMap(),
    val label: String = "", val group: String = "", val variable: String = "",
    val child: MaterialGraph? = null,
) {
    fun fallback(port: Port) = parameters[port] ?: when (port) {
        Port.ROUGHNESS, Port.FACTOR -> .5f
        Port.METALLIC, Port.LEFT -> 0f
        else -> 1f
    }
}

@Serializable
internal data class Bend(val id: Int, val x: Int, val y: Int)

@Serializable
internal data class Wire(val source: Int, val target: Int, val port: Port, val bends: List<Bend> = emptyList())

@Serializable
internal data class Parameter(val type: NodeType, val value: Float = 1f, val color: Int = 0xffffff)

internal data class SurfacePatch(
    val baseColor: Int?, val albedo: String?, val metallic: Float?, val metalMap: String?,
    val roughness: Float?, val roughMap: String?, val normal: String?, val normalScale: Float,
    val emission: Int?, val emissionMap: String?, val strength: Float?, val emissionOnly: Boolean,
) {
    val pbr get() = metallic != null || metalMap != null || roughness != null || roughMap != null ||
        normal != null || emission != null || emissionMap != null || strength != null || emissionOnly
    val active get() = pbr || baseColor != null || albedo != null
}

@Serializable
internal data class MaterialGraph(
    val nodes: List<MaterialNode>, val wires: List<Wire>, val enabled: Boolean = true,
    val variables: Map<String, Parameter> = emptyMap(),
) {
    @Transient val patch: SurfacePatch? = resolve()

    private fun surface(): MaterialNode? {
        val output = nodes.single { it.type == NodeType.OUTPUT }
        val source = wires.firstOrNull { it.target == output.id && it.port == Port.SURFACE }?.source ?: return null
        return nodes.firstOrNull { it.id == source }
    }

    fun withParameter(port: Port, value: Float): MaterialGraph? {
        val shader = surface() ?: return null
        if (!enabled || shader.type != NodeType.BSDF || wires.any { it.target == shader.id && it.port == port }) return null
        val updated = shader.copy(parameters = shader.parameters + (port to value))
        return copy(nodes = nodes.map { if (it === shader) updated else it })
    }

    private fun resolve(): SurfacePatch? {
        val byId = nodes.associateBy { it.id }
        val links = wires.associateBy { it.target to it.port }
        fun input(id: Int, port: Port) = links[id to port]?.let { byId[it.source] }
        require(nodes.size in 1..128 && nodes.size == byId.size && wires.size == links.size)
        require(nodes.count { it.type == NodeType.OUTPUT } == 1)
        require(variables.size <= 128 && variables.all { (name, p) ->
            name.isNotBlank() && (p.type == NodeType.VALUE || p.type == NodeType.RGB) && p.value.isFinite() && p.color in 0..0xffffff
        })
        for (node in nodes) {
            require(node.variable.isEmpty() || variables[node.variable]?.type == node.type)
            require(node.child == null || node.type == NodeType.SUBGRAPH)
            require(node.id in 1 until Int.MAX_VALUE && node.x in -32000..32000 && node.y in -32000..32000)
            require(node.value.isFinite() && node.file.length <= 4096 && node.color in 0..0xffffff)
            require(node.parameters.all { (port, value) -> port in node.type.inputs && value.isFinite() })
        }
        val points = HashMap<Int, Pair<Int, Bend>>()
        for (edge in wires) {
            require(edge.bends.size <= 64)
            for (point in edge.bends) {
                require(point.id >= 1 && point.x in -32000..32000 && point.y in -32000..32000)
                val previous = points.put(point.id, edge.source to point)
                require(previous == null || previous == points[point.id])
            }
            require(edge.port in requireNotNull(byId[edge.target]).type.inputs)
            require(edge.port.accepts(requireNotNull(byId[edge.source]).type.output))
        }
        val seen = HashSet<Int>()
        val stack = HashSet<Int>()
        fun visit(id: Int) {
            if (id in seen) return
            require(stack.add(id)) { tr("materialgraph.cyclic_connection") }
            for (port in byId.getValue(id).type.inputs) input(id, port)?.let { visit(it.id) }
            stack.remove(id)
            seen.add(id)
        }
        for (node in nodes) visit(node.id)
        if (!enabled) return null
        val shader = surface() ?: return null
        if (shader.type == NodeType.SUBGRAPH) return shader.child?.patch
        val scalars = HashMap<Int, Float>()
        val colors = HashMap<Int, Int>()
        fun scalar(node: MaterialNode, port: Port): Float {
            val next = input(node.id, port) ?: return node.fallback(port)
            return scalars.getOrPut(next.id) {
                when (next.type) {
                    NodeType.MULTIPLY -> scalar(next, Port.LEFT) * scalar(next, Port.RIGHT)
                    NodeType.ADD -> scalar(next, Port.LEFT) + scalar(next, Port.RIGHT)
                    else -> variables[next.variable]?.value ?: next.value
                }.coerceIn(-65504f, 65504f)
            }
        }
        fun color(node: MaterialNode): Int = colors.getOrPut(node.id) {
            if (node.type != NodeType.MIX) variables[node.variable]?.color ?: node.color else {
                val a = input(node.id, Port.A)?.let(::color) ?: 0
                val b = input(node.id, Port.B)?.let(::color) ?: 0xffffff
                val t = scalar(node, Port.FACTOR).coerceIn(0f, 1f)
                fun channel(shift: Int): Int {
                    val x = a shr shift and 255
                    val y = b shr shift and 255
                    return (x + (y - x) * t + .5f).toInt() shl shift
                }
                channel(16) or channel(8) or channel(0)
            }
        }
        fun source(port: Port) = input(shader.id, port)
        fun rgb(port: Port) = source(port)?.takeIf { it.type.output == Signal.COLOR }?.let(::color)
        fun amount(port: Port, limit: Float = 1f) =
            if (source(port)?.type?.output == Signal.VALUE || port in shader.parameters) scalar(shader, port).coerceIn(0f, limit)
            else null
        fun path(port: Port) = source(port)?.takeIf { it.type == NodeType.TEXTURE }?.file?.ifEmpty { null }
        val map = source(Port.NORMAL)
        val normal = if (map?.type == NodeType.NORMAL) input(map.id, Port.IMAGE)?.file?.ifEmpty { null } else path(Port.NORMAL)
        return SurfacePatch(
            rgb(Port.ALBEDO), path(Port.ALBEDO), amount(Port.METALLIC), path(Port.METALLIC),
            amount(Port.ROUGHNESS), path(Port.ROUGHNESS), normal, map?.value?.coerceIn(0f, 8f) ?: 1f,
            rgb(Port.EMISSION), path(Port.EMISSION), amount(Port.POWER, 100f), shader.type == NodeType.EMISSION,
        ).takeIf { it.active }
    }

    companion object {
        val initial = MaterialGraph(
            listOf(
                MaterialNode(1, NodeType.TEXTURE, 20, 14), MaterialNode(2, NodeType.VALUE, 20, 128, value = .5f),
                MaterialNode(3, NodeType.BSDF, 263, 14), MaterialNode(4, NodeType.OUTPUT, 535, 25),
            ),
            listOf(Wire(1, 3, Port.ALBEDO), Wire(3, 4, Port.SURFACE)),
        )
    }
}

@Serializable
internal data class MaterialGraphs(val slots: Map<String, MaterialGraph> = emptyMap()) {
    @Transient val patches: Map<String, SurfacePatch> = buildMap {
        for ((name, tree) in slots) tree.patch?.let { put(name, it) }
    }
}
