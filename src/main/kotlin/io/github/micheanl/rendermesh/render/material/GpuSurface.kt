package io.github.micheanl.rendermesh.render.material

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.UniformType
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.texture.GpuTextures
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import io.github.micheanl.rendermesh.material.MToon
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.RoughnessMetallicChannels
import io.github.micheanl.rendermesh.material.SpecularGlossiness
import io.github.micheanl.rendermesh.material.Surface
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.ToonSurface
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.sin
import org.lwjgl.system.MemoryStack

internal class GpuSurface(
    material: Material, textures: GpuTextures, resources: GpuResources, source: Surface = requireNotNull(material.surface),
    animated: AnimatedUniforms? = null,
) {
    enum class Slot(val uniform: String) {
        PROPERTIES("PropertiesMap"), NORMAL("NormalMap"), OCCLUSION("OcclusionMap"), EMISSION("EmissionMap"),
        METALLIC("MetallicMap"), ROUGHNESS("RoughnessMap"), PROPERTIES_RG("PropertiesMap"),
        PROPERTIES_DIFFUSE("PropertiesMap"), PROPERTIES_MER("PropertiesMap"), PROPERTIES_MERS("PropertiesMap"),
        SPECULAR_GLOSSINESS("SpecularGlossinessMap"),
        SPECULAR("SpecularMap"), SPECULAR_COLOR("SpecularColorMap"), COAT("CoatMap"),
        COAT_ROUGHNESS("CoatRoughnessMap"), COAT_NORMAL("CoatNormalMap"),
        ANISOTROPY("AnisotropyMap"), BENT_NORMAL("BentNormalMap"), RETROREFLECTION("RetroreflectionMap"),
        SCATTER_STRENGTH("ScatterStrengthMap"), SCATTER_COLOR("ScatterColorMap"), SCATTER_COMBINED("ScatterCombinedMap"),
        SHEEN("SheenMap"), SHEEN_COLOR("SheenColorMap"), SHEEN_ROUGHNESS("SheenRoughnessMap"),
        FILM("FilmMap"), FILM_STRENGTH("FilmStrengthMap"), FILM_THICKNESS("FilmThicknessMap"),
        DIFFUSE_TRANSMISSION("DiffuseTransmissionMap"),
        DIFFUSE_STRENGTH("DiffuseStrengthMap"), DIFFUSE_TINT("DiffuseTintMap"),
        TRANSMISSION("TransmissionMap"), THICKNESS("ThicknessMap"), TRANSMISSION_VOLUME("TransmissionVolumeMap"),
        TRANSMITTANCE("TransmittanceMap"),
        TOON("ToonMap"), SPHERE("SphereMap"),
        SHADE("ShadeMap"), SHIFT("ShiftMap"), RIM("RimMap"), MATCAP("MatcapMap"),
    }

    private class Binding(val slot: Slot, map: TextureMap, content: Content, textures: GpuTextures) {
        val view = textures.view(map, content)
        val sampler = textures.sampler(map, content)
    }

    private val bindings = ArrayList<Binding>(4)
    private val uniform: GpuBufferSlice
    val slots: List<Slot>
    val optics = Optics.of(source)
    val largestMap get() = bindings.maxByOrNull { it.view.getWidth(0).toLong() * it.view.getHeight(0) }?.view

    init {
        MemoryStack.stackPush().use { stack ->
            val data = stack.malloc(MAX_BYTES)
            fun bind(slot: Slot, map: TextureMap?, content: Content = Content.COLOR) {
                if (map == null) return
                bindings.add(Binding(slot, map, content, textures))
                if (source !is ToonSurface) data.putTransform(map, material.primaryUv)
            }
            when (val surface = source) {
                is MetallicRoughness -> {
                    val properties = surface.properties
                    val occlusion = surface.occlusion
                    val packed = surface.propertyChannels == RoughnessMetallicChannels.GB &&
                        properties != null && properties == occlusion
                    data.putFloat(surface.metallic).putFloat(surface.roughness)
                        .putFloat(surface.normalScale).putFloat(if (occlusion == null) 0f else surface.occlusionStrength)
                    val e = surface.emissive
                    data.putFloat(e.x()).putFloat(e.y()).putFloat(e.z()).putInt(0)
                    val specular = surface.specular
                    val color = specular.color
                    val f0 = specular.reflectance
                    data.putFloat(color.x() * f0).putFloat(color.y() * f0).putFloat(color.z() * f0).putFloat(specular.strength)
                    val coat = surface.clearcoat
                    if (coat != null) {
                        data.putFloat(coat.strength).putFloat(coat.roughness).putFloat(coat.normalScale).putInt(0)
                    }
                    val anisotropy = surface.anisotropy
                    if (anisotropy != null) {
                        data.putFloat(anisotropy.strength).putFloat(cos(anisotropy.rotation)).putFloat(sin(anisotropy.rotation)).putInt(0)
                    }
                    val sheen = surface.sheen
                    if (sheen != null) {
                        val rgb = sheen.color
                        data.putFloat(rgb.x()).putFloat(rgb.y()).putFloat(rgb.z()).putFloat(sheen.roughness)
                    }
                    val film = surface.iridescence
                    if (film != null) {
                        data.putFloat(film.strength).putFloat(film.ior)
                            .putFloat(film.minimumNanometers).putFloat(film.maximumNanometers)
                    }
                    val diffuse = surface.diffuseTransmission
                    if (diffuse != null) {
                        val rgb = diffuse.color
                        data.putFloat(rgb.x()).putFloat(rgb.y()).putFloat(rgb.z()).putFloat(diffuse.strength)
                    }
                    val transmission = surface.transmission?.takeIf { optics.refractive }
                    if (surface.preserveLayers && animated == null) {
                        surface.transmission?.texture?.let { textures.image(it, Content.LINEAR) }
                        surface.scatter?.strengthMap?.let { textures.image(it, Content.LINEAR) }
                        surface.scatter?.colorMap?.let { textures.image(it, Content.SRGB) }
                        diffuse?.strengthMap?.let { textures.image(it, Content.LINEAR) }
                        sheen?.roughnessMap?.let { textures.image(it, Content.LINEAR) }
                    }
                    val volume = surface.volume
                    if (transmission != null || volume != null) {
                        val ior = specular.ior
                        val spread = ((ior - 1.0) * 0.025 * (transmission?.dispersion ?: 0f)).toFloat()
                            .coerceIn(0f, Float.MAX_VALUE)
                        data.putFloat(transmission?.strength ?: 0f).putFloat(ior)
                            .putFloat(spread).putFloat(volume?.thickness ?: 0f)
                    }
                    if (volume != null) {
                        val rgb = volume.attenuationColor
                        data.putFloat(volume.absorption(rgb.x())).putFloat(volume.absorption(rgb.y()))
                            .putFloat(volume.absorption(rgb.z())).putFloat(volume.meanScale)
                        val m = volume.meshFromModel
                        data.putFloat(m.m00()).putFloat(m.m01()).putFloat(m.m02()).putInt(0)
                        data.putFloat(m.m10()).putFloat(m.m11()).putFloat(m.m12()).putInt(0)
                        data.putFloat(m.m20()).putFloat(m.m21()).putFloat(m.m22()).putInt(0)
                    }
                    val retro = surface.retroreflection
                    if (retro != null) data.putFloat(retro.strength).putFloat(0f).putLong(0L)
                    val scatter = surface.scatter?.takeIf { optics.refractive }
                    if (scatter != null) {
                        val rgb = scatter.color
                        data.putFloat(rgb.x()).putFloat(rgb.y()).putFloat(rgb.z()).putFloat(scatter.strength)
                        data.putFloat(scatter.anisotropy).putFloat(0f).putLong(0L)
                    }
                    val propertySlot = when (surface.propertyChannels) {
                        RoughnessMetallicChannels.MER -> Slot.PROPERTIES_MER
                        RoughnessMetallicChannels.MERS -> Slot.PROPERTIES_MERS
                        RoughnessMetallicChannels.RG -> Slot.PROPERTIES_RG
                        RoughnessMetallicChannels.GB -> if (properties != null && properties == diffuse?.strengthMap)
                            Slot.PROPERTIES_DIFFUSE else Slot.PROPERTIES
                    }
                    bind(propertySlot, properties, Content.LINEAR)
                    bind(Slot.METALLIC, surface.metallicMap, Content.LINEAR)
                    bind(Slot.ROUGHNESS, surface.roughnessMap, Content.LINEAR)
                    bind(Slot.NORMAL, surface.normal, Content.PBR_NORMAL)
                    if (!packed) bind(Slot.OCCLUSION, occlusion, Content.LINEAR)
                    bind(Slot.EMISSION, surface.emission, Content.SRGB)
                    bind(Slot.SPECULAR, specular.strengthMap, Content.LINEAR)
                    bind(Slot.SPECULAR_COLOR, specular.colorMap, Content.SRGB)
                    if (coat != null) {
                        bind(Slot.COAT, coat.strengthMap, Content.LINEAR)
                        bind(Slot.COAT_ROUGHNESS, coat.roughnessMap, Content.LINEAR)
                        bind(Slot.COAT_NORMAL, coat.normal, Content.PBR_NORMAL)
                    }
                    bind(Slot.ANISOTROPY, anisotropy?.texture, Content.LINEAR)
                    bind(Slot.BENT_NORMAL, surface.bentNormal, Content.NORMAL)
                    bind(Slot.RETROREFLECTION, retro?.texture, Content.LINEAR)
                    if (scatter != null) {
                        if (scatter.strengthMap == scatter.colorMap) bind(Slot.SCATTER_COMBINED, scatter.colorMap, Content.SRGB)
                        else {
                            bind(Slot.SCATTER_STRENGTH, scatter.strengthMap, Content.LINEAR)
                            bind(Slot.SCATTER_COLOR, scatter.colorMap, Content.SRGB)
                        }
                    }
                    if (sheen != null) {
                        if (sheen.colorMap == sheen.roughnessMap) bind(Slot.SHEEN, sheen.colorMap, Content.SRGB)
                        else {
                            bind(Slot.SHEEN_COLOR, sheen.colorMap, Content.SRGB)
                            bind(Slot.SHEEN_ROUGHNESS, sheen.roughnessMap, Content.LINEAR)
                        }
                    }
                    if (film != null) {
                        if (film.strengthMap == film.thicknessMap) bind(Slot.FILM, film.strengthMap, Content.LINEAR)
                        else {
                            bind(Slot.FILM_STRENGTH, film.strengthMap, Content.LINEAR)
                            bind(Slot.FILM_THICKNESS, film.thicknessMap, Content.LINEAR)
                        }
                    }
                    if (diffuse != null) {
                        val strength = diffuse.strengthMap.takeUnless { propertySlot == Slot.PROPERTIES_DIFFUSE }
                        if (strength == diffuse.colorMap) bind(Slot.DIFFUSE_TRANSMISSION, diffuse.colorMap, Content.SRGB)
                        else {
                            bind(Slot.DIFFUSE_STRENGTH, strength, Content.LINEAR)
                            bind(Slot.DIFFUSE_TINT, diffuse.colorMap, Content.SRGB)
                        }
                    }
                    if (transmission?.texture == volume?.thicknessMap) {
                        bind(Slot.TRANSMISSION_VOLUME, transmission?.texture, Content.LINEAR)
                    } else {
                        bind(Slot.TRANSMISSION, transmission?.texture, Content.LINEAR)
                        bind(Slot.THICKNESS, volume?.thicknessMap, Content.LINEAR)
                    }
                }
                is SpecularGlossiness -> {
                    val rgb = surface.specular
                    val e = surface.emissive
                    data.putFloat(0f).putFloat(surface.glossiness).putFloat(surface.normalScale)
                        .putFloat(if (surface.occlusion == null) 0f else surface.occlusionStrength)
                    data.putFloat(e.x()).putFloat(e.y()).putFloat(e.z()).putInt(0)
                    data.putFloat(rgb.x()).putFloat(rgb.y()).putFloat(rgb.z()).putFloat(1f)
                    bind(Slot.SPECULAR_GLOSSINESS, surface.properties, Content.SRGB)
                    bind(Slot.NORMAL, surface.normal, Content.PBR_NORMAL)
                    bind(Slot.OCCLUSION, surface.occlusion, Content.LINEAR)
                    bind(Slot.EMISSION, surface.emission, Content.SRGB)
                }
                is PackedPbr -> {
                    val lab = surface.format == PbrFormat.LAB_PBR
                    data.putFloat(surface.wetness).putFloat(surface.heightScale).putFloat(surface.normalScale).putInt(0)
                    data.putLong(0L).putLong(0L)
                    data.putFloat(0.04f).putFloat(0.04f).putFloat(0.04f).putFloat(1f)
                    if (surface.diffuseTransmission != null) data.putFloat(1f).putFloat(1f).putFloat(1f).putFloat(1f)
                    if (surface.transmission != null) data.putFloat(1f).putFloat(1.5f).putFloat(0f).putFloat(0f)
                    bind(Slot.PROPERTIES, surface.specular, if (lab) Content.LAB_SPECULAR else Content.LINEAR)
                    bind(Slot.NORMAL, surface.normal, if (lab) Content.LAB_NORMAL else Content.NORMAL)
                    bind(Slot.DIFFUSE_TRANSMISSION, surface.diffuseTransmission)
                    bind(Slot.TRANSMITTANCE, surface.transmission)
                }
                is MToon -> {
                    val shade = surface.shadeColor
                    val e = surface.emissive
                    val rim = surface.rim
                    data.putFloat(shade.x()).putFloat(shade.y()).putFloat(shade.z()).putFloat(surface.shift)
                    data.putFloat(e.x()).putFloat(e.y()).putFloat(e.z()).putFloat(surface.normalScale)
                    data.putFloat(surface.shiftScale).putFloat(0.5f / maxOf(1e-5f, 1f - surface.toony))
                        .putFloat(1f - surface.giEqualization).putFloat(rim?.lightingMix ?: 0f)
                    if (rim != null) {
                        val color = rim.color
                        val cap = rim.matcapColor
                        data.putFloat(color.x()).putFloat(color.y()).putFloat(color.z()).putFloat(maxOf(rim.fresnelPower, 1e-5f))
                        data.putFloat(cap.x()).putFloat(cap.y()).putFloat(cap.z()).putFloat(rim.lift)
                    }
                    bind(Slot.SHADE, surface.shade, Content.SRGB)
                    bind(Slot.SHIFT, surface.shiftMap, Content.LINEAR)
                    bind(Slot.NORMAL, surface.normal, Content.NORMAL)
                    bind(Slot.EMISSION, surface.emission, Content.SRGB)
                    bind(Slot.RIM, rim?.mask, Content.SRGB)
                    bind(Slot.MATCAP, rim?.matcap, Content.SRGB)
                }
                is ToonSurface -> {
                    val spec = surface.specular
                    val ambient = surface.ambient
                    val sphere = surface.sphereMode
                    data.putFloat(spec.x()).putFloat(spec.y()).putFloat(spec.z()).putFloat(surface.shininess)
                    data.putFloat(ambient.x()).putFloat(ambient.y()).putFloat(ambient.z()).putInt(sphere.ordinal)
                    bind(Slot.TOON, surface.ramp)
                    if (sphere != ToonSurface.SphereMode.DISABLED) bind(Slot.SPHERE, surface.sphere)
                }
            }
            slots = bindings.map { it.slot }
            val device = RenderSystem.getDevice()
            uniform = animated?.upload(data.flip())
                ?: resources.track(device.createBuffer({ "Surface" }, GpuBuffer.USAGE_UNIFORM, data.flip())).slice()
        }
    }

    fun bind(pass: RenderPass) {
        pass.setUniform("Surface", uniform)
        for (i in bindings.indices) {
            val binding = bindings[i]
            pass.setUniform(binding.slot.uniform, binding.view, binding.sampler)
        }
    }

    private fun ByteBuffer.putTransform(map: TextureMap, primary: Int) {
        val transform = map.transform
        val c = cos(transform.rotation)
        val s = sin(transform.rotation)
        putFloat(c * transform.scaleU).putFloat(-s * transform.scaleV).putFloat(transform.offsetU)
        putFloat(if (map.uvSet != primary) 1f else 0f)
        putFloat(s * transform.scaleU).putFloat(c * transform.scaleV).putFloat(transform.offsetV).putFloat(0f)
    }

    companion object {
        const val MAX_BYTES = 16 * 16 + 23 * 32

        fun layout(slots: List<Slot>): BindGroupLayout = BindGroupLayout.builder().apply {
            withUniform("Surface", UniformType.UNIFORM_BUFFER)
            for (slot in slots) withUniform(slot.uniform, UniformType.COMBINED_IMAGE_SAMPLER)
        }.build()
    }
}
