package io.github.micheanl.rendermesh.format

import io.github.micheanl.rendermesh.material.Anisotropy
import io.github.micheanl.rendermesh.material.Clearcoat
import io.github.micheanl.rendermesh.material.DiffuseTransmission
import io.github.micheanl.rendermesh.material.Iridescence
import io.github.micheanl.rendermesh.material.MToon
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.RoughnessMetallicChannels
import io.github.micheanl.rendermesh.material.Retroreflection
import io.github.micheanl.rendermesh.material.Scatter
import io.github.micheanl.rendermesh.material.Sheen
import io.github.micheanl.rendermesh.material.Specular
import io.github.micheanl.rendermesh.material.SpecularGlossiness
import io.github.micheanl.rendermesh.material.Surface
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.Transmission
import io.github.micheanl.rendermesh.material.Volume
import java.nio.ByteBuffer
import org.joml.Matrix3f
import org.joml.Vector3f
import org.joml.Vector4f

internal class LayerTable(private val data: ByteBuffer, private val format: PbrFormat, private val texture: (Int) -> TextureMap?) {
    private fun vector() = Vector3f(data.float, data.float, data.float)
    private fun map() = texture(data.int)
    private fun basis(flags: Int): Matrix3f = if (flags and 256 == 0) Matrix3f() else Matrix3f(
        data.float, data.float, data.float,
        data.float, data.float, data.float,
        data.float, data.float, data.float,
    )

    fun color(index: Int): Vector4f {
        data.position((index - 1) * Int.SIZE_BYTES)
        return Vector4f(data.float, data.float, data.float, data.float)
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
        val mask = data.int
        val coat = if (mask and 1 != 0) Clearcoat(data.float, data.float, map(), map(), map(), data.float) else null
        val anisotropy = if (mask and 2 != 0) Anisotropy(data.float, data.float, map()) else null
        val sheen = if (mask and 4 != 0) Sheen(vector(), data.float, map(), map()) else null
        val iridescence = if (mask and 8 != 0) Iridescence(data.float, data.float, data.float, data.float, map(), map()) else null
        val diffuse = if (mask and 16 != 0) DiffuseTransmission(data.float, vector(), map(), map()) else null
        val transmission = if (mask and 32 != 0) Transmission(data.float, map(), data.float) else null
        val volume = if (mask and 64 != 0) Volume(data.float, map(), vector(), data.float, basis(flags)) else null
        val retro = if (mask and 128 != 0) Retroreflection(data.float, map()) else null
        val scatter = if (mask and 256 != 0) Scatter(data.float, vector(), data.float, map(), map()) else null
        val redGreen = flags and 128 != 0
        return MetallicRoughness(
            metallic, roughness, properties, normal, normalScale, occlusion, strength, emissive, emission, specular, coat, format,
            metallicMap = if (redGreen) map() else null, roughnessMap = if (redGreen) map() else null,
            propertyChannels = if (redGreen) RoughnessMetallicChannels.RG else RoughnessMetallicChannels.GB,
            anisotropy = anisotropy, sheen = sheen, iridescence = iridescence, diffuseTransmission = diffuse,
            transmission = transmission, volume = volume, retroreflection = retro, scatter = scatter,
            preserveLayers = flags and 512 != 0,
        )
    }

    private fun toon() = MToon(
        vector(), map(), data.float, map(), data.float, data.float, data.float, map(), data.float, vector(), map(),
        if (data.int == 0) null else MToon.Rim(vector(), data.float, data.float, map(), data.float, map(), vector()), format,
    )
}
