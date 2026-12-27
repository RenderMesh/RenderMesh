package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.animation.Skeleton
import io.github.micheanl.rendermesh.format.collada.boundary.BoundaryModel
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.io.ImportIssue
import io.github.micheanl.rendermesh.io.ModelDecoder
import io.github.micheanl.rendermesh.io.ModelInput
import java.lang.foreign.Arena
import org.w3c.dom.Element

internal class ColladaDecoder : ModelDecoder {
    override val extensions = setOf("dae")

    override fun decode(source: ModelInput, mesh: ModelBuilder) = Arena.ofConfined().use { arena ->
        val root = mesh.colladaDocument(source.data)
        require(root.localName == "COLLADA")
        ColladaLibraries(source, mesh).link(root)
        val asset = root.child("asset")
        val unit = asset?.child("unit")
        if (unit != null && ',' in unit.getAttribute("meter")) {
            unit.setAttribute("meter", unit.getAttribute("meter").replace(',', '.'))
            root.normalizeDecimals()
            mesh.report(ImportIssue.Kind.REPAIRED, "Converted decimal commas in COLLADA numeric values")
        }
        val metadata = root.assetInfo()
        val scale = metadata?.metersPerUnit ?: 1f
        val base = metadata.basis()
        val geometries = LinkedHashMap<String, ColladaMesh>()
        val boundaries = LinkedHashMap<String, BoundaryModel>()
        for (geometry in root.children("library_geometries").flatMap { it.children("geometry") }) {
            geometry.child("mesh")?.let { geometries[geometry.id()] = ColladaMesh(it, arena) }
            geometry.child("brep")?.let { boundaries[geometry.id()] = BoundaryModel(it, arena, mesh) }
        }
        val materials = ColladaMaterials(root, source, mesh)
        val library by lazy(LazyThreadSafetyMode.NONE) {
            val nodes = root.getElementsByTagNameNS("*", "node")
            buildMap {
                for (i in 0 until nodes.length) {
                    val node = nodes.item(i) as Element
                    if (node.hasAttribute("id")) put(node.id(), node)
                }
            }
        }
        val anchors = ColladaAnchors(root, scale)
        val formulas = buildMap {
            root.children("library_formulas").forEach { putAll(it.formulas()) }
        }
        val mechanisms = mesh.kinematics(root, formulas, metadata)
        val sceneId = root.child("scene")?.child("instance_visual_scene")?.ref()
        val scene = root.children("library_visual_scenes").flatMap { it.children("visual_scene") }
            .firstOrNull { sceneId == null || it.id() == sceneId }
        val nodes = ArrayList<ColladaNode>()
        val active = HashSet<Element>()
        fun visit(node: Element, parent: ColladaNode?) {
            require(active.size < 256 && active.add(node)) { "Invalid COLLADA node hierarchy" }
            val current = ColladaNode(node, parent, base)
            if (current.transforms.any { it.adjustedLookAt }) {
                mesh.report(ImportIssue.Kind.REPAIRED, "Replaced collinear look-at up vector on ${current.name}")
            }
            if (current.transforms.any { it.adjustedSkew }) {
                mesh.report(ImportIssue.Kind.REPAIRED, "Orthogonalized singular skew axes on ${current.name}")
            }
            nodes.add(current)
            for (item in node.children()) {
                when (item.localName) {
                    "node" -> visit(item, current)
                    "instance_node" -> visit(library.getValue(item.ref()), current)
                }
            }
            active.remove(node)
        }
        if (scene == null) {
            geometries.forEach { (name, geometry) -> geometry.emit(mesh, base, emptyMap(), materials, name) }
            boundaries.forEach { (name, geometry) -> geometry.emit(mesh, base, emptyMap(), materials, name) }
            for (node in root.children("library_nodes").flatMap { it.children("node") }) visit(node, null)
            mesh.readScene(root, null, nodes, base, anchors, materials, metadata, formulas, mechanisms)
            return@use
        }
        for (node in scene.children("node")) visit(node, null)
        val known = nodes.mapTo(mutableSetOf()) { it.source.id() }
        var cursor = 0
        while (cursor < nodes.size) {
            val sourceNode = nodes[cursor++].source
            for (controller in sourceNode.children("instance_controller")) {
                for (reference in controller.children("skeleton")) {
                    val id = reference.textContent.trim().removePrefix("#")
                    if (id == scene.id() || !known.add(id)) continue
                    val rootNode = library[id] ?: continue
                    val first = nodes.size
                    visit(rootNode, null)
                    for (i in first until nodes.size) known.add(nodes[i].source.id())
                }
            }
        }
        val rig = ColladaRig(base, nodes, scene.id())
        val controllers = ColladaControllers(root, nodes, geometries, arena)
        if (root.child("library_animations") != null) {
            ColladaAnimations(root, nodes, arena, controllers.weights).emit(mesh, rig)
        }
        controllers.bind(rig)
        val kinematics = mesh.bindJoints(mechanisms, root, nodes, rig)
        for (node in nodes) {
            for (item in node.source.children()) {
                val skin = when (item.localName) {
                    "instance_geometry" -> null
                    "instance_controller" -> controllers.skin(item)
                    "instance_camera", "instance_light" -> {
                        anchors.emit(item, node, mesh)
                        continue
                    }
                    else -> continue
                }
                val bindings = item.child("bind_material")?.child("technique_common")
                    ?.children("instance_material").orEmpty().associate { it.getAttribute("symbol") to it.ref("target") }
                val id = controllers.geometry(item)
                val name = node.name.ifEmpty { id }
                val boundary = boundaries[id]
                if (boundary == null) {
                    geometries.getValue(id).emit(mesh, skin?.transform ?: node.world, bindings, materials, name,
                        skin, node.closest(), controllers.morphs(item))
                } else {
                    boundary.emit(mesh, node.world, bindings, materials, name, node.closest())
                }
            }
        }
        controllers.emit(mesh)
        if (rig.joints.isNotEmpty()) mesh.skeleton = Skeleton(rig.joints)
        mesh.readScene(root, scene, nodes, base, anchors, materials, metadata, formulas, kinematics)
    }
}

private val numericTags = setOf(
    "float_array", "float", "float2", "float3", "float4", "matrix", "translate", "scale", "rotate", "lookat",
    "skew", "bind_shape_matrix", "color", "xfov", "yfov", "xmag", "ymag", "znear", "zfar", "aspect_ratio",
    "constant_attenuation", "linear_attenuation", "quadratic_attenuation", "falloff_angle", "falloff_exponent",
)

private fun Element.normalizeDecimals() {
    val descendants = getElementsByTagNameNS("*", "*")
    val elements = Array(descendants.length) { descendants.item(it) as Element }
    for (item in elements) {
        if (item.localName !in numericTags || item.children().any()) continue
        val text = item.textContent
        if (',' in text) item.textContent = text.replace(',', '.')
    }
}
