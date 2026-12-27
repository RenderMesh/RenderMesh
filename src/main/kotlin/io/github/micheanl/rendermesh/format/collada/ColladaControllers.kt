package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.xml.*
import java.lang.foreign.Arena
import org.w3c.dom.Element

internal class ColladaControllers(
    root: Element, nodes: List<ColladaNode>, private val geometries: Map<String, ColladaMesh>, private val arena: Arena,
) {
    private class Chain(val geometry: String, val skin: Element?, val morphs: ColladaMorphs?)

    private val library = root.children("library_controllers").flatMap { it.children("controller") }.associateBy { it.id() }
    private val chains = HashMap<String, Chain>()
    private val instances = LinkedHashMap<Element, Chain>()
    private val skins = HashMap<Element, ColladaSkin>()
    private val groups = LinkedHashMap<List<Element>, ColladaMorphs>()
    private var count = 0
    val weights = HashMap<String, MutableList<IntRange>>()

    init {
        for (node in nodes) {
            for (instance in node.source.children("instance_controller")) {
                val id = instance.ref()
                instances[instance] = chains.getOrPut(id) { resolve(id) }
            }
        }
    }

    private fun resolve(id: String): Chain {
        var source = id
        var skin: Element? = null
        val morphs = ArrayList<Element>()
        val seen = HashSet<String>()
        while (true) {
            val controller = library[source] ?: break
            require(seen.add(source)) { "Cyclic COLLADA controller $source" }
            val binding = controller.child("skin")
            val operation = if (binding != null) {
                require(skin == null) { "Multiple skins in COLLADA controller $id" }
                skin = binding
                binding
            } else {
                requireNotNull(controller.child("morph")) { "Missing COLLADA operation in $source" }.also(morphs::add)
            }
            source = operation.ref("source")
        }
        require(source in geometries) { "Missing geometry $source for COLLADA controller $id" }
        morphs.reverse()
        val group = if (morphs.isEmpty()) null else groups.getOrPut(morphs) {
            ColladaMorphs(geometries.getValue(source), morphs, geometries, count) { key, range ->
                weights.getOrPut(key) { ArrayList() }.add(range)
            }.also { count = it.end }
        }
        return Chain(source, skin, group)
    }

    fun bind(rig: ColladaRig) {
        val bindings = HashMap<Pair<Element, List<String>>, ColladaSkin>()
        for ((instance, chain) in instances) {
            val binding = chain.skin ?: continue
            val roots = instance.children("skeleton").map { it.textContent.trim() }.toList()
            skins[instance] = bindings.getOrPut(binding to roots) { ColladaSkin(binding, instance, rig, arena) }
        }
    }

    fun geometry(instance: Element) = instances[instance]?.geometry ?: instance.ref()

    fun skin(instance: Element) = skins[instance]

    fun morphs(instance: Element) = instances[instance]?.morphs

    fun emit(mesh: ModelBuilder) {
        for (group in groups.values) group.emit(mesh)
    }
}
