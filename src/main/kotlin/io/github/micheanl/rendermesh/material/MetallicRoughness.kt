package io.github.micheanl.rendermesh.material

import org.joml.Vector3f
import org.joml.Vector3fc

enum class RoughnessMetallicChannels { GB, RG, MER, MERS }

class MetallicRoughness @JvmOverloads constructor(
    val metallic: Float = 1f,
    val roughness: Float = 1f,
    val properties: TextureMap? = null,
    override val normal: TextureMap? = null,
    override val normalScale: Float = 1f,
    override val occlusion: TextureMap? = null,
    override val occlusionStrength: Float = 1f,
    override val emissive: Vector3fc = Vector3f(),
    override val emission: TextureMap? = null,
    val specular: Specular = Specular.DEFAULT,
    val clearcoat: Clearcoat? = null,
    override val shaderFormat: PbrFormat = PbrFormat.LAB_PBR,
    val metallicMap: TextureMap? = null,
    val roughnessMap: TextureMap? = null,
    val propertyChannels: RoughnessMetallicChannels = RoughnessMetallicChannels.GB,
    val anisotropy: Anisotropy? = null,
    val sheen: Sheen? = null,
    iridescence: Iridescence? = null,
    diffuseTransmission: DiffuseTransmission? = null,
    transmission: Transmission? = null,
    volume: Volume? = null,
) : PbrSurface {
    val iridescence = iridescence?.takeIf {
        it.strength > 0f && (it.maximumNanometers > 0f || it.thicknessMap != null && it.minimumNanometers > 0f)
    }
    val diffuseTransmission = diffuseTransmission?.takeIf { it.strength > 0f }
    val transmission = transmission?.takeIf { it.strength > 0f }
    val volume = volume?.takeIf { it.thickness > 0f && (this.transmission != null || this.diffuseTransmission != null) }

    init {
        require(metallic in 0f..1f && roughness in 0f..1f && occlusionStrength in 0f..1f)
        require(normalScale.isFinite() && emissive.isFinite)
        require(properties == null || metallicMap == null && roughnessMap == null) { "Conflicting metallic-roughness textures" }
    }
}
