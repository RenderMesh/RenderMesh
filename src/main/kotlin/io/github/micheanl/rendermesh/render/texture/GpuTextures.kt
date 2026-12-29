package io.github.micheanl.rendermesh.render.texture

import io.github.micheanl.rendermesh.render.material.GpuSurface
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import io.github.micheanl.rendermesh.render.texture.TextureUploader.Image
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.TextureImage
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.TextureSampler
import java.util.IdentityHashMap

internal class GpuTextures(private val resources: GpuResources) {
    private val samplers = MaterialSamplers(resources)
    private val surfaces = IdentityHashMap<Material, GpuSurface>()
    private val opaque = IdentityHashMap<TextureImage?, Image>()
    private val singleLevel = IdentityHashMap<TextureImage?, Image>()
    private val filtered = Content.entries.associateWith { IdentityHashMap<TextureImage, Image>() }

    fun sampler(map: TextureMap?, content: Content = Content.COLOR) = sampler(map?.sampler ?: TextureSampler.DEFAULT, content)

    fun sampler(state: TextureSampler, content: Content) = samplers[if (content == Content.LAB_SPECULAR) {
        val nearest = TextureSampler.Filter.NEAREST
        state.copy(minFilter = nearest, magFilter = nearest, mipFilter = state.mipFilter?.let { nearest })
    } else state]

    fun surface(material: Material, owner: GpuResources = resources): GpuSurface =
        if (owner !== resources) GpuSurface(material, this, owner)
        else surfaces.getOrPut(material) { GpuSurface(material, this, resources) }

    fun view(map: TextureMap?, content: Content = Content.COLOR) = image(map, content).view

    fun image(map: TextureMap?, content: Content = Content.COLOR): Image {
        if (map?.sampler?.mipFilter == null) {
            val cache = if (content.opaqueBase) opaque else singleLevel
            return cache.getOrPut(map?.image) { TextureUploader.upload(map?.image, resources, content, mipmapped = false) }
        }
        return filtered.getValue(content).getOrPut(map.image) { TextureUploader.upload(map.image, resources, content) }
    }
}
