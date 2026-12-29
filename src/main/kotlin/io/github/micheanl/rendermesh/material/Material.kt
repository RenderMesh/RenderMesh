package io.github.micheanl.rendermesh.material

import org.joml.Vector3f
import org.joml.Vector4f
import org.joml.Vector4fc

class Material(
    val name: String = "",
    color: Int = -1,
    val baseColorMap: TextureMap? = null,
    alphaMode: AlphaMode? = null,
    val cutoff: Float = 0.5f,
    val unlit: Boolean = false,
    val doubleSided: Boolean = true,
    val surface: Surface? = null,
    val emissionMap: TextureMap? = null,
    linearColor: Vector4fc?,
) {
    constructor() : this("")

    constructor(
        name: String = "",
        color: Int = -1,
        baseColorMap: TextureMap? = null,
        alphaMode: AlphaMode = if (Rgba8.fromAbgr(color).opaque) AlphaMode.OPAQUE else AlphaMode.BLEND,
        cutoff: Float = 0.5f,
        unlit: Boolean = false,
        doubleSided: Boolean = true,
        surface: Surface? = null,
        emissionMap: TextureMap? = null,
    ) : this(name, color, baseColorMap, alphaMode, cutoff, unlit, doubleSided, surface, emissionMap, null)

    val linearColor: Vector4fc? = linearColor?.let(::Vector4f)
    val color = linearColor?.let { rgba(it.x(), it.y(), it.z(), it.w()) } ?: color
    val alpha get() = linearColor?.w() ?: (baseColor.alpha / 255f)
    val alphaMode = alphaMode ?: if (alpha < 1f) AlphaMode.BLEND else AlphaMode.OPAQUE
    val transparent get() = alpha == 0f

    fun writeColor(out: Vector4f): Vector4f = linearColor?.let { out.set(it) } ?: baseColor.write(out)
    fun writeColor(out: Vector3f): Vector3f = linearColor?.let { out.set(it.x(), it.y(), it.z()) } ?: baseColor.write(out)

    val baseColor: Rgba8 get() = Rgba8.fromAbgr(color)
    val usesPrimaryUv: Boolean
    val primaryUv: Int
    val secondaryUv: Int?
    val hasTransmission = !unlit && when (surface) {
        is MetallicRoughness -> (surface.transmission?.strength ?: 0f) > 0f
        is PackedPbr -> surface.transmission != null
        else -> false
    }

    init {
        require(cutoff.isFinite() && linearColor?.isFinite != false)
        val maps = when (surface) {
            is MetallicRoughness -> {
                val coat = surface.clearcoat
                listOfNotNull(
                    baseColorMap, surface.normal, surface.properties, surface.metallicMap, surface.roughnessMap,
                    surface.occlusion, surface.emission, surface.specular.strengthMap, surface.specular.colorMap,
                    coat?.strengthMap, coat?.roughnessMap, coat?.normal, surface.anisotropy?.texture,
                    surface.sheen?.colorMap, surface.sheen?.roughnessMap,
                    surface.iridescence?.strengthMap, surface.iridescence?.thicknessMap,
                    surface.diffuseTransmission?.strengthMap, surface.diffuseTransmission?.colorMap,
                    surface.transmission?.texture, surface.volume?.thicknessMap,
                    surface.retroreflection?.texture, surface.scatter?.strengthMap, surface.scatter?.colorMap, surface.bentNormal,
                )
            }
            is SpecularGlossiness -> listOfNotNull(
                baseColorMap, surface.normal, surface.properties, surface.occlusion, surface.emission,
            )
            is MToon -> listOfNotNull(
                baseColorMap, surface.shade, surface.shiftMap, surface.normal, surface.emission, surface.rim?.mask,
            )
            else -> null
        }
        if (maps != null) {
            usesPrimaryUv = maps.isNotEmpty() || emissionMap != null
            primaryUv = maps.firstOrNull()?.uvSet ?: 0
            secondaryUv = maps.firstOrNull { it.uvSet != primaryUv }?.uvSet
            require(maps.all { it.uvSet == primaryUv || it.uvSet == secondaryUv }) { "Material needs more than two UV sets" }
        } else if (surface is PackedPbr) {
            val reference = baseColorMap ?: surface.primaryMap
            require(listOfNotNull(surface.normal, surface.specular, surface.diffuseTransmission, surface.transmission).all {
                it.uvSet == reference.uvSet && it.transform == reference.transform
            }) { "Packed PBR maps must share texture coordinates" }
            usesPrimaryUv = true
            primaryUv = reference.uvSet
            secondaryUv = null
        } else {
            usesPrimaryUv = baseColorMap != null || emissionMap != null
            primaryUv = baseColorMap?.uvSet ?: 0
            secondaryUv = if (surface is ToonSurface && surface.sphereMode == ToonSurface.SphereMode.SUB_TEXTURE) 1 else null
        }
    }

    companion object {
        val DEFAULT = Material()

        fun rgba(r: Float, g: Float, b: Float, a: Float = 1f): Int =
            Rgba8.normalized(r, g, b, a).abgr
    }
}
