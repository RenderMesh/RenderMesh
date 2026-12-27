package io.github.micheanl.rendermesh.format

import io.github.micheanl.rendermesh.material.Anisotropy
import io.github.micheanl.rendermesh.material.Clearcoat
import io.github.micheanl.rendermesh.material.DiffuseTransmission
import io.github.micheanl.rendermesh.material.Iridescence
import io.github.micheanl.rendermesh.material.MToon
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.RoughnessMetallicChannels
import io.github.micheanl.rendermesh.material.Sheen
import io.github.micheanl.rendermesh.material.Specular
import io.github.micheanl.rendermesh.material.SpecularGlossiness
import io.github.micheanl.rendermesh.material.Surface
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.Transmission
import io.github.micheanl.rendermesh.material.Volume
import java.nio.ByteBuffer
import org.joml.Vector3f

internal class LayerTable(private val data: ByteBuffer, private val format: PbrFormat, private val texture: (Int) -> TextureMap?) {
    private fun vector() = Vector3f(data.float, data.float, data.float)
    private fun map() = texture(data.int)
    private inline fun <T> layer(read: (Float) -> T): T? {
        val strength = data.float
        return if (strength == 0f) null else read(strength)
    }

    fun read(flags: Int, index: Int): Surface {
        data.position((index - 1) * Int.SIZE_BYTES)
        if (flags and 64 != 0) return toon()
        val properties = map()
        val normal = map()
        val normalScale = data.float
        val occlusion = map()
        val strength = data.float
        val emissive = vector()
        val emission = map()
        if (flags and 32 != 0) return SpecularGlossiness(
            vector(), data.float, properties, normal, normalScale, occlusion, strength, emissive, emission, format,
        )
        val metallic = data.float
        val roughness = data.float
        val specular = Specular(data.float, data.float, vector(), map(), map())
        val coat = layer { Clearcoat(it, data.float, map(), map(), map(), data.float) }
        val anisotropy = layer { Anisotropy(it, data.float, map()) }
        val sheen = if (data.int == 0) null else Sheen(vector(), data.float, map(), map())
        val iridescence = layer { Iridescence(it, data.float, data.float, data.float, map(), map()) }
        val diffuse = layer { DiffuseTransmission(it, vector(), map(), map()) }
        val transmission = layer { Transmission(it, map(), data.float) }
        val volume = layer { Volume(it, map(), vector(), data.float) }
        val redGreen = flags and 128 != 0
        return MetallicRoughness(
            metallic, roughness, properties, normal, normalScale, occlusion, strength, emissive, emission, specular, coat, format,
            metallicMap = if (redGreen) map() else null, roughnessMap = if (redGreen) map() else null,
            propertyChannels = if (redGreen) RoughnessMetallicChannels.RG else RoughnessMetallicChannels.GB,
            anisotropy = anisotropy, sheen = sheen, iridescence = iridescence, diffuseTransmission = diffuse,
            transmission = transmission, volume = volume,
        )
    }

    private fun toon() = MToon(
        vector(), map(), data.float, map(), data.float, data.float, data.float, map(), data.float, vector(), map(),
        if (data.int == 0) null else MToon.Rim(vector(), data.float, data.float, map(), data.float, map(), vector()), format,
    )
}
