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

    fun channels(
        normals: Boolean, occlusion: Boolean, specular: Boolean, emission: Boolean,
        diffuseTransmission: Boolean, transmission: Boolean,
    ): PackedPbr? {
        val lab = format == PbrFormat.LAB_PBR
        val n = when {
            lab && (normals || occlusion) -> {
                val mask = (if (normals) 0 else 0xff00ffff.toInt()) or (if (occlusion) 0 else 0xff0000)
                normal?.mask(mask, 0xffff8080.toInt())
            }
            normals -> normal
            else -> null
        }
        val gloss = if (specular) 0 else 0xffff
        val glow = if (emission) 0 else if (lab) 0xff000000.toInt() else 0xff0000
        val s = this.specular?.mask(gloss or glow, 0xff000000.toInt())
        val diffuse = this.diffuseTransmission.takeIf { diffuseTransmission }
        val glass = this.transmission.takeIf { transmission }
        if (n == null && s == null && diffuse == null && glass == null) return null
        return PackedPbr(format, n, s, if (normals) normalScale else 0f, if (normals) heightScale else 0f,
            if (specular) wetness else 0f, diffuse, glass)
    }
}

private fun TextureMap.mask(mask: Int, fill: Int) = if (mask == 0) this else copy(image = image.mask(mask, fill))

fun MetallicRoughness.withoutPackedEmission(): TextureMap? = when (propertyChannels) {
    RoughnessMetallicChannels.MER, RoughnessMetallicChannels.MERS -> properties?.mask(0xff00, 0)
    else -> properties
}
