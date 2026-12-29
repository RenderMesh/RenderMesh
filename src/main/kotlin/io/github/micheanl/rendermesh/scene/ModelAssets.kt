package io.github.micheanl.rendermesh.scene

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.render.ModelRenderer
import io.github.micheanl.rendermesh.render.material.LayerBatch
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.geometry.MeshBuffers
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.texture.GpuTextures
import net.minecraft.resources.Identifier

internal class ModelAssets(private val world: Boolean) {
    private data class Key(val model: Model, val mode: DrawMode, val dynamic: Boolean)
    private val entries = HashMap<Key, Upload>()

    class Upload(model: Model, mode: DrawMode, dynamic: Boolean, world: Boolean) : AutoCloseable {
        val parts = model.parts
        private val resources = GpuResources()
        val geometry = resources.allocate { MeshBuffers(model, mode, dynamic, resources) }
        val textures = GpuTextures(resources)
        val layers by lazy(LazyThreadSafetyMode.NONE) {
            if (dynamic || geometry.meshlets != null || geometry.skin != null || model.mesh.hasMorphDeltas ||
                model.animations.any { it.materialCount != 0 }) null
            else LayerBatch.create(model, textures, resources, world)
        }
        private var bindings: Array<Identifier>? = null
        var users = 0

        fun images(model: Model, mesh: GpuMesh): Array<Identifier> =
            bindings ?: resources.allocate {
                ModelRenderer.images(model, textures, resources, mesh, layers?.entityCodes)
            }.also { bindings = it }

        override fun close() = resources.close()
    }

    fun acquire(model: Model, mode: DrawMode, dynamic: Boolean, owner: GpuResources): Upload {
        val key = Key(model, mode, dynamic)
        val upload = entries[key]?.takeIf { it.parts === model.parts }
            ?: Upload(model, mode, dynamic, world).also { entries[key] = it }
        upload.users++
        owner.track(AutoCloseable {
            if (--upload.users == 0) {
                entries.remove(key, upload)
                upload.close()
            }
        })
        return upload
    }
}
