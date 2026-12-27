package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.animation.Joint
import io.github.micheanl.rendermesh.format.xml.*
import org.joml.Matrix4f
import org.w3c.dom.Element

internal class ColladaNode(val source: Element, val parent: ColladaNode?, base: Matrix4f) {
    val name = source.getAttribute("name").ifEmpty { source.id().ifEmpty { source.getAttribute("sid") } }
    val world: Matrix4f = Matrix4f(parent?.world ?: base)
    val transforms = ArrayList<ColladaTransform>()
    var joint = -1

    init {
        val scratch = Matrix4f()
        for (item in source.children()) {
            when (item.localName) {
                "matrix", "translate", "rotate", "scale", "lookat", "skew" -> {
                    val transform = ColladaTransform(item)
                    transform.apply(world, transform.values, scratch)
                    transforms.add(transform)
                }
            }
        }
    }

    fun closest(): Int = if (joint >= 0) joint else parent?.closest() ?: -1
}

internal fun Element.matrix(): Matrix4f {
    val values = textContent.floats()
    require(values.size == 16)
    return Matrix4f().set(values).transpose().also { require(it.isAffine && it.isFinite) }
}

internal class ColladaRig(val base: Matrix4f, private val nodes: List<ColladaNode>, private val scene: String) {
    val joints = ArrayList<Joint>()
    private val inverseBase by lazy(LazyThreadSafetyMode.NONE) { base.invertAffine(Matrix4f()) }
    private val bindShape = lazy(LazyThreadSafetyMode.NONE) {
        joints.add(Joint("bind_shape", -1, Matrix4f()))
        joints.lastIndex
    }

    val unboundIndex get() = if (bindShape.isInitialized()) bindShape.value else joints.size

    fun bindShape(index: Int) {
        check(bindShape.value == index)
    }

    fun register(node: ColladaNode): Int {
        if (node.joint >= 0) return node.joint
        val parent = node.parent?.let(::register) ?: -1
        joints.add(Joint(node.name, parent, node.world))
        node.joint = joints.lastIndex
        return node.joint
    }

    fun resolve(instance: Element, byId: Boolean): Map<String, ColladaNode> {
        val roots = instance.children("skeleton").map { it.textContent.trim().removePrefix("#") }.toSet()
        val selected = HashSet<ColladaNode>()
        val lookup = HashMap<String, ColladaNode>()
        val entireScene = roots.isEmpty() || scene in roots
        for (node in nodes) {
            val element = node.source
            if (!entireScene && element.id() !in roots && node.parent !in selected) continue
            selected.add(node)
            val key = if (byId) element.id() else element.getAttribute("sid")
            if (key.isNotEmpty()) lookup.putIfAbsent(key, node)
        }
        if (!byId) for (node in nodes) {
            if (node !in selected) continue
            lookup.putIfAbsent(node.source.id(), node)
            lookup.putIfAbsent(node.name, node)
        }
        return lookup
    }

    fun bind(node: ColladaNode, inverse: Matrix4f?): Int {
        val index = register(node)
        if (inverse == null) return index
        inverse.mulAffine(inverseBase)
        if (node.world.mulAffine(inverse, Matrix4f()).equals(Matrix4f(), 1e-6f)) return index
        joints.add(Joint("${node.name}.bind", index, node.world, inverse))
        return joints.lastIndex
    }
}
