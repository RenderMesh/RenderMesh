package io.github.micheanl.rendermesh

import io.github.micheanl.rendermesh.animation.AnimationClip
import io.github.micheanl.rendermesh.animation.MorphExpression
import io.github.micheanl.rendermesh.animation.MorphTarget
import io.github.micheanl.rendermesh.animation.Skeleton
import io.github.micheanl.rendermesh.dynamics.ModelDynamics
import io.github.micheanl.rendermesh.geometry.DynamicSurface
import io.github.micheanl.rendermesh.geometry.Mesh
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.geometry.indexNames
import io.github.micheanl.rendermesh.internal.NameIndex
import io.github.micheanl.rendermesh.internal.storage.ModelStorage
import io.github.micheanl.rendermesh.io.ImportIssue
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MaterialVariants
import io.github.micheanl.rendermesh.material.TextureImage
import java.nio.ByteBuffer
import org.joml.Matrix4fc

interface ModelDocument

class Model internal constructor(
    private val storage: ModelStorage,
    val mesh: Mesh,
    parts: List<MeshPart>,
    val skeleton: Skeleton?,
    morphs: List<MorphTarget>,
    val dynamics: ModelDynamics,
    animations: List<AnimationClip>,
    anchors: List<ModelAnchor>,
    display: Map<ModelDisplay, Matrix4fc>,
    expressions: List<MorphExpression>,
    val variants: MaterialVariants,
    val document: ModelDocument?,
    issues: Collection<ImportIssue>,
) : AutoCloseable {
    val issues: List<ImportIssue> = java.util.List.copyOf(issues)
    val isRenderable get() = mesh.indexCount > 0
    internal val clipNames = NameIndex.of(animations, AnimationClip::name)
    internal val morphNames = NameIndex.of(morphs, MorphTarget::name)
    internal val expressionNames = NameIndex.of(expressions, MorphExpression::name)
    val morphs = morphNames.items
    val expressions = expressionNames.items
    val animations = clipNames.items
    val anchors: List<ModelAnchor> = java.util.List.copyOf(anchors)
    val cameras: List<ModelCamera> = java.util.List.copyOf(anchors.filterIsInstance<ModelCamera>())
    val lights: List<ModelLight> = java.util.List.copyOf(anchors.filterIsInstance<ModelLight>())
    val display: Map<ModelDisplay, Matrix4fc> = java.util.Map.copyOf(display)
    internal val slots = ModelSlots(skeleton?.size ?: 0, morphs.size, expressions.size, animations.size)
    var parts: List<MeshPart> = java.util.List.copyOf(parts)
        private set
    val namedParts by lazy { this.parts.indexNames() }
    val isClosed get() = storage.isClosed

    @JvmOverloads
    fun newState(surface: DynamicSurface? = null): ModelState {
        check(!isClosed) { "Model is closed" }
        return ModelState(this, surface)
    }

    fun texture(bytes: ByteBuffer): TextureImage = storage.image(bytes)

    internal fun retainGeometry() = storage.retainGeometry()

    fun replaceMaterials(resolve: (Material) -> Material) {
        check(!isClosed) { "Model is closed" }
        val mapped = HashMap<Material, Material>()
        val updated = java.util.List.copyOf(parts.map { part ->
            part.copy(material = mapped.getOrPut(part.material) { resolve(part.material) })
        })
        if (parts.indices.any { parts[it].material.alphaMode == AlphaMode.OPAQUE && updated[it].material.alphaMode != AlphaMode.OPAQUE }) {
            mesh.preserveOrder()
        }
        parts = updated
    }

    override fun close() = storage.close()
}
