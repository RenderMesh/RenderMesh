@file:OptIn(kotlin.contracts.ExperimentalContracts::class)

package io.github.micheanl.rendermesh.material

import io.github.micheanl.rendermesh.Angle
import io.github.micheanl.rendermesh.ModelDsl
import kotlin.contracts.InvocationKind.EXACTLY_ONCE
import kotlin.contracts.contract
import org.joml.Vector3f

inline fun Material.edit(configure: MaterialBuilder.() -> Unit): Material {
    contract { callsInPlace(configure, EXACTLY_ONCE) }
    return MaterialBuilder(name, this).apply(configure).build()
}

@ModelDsl
class MaterialBuilder @PublishedApi internal constructor(var name: String, source: Material?) {
    var linearColor = source?.linearColor
    var color = source?.color ?: -1
        set(value) {
            field = value
            linearColor = null
        }
    var baseColor: Rgba8
        get() = Rgba8.fromAbgr(color)
        set(value) { color = value.abgr }
    var baseColorMap = source?.baseColorMap
    var alphaMode = source?.alphaMode
    var cutoff = source?.cutoff ?: 0.5f
    var unlit = source?.unlit ?: false
    var doubleSided = source?.doubleSided ?: true
    var surface = source?.surface
    var emissionMap = source?.emissionMap

    fun color(r: Float, g: Float, b: Float, a: Float = 1f) {
        baseColor = Rgba8.normalized(r, g, b, a)
    }

    inline fun pbr(configure: PbrBuilder.() -> Unit) {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        surface = PbrBuilder(surface as? MetallicRoughness).apply(configure).build()
    }

    inline fun specularGlossiness(configure: SpecularGlossinessBuilder.() -> Unit) {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        surface = SpecularGlossinessBuilder(surface as? SpecularGlossiness).apply(configure).build()
        unlit = false
    }

    inline fun mtoon(configure: MToonBuilder.() -> Unit) {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        surface = MToonBuilder(surface as? MToon).apply(configure).build()
        unlit = false
    }

    inline fun packed(format: PbrFormat, configure: PackedPbrBuilder.() -> Unit) {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        surface = PackedPbrBuilder(surface as? PackedPbr).apply(configure).build(format)
    }

    fun build() = Material(name, color, baseColorMap, alphaMode, cutoff, unlit, doubleSided, surface, emissionMap, linearColor)
}

@ModelDsl
class PbrBuilder @PublishedApi internal constructor(source: MetallicRoughness?) {
    var metallic = source?.metallic ?: 1f
    var roughness = source?.roughness ?: 1f
    var properties = source?.properties
    var propertyChannels = source?.propertyChannels ?: RoughnessMetallicChannels.GB
    var metallicMap = source?.metallicMap
    var roughnessMap = source?.roughnessMap
    var normal = source?.normal
    var normalScale = source?.normalScale ?: 1f
    var occlusion = source?.occlusion
    var occlusionStrength = source?.occlusionStrength ?: 1f
    val emissive = source?.emissive?.let(::Vector3f) ?: Vector3f()
    var emission = source?.emission
    var specular = source?.specular ?: Specular.DEFAULT
    var clearcoat = source?.clearcoat
    var anisotropy = source?.anisotropy
    var sheen = source?.sheen
    var iridescence = source?.iridescence
    var diffuseTransmission = source?.diffuseTransmission
    var transmission = source?.transmission
    var volume = source?.volume
    var retroreflection = source?.retroreflection
    var scatter = source?.scatter
    var bentNormal = source?.bentNormal
    var preserveLayers = source?.preserveLayers ?: false
    var shaderFormat = source?.shaderFormat ?: PbrFormat.LAB_PBR

    fun anisotropy(strength: Float, rotation: Float = 0f, texture: TextureMap? = null) {
        anisotropy = Anisotropy(strength, rotation, texture)
    }

    fun anisotropy(strength: Float, rotation: Angle, texture: TextureMap? = null) {
        anisotropy = Anisotropy(strength, rotation, texture)
    }

    fun sheen(
        r: Float, g: Float, b: Float, roughness: Float = 0f, colorMap: TextureMap? = null, roughnessMap: TextureMap? = null,
    ) {
        sheen = Sheen(Vector3f(r, g, b), roughness, colorMap, roughnessMap)
    }

    fun iridescence(
        strength: Float, ior: Float = 1.3f, minimumNanometers: Float = 100f, maximumNanometers: Float = 400f,
        strengthMap: TextureMap? = null, thicknessMap: TextureMap? = null,
    ) {
        iridescence = Iridescence(strength, ior, minimumNanometers, maximumNanometers, strengthMap, thicknessMap)
    }

    fun diffuseTransmission(
        strength: Float, r: Float = 1f, g: Float = 1f, b: Float = 1f,
        strengthMap: TextureMap? = null, colorMap: TextureMap? = null,
    ) {
        diffuseTransmission = DiffuseTransmission(strength, Vector3f(r, g, b), strengthMap, colorMap)
    }

    fun transmission(strength: Float, texture: TextureMap? = null, dispersion: Float = 0f) {
        transmission = Transmission(strength, texture, dispersion)
    }

    fun retroreflection(strength: Float, texture: TextureMap? = null) {
        retroreflection = Retroreflection(strength, texture)
    }

    fun scatter(
        strength: Float, r: Float = 1f, g: Float = 1f, b: Float = 1f, anisotropy: Float = 0f,
        strengthMap: TextureMap? = null, colorMap: TextureMap? = null,
    ) {
        scatter = Scatter(strength, Vector3f(r, g, b), anisotropy, strengthMap, colorMap)
    }

    fun volume(
        thickness: Float, thicknessMap: TextureMap? = null, attenuationDistance: Float = Float.POSITIVE_INFINITY,
        r: Float = 1f, g: Float = 1f, b: Float = 1f,
    ) {
        volume = Volume(thickness, thicknessMap, Vector3f(r, g, b), attenuationDistance)
    }

    fun build() = MetallicRoughness(
        metallic, roughness, properties, normal, normalScale, occlusion, occlusionStrength,
        Vector3f(emissive), emission, specular, clearcoat, shaderFormat, metallicMap, roughnessMap, propertyChannels,
        anisotropy, sheen, iridescence, diffuseTransmission, transmission, volume,
        retroreflection, scatter, bentNormal, preserveLayers,
    )
}

@ModelDsl
class PackedPbrBuilder @PublishedApi internal constructor(source: PackedPbr?) {
    var normal = source?.normal
    var specular = source?.specular
    var diffuseTransmission = source?.diffuseTransmission
    var transmission = source?.transmission
    var normalScale = source?.normalScale ?: 1f
    var heightScale = source?.heightScale ?: 0f
    var wetness = source?.wetness ?: 0f

    fun build(format: PbrFormat) =
        PackedPbr(format, normal, specular, normalScale, heightScale, wetness, diffuseTransmission, transmission)
}
