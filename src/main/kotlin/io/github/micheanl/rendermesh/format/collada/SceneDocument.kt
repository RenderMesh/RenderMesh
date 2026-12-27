package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelCamera
import io.github.micheanl.rendermesh.ModelDocument
import io.github.micheanl.rendermesh.ModelLight
import io.github.micheanl.rendermesh.material.Material
import org.joml.Matrix4fc
import org.joml.Vector4fc

class SceneDocument internal constructor(
    val version: String,
    val asset: AssetInfo?,
    val sceneId: String,
    val sceneName: String,
    val sceneAsset: AssetInfo?,
    val nodes: List<SceneNode>,
    val cameras: Map<String, ModelCamera>,
    val lights: Map<String, ModelLight>,
    val effects: Map<String, EffectDefinition>,
    val materials: Map<String, MaterialDefinition>,
    val formulas: Map<String, Formula>,
    val kinematics: Kinematics,
) : ModelDocument

class AssetInfo internal constructor(
    val title: String,
    val subject: String,
    val keywords: String,
    val revision: String,
    val created: String,
    val modified: String,
    val contributors: List<Contributor>,
    val location: Location?,
    val unitName: String,
    val metersPerUnit: Float,
    val upAxis: UpAxis,
) {
    enum class UpAxis { X, Y, Z }

    data class Contributor(
        val author: String, val email: String, val website: String, val tool: String,
        val comments: String, val copyright: String, val source: String,
    )

    data class Location(val longitude: Double, val latitude: Double, val altitude: Double, val mode: String)
}

class SceneNode internal constructor(
    val id: String,
    val sid: String,
    val name: String,
    val parent: Int,
    val joint: Int,
    val isJoint: Boolean,
    val layers: List<String>,
    val local: Matrix4fc,
    val world: Matrix4fc,
    val instances: List<Instance>,
) {
    enum class Kind { GEOMETRY, CONTROLLER, CAMERA, LIGHT, NODE }
    data class Instance(val kind: Kind, val target: String, val sid: String, val name: String)
}

class EffectDefinition internal constructor(
    val name: String,
    val shading: String,
    val colors: Map<String, Vector4fc>,
    val scalars: Map<String, Float>,
    val textures: Map<String, Texture>,
    val parameters: Map<String, String>,
    val opacityMode: String,
    val material: Material?,
) {
    data class Texture(val sampler: String, val coordinates: String, val image: String?)
}

class MaterialDefinition internal constructor(val name: String, val effect: String, val material: Material?)
