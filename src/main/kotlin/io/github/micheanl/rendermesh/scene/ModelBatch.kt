package io.github.micheanl.rendermesh.scene

import com.mojang.blaze3d.systems.RenderSystem
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.render.material.AnimatedUniforms
import io.github.micheanl.rendermesh.render.animation.GpuPoseCache
import io.github.micheanl.rendermesh.render.draw.DrawList
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.EntityMesh
import io.github.micheanl.rendermesh.render.ModelRenderer

class ModelBatch internal constructor(
    private val scene: RenderScene,
    internal val mesh: GpuMesh,
    private val model: Model,
    private val upload: ModelAssets.Upload,
    internal val renderer: ModelRenderer?,
    val state: ModelState,
) : AutoCloseable {
    val mode get() = mesh.mode
    private val uniforms = state.materials?.let { AnimatedUniforms(mesh.resources) }
    private var revision = 0L
    internal var draws = DrawList(model, mesh, upload.textures, upload.layers)
        private set
    internal val entities = renderer?.takeIf { uniforms == null }?.let { mesh.resources.track(EntityMesh(mesh, it, draws.layers)) }
    internal var useMesh = false
    internal var cachedPose: GpuPoseCache? = null
    internal var fogged = true
    internal val instances = ArrayList<ModelInstance>()
    internal var firstInstance = 0
    internal var count = 0
    var isClosed = false
        private set

    internal fun prepareMaterials() {
        val animation = state.materials ?: return
        if (animation.revision == revision) return
        checkNotNull(uniforms).rewind()
        draws = DrawList(model, mesh, upload.textures, null, animation.parts, uniforms)
        revision = animation.revision
    }

    internal fun firstVisible(shadow: Boolean = false): Int {
        for (i in instances.indices) {
            val instance = instances[i]
            if (instance.visible && (!shadow || instance.castsShadow)) return i
        }
        return -1
    }

    internal fun checkOpen() {
        RenderSystem.assertOnRenderThread()
        check(!isClosed) { "Model batch is closed" }
    }

    @PublishedApi
    internal fun group(capacity: Int): InstanceGroup {
        checkOpen()
        require(capacity >= 0) { "Negative instance count" }
        return InstanceGroup(this, capacity)
    }

    fun instance(x: Double, y: Double, z: Double): ModelInstance {
        checkOpen()
        return ModelInstance(this, x, y, z).also(instances::add)
    }

    override fun close() {
        RenderSystem.assertOnRenderThread()
        if (isClosed) return
        isClosed = true
        for (i in instances.indices) instances[i].group?.release()
        instances.clear()
        instances.trimToSize()
        mesh.resources.use { scene.remove(this) }
        count = 0
    }
}
