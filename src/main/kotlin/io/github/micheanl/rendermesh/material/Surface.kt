package io.github.micheanl.rendermesh.material

import org.joml.Vector3fc

sealed interface Surface

internal val Material.needsTangents: Boolean
    get() = when (val layer = surface) {
        is MetallicRoughness -> layer.normal != null || layer.bentNormal != null || layer.clearcoat?.normal != null || layer.anisotropy != null
        is PbrSurface -> layer.normal != null
        is PackedPbr -> layer.normal != null
        is MToon -> layer.normal != null
        else -> false
    }

sealed interface PbrSurface : Surface {
    val normal: TextureMap?
    val normalScale: Float
    val occlusion: TextureMap?
    val occlusionStrength: Float
    val emissive: Vector3fc
    val emission: TextureMap?
    val shaderFormat: PbrFormat
}
