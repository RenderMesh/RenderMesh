package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.collada.SceneNode.Kind
import io.github.micheanl.rendermesh.format.xml.*
import java.util.IdentityHashMap
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.w3c.dom.Element

internal fun Element.text(name: String) = child(name)?.textContent?.trim().orEmpty()

internal fun Element.assetInfo(parent: AssetInfo? = null): AssetInfo? {
    val asset = child("asset") ?: return null
    val contributors = asset.children("contributor").map {
        AssetInfo.Contributor(
            it.text("author"), it.text("author_email"), it.text("author_website"), it.text("authoring_tool"),
            it.text("comments"), it.text("copyright"), it.text("source_data"),
        )
    }.toList()
    val location = asset.child("coverage")?.child("geographic_location")?.let {
        val longitude = it.text("longitude").toDoubleOrNull() ?: return@let null
        val latitude = it.text("latitude").toDoubleOrNull() ?: return@let null
        val altitude = it.text("altitude").toDoubleOrNull() ?: 0.0
        val mode = it.child("altitude")?.getAttribute("mode").orEmpty().ifBlank { "relativeToGround" }
        AssetInfo.Location(longitude, latitude, altitude, mode)
    }
    val unit = asset.child("unit")
    val axis = when (asset.text("up_axis")) {
        "Z_UP" -> AssetInfo.UpAxis.Z
        "X_UP" -> AssetInfo.UpAxis.X
        "Y_UP" -> AssetInfo.UpAxis.Y
        else -> parent?.upAxis ?: AssetInfo.UpAxis.Y
    }
    if (unit == null && location == null && asset.children().none {
            it.localName in metadata && it.textContent.isNotBlank()
        }) return null
    return AssetInfo(
        asset.text("title"), asset.text("subject"), asset.text("keywords"), asset.text("revision"),
        asset.text("created"), asset.text("modified"), java.util.List.copyOf(contributors), location,
        unit?.getAttribute("name").orEmpty().ifEmpty { if (unit == null) parent?.unitName ?: "meter" else "meter" },
        unit?.float("meter", 1f) ?: parent?.metersPerUnit ?: 1f, axis,
    )
}

internal fun AssetInfo?.basis(): Matrix4f {
    val meters = this?.metersPerUnit ?: 1f
    require(meters.isFinite() && meters > 0f)
    val result = Matrix4f().scaling(meters)
    return when (this?.upAxis) {
        AssetInfo.UpAxis.X -> result.rotateZ(Math.PI.toFloat() / 2)
        AssetInfo.UpAxis.Z -> result.rotateX(-Math.PI.toFloat() / 2)
        else -> result
    }
}

private val metadata = setOf("title", "subject", "keywords", "revision", "created", "modified", "contributor", "up_axis")
private val whitespace = Regex("\\s+")

private fun Element.instance(): SceneNode.Instance? {
    val kind = when (localName) {
        "instance_geometry" -> Kind.GEOMETRY
        "instance_controller" -> Kind.CONTROLLER
        "instance_camera" -> Kind.CAMERA
        "instance_light" -> Kind.LIGHT
        "instance_node" -> Kind.NODE
        else -> return null
    }
    return SceneNode.Instance(kind, ref(), getAttribute("sid"), getAttribute("name"))
}

private fun List<ColladaNode>.sceneNodes(): List<SceneNode> {
    if (isEmpty()) return emptyList()
    val indices = IdentityHashMap<ColladaNode, Int>(size)
    val scratch = Matrix4f()
    return java.util.List.copyOf(mapIndexed { index, node ->
        val source = node.source
        val local = Matrix4f()
        node.transforms.forEach { it.apply(local, it.values, scratch) }
        val layers = source.getAttribute("layer").trim().takeIf { it.isNotEmpty() }?.split(whitespace).orEmpty()
        val instances = source.children().mapNotNull { it.instance() }.toList()
        indices[node] = index
        SceneNode(
            source.id(), source.getAttribute("sid"), node.name, node.parent?.let { indices.getValue(it) } ?: -1,
            node.joint, source.getAttribute("type") == "JOINT", java.util.List.copyOf(layers), local, node.world,
            java.util.List.copyOf(instances),
        )
    })
}

internal fun ModelBuilder.readScene(
    root: Element, scene: Element?, nodes: List<ColladaNode>, base: Matrix4fc,
    anchors: ColladaAnchors, materials: ColladaMaterials, asset: AssetInfo?,
    formulas: Map<String, Formula>, kinematics: Kinematics,
) {
    val standalone = vertexCount == 0
    val cameras = anchors.cameras(base)
    val lights = anchors.lights(base)
    val effects = materials.effects(standalone)
    val bindings = materials.definitions(standalone)
    if (standalone) {
        val metadataOnly = asset != null && root.children().all { it.localName == "asset" || it.localName == "extra" }
        val hierarchy = nodes.any { it.name.isNotBlank() || it.transforms.isNotEmpty() }
        val library = cameras.isNotEmpty() || lights.isNotEmpty() || effects.isNotEmpty() || bindings.isNotEmpty() || formulas.isNotEmpty()
        if (!metadataOnly && !hierarchy && !library && kinematics.isEmpty) return
    }
    document = SceneDocument(
        root.getAttribute("version"), asset, scene?.id().orEmpty(), scene?.getAttribute("name").orEmpty(),
        scene?.assetInfo(asset), nodes.sceneNodes(), cameras, lights, effects, bindings, formulas, kinematics,
    )
}
