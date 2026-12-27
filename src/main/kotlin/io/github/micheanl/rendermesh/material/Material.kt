package io.github.micheanl.rendermesh.material

class Material(
    val name: String = "",
    val color: Int = -1,
    val baseColorMap: TextureMap? = null,
    val alphaMode: AlphaMode = if (Rgba8.fromAbgr(color).opaque) AlphaMode.OPAQUE else AlphaMode.BLEND,
    val cutoff: Float = 0.5f,
    val unlit: Boolean = false,
    val doubleSided: Boolean = true,
    val surface: Surface? = null,
    val emissionMap: TextureMap? = null,
) {
    val baseColor: Rgba8 get() = Rgba8.fromAbgr(color)
    val usesPrimaryUv: Boolean
    val primaryUv: Int
    val secondaryUv: Int?
    val hasTransmission = when (surface) {
        is MetallicRoughness -> surface.transmission != null
        is PackedPbr -> surface.transmission != null
        else -> false
    }

    init {
        require(cutoff.isFinite())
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
