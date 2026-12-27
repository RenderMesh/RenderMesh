package io.github.micheanl.rendermesh.material

enum class PbrFormat { LAB_PBR, OLD_PBR }

class PackedPbr @JvmOverloads constructor(
    val format: PbrFormat,
    val normal: TextureMap? = null,
    val specular: TextureMap? = null,
    val normalScale: Float = 1f,
    val heightScale: Float = 0f,
    val wetness: Float = 0f,
    val diffuseTransmission: TextureMap? = null,
    val transmission: TextureMap? = null,
) : Surface {
    val primaryMap = requireNotNull(normal ?: specular ?: diffuseTransmission ?: transmission)

    init {
        require(normalScale.isFinite() && heightScale in 0f..1f && wetness in 0f..1f)
        require(heightScale == 0f || normal != null)
    }
}
