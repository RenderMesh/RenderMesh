package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.TextureImage
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.TextureTransform
import io.github.micheanl.rendermesh.material.Transmission
import io.github.micheanl.rendermesh.render.draw.DepthMode
import io.github.micheanl.rendermesh.render.draw.refractionLayers
import io.github.micheanl.rendermesh.render.material.MaterialTransform
import java.nio.ByteBuffer
import org.joml.Vector4f

internal fun materialTransforms() {
    val map = TextureMap(TextureImage(ByteBuffer.allocate(0), 0))
    val original = Material(baseColorMap = map, alphaMode = AlphaMode.MASK)
    val transform = MaterialTransform(original, 12, 5)
    check(transform.matches(original, 12, 5))
    check(!transform.matches(original, 11, 5))
    check(!transform.matches(original, 12, 6))
    for (color in listOf(-1, 0xff00ff00.toInt())) for (mode in AlphaMode.entries) {
        for (unlit in listOf(true, false)) for (cutoff in listOf(0.5f, 0.2f)) {
            for (rotation in listOf(0f, 1f)) {
                val texture = map.copy(transform = TextureTransform(rotation = rotation))
                val other = Material("different", color, texture, mode, cutoff, unlit, surface = MetallicRoughness())
                val same = color == -1 && mode == AlphaMode.MASK && !unlit && cutoff == 0.5f && rotation == 0f
                check(transform.matches(other, 12, 5) == same)
            }
        }
    }
    val mask = ByteBuffer.allocate(32)
    transform.writeMask(mask)
    check(mask.getFloat(0) == 1f && mask.getFloat(20) == 1f && mask.getFloat(28) == 0.5f)

    val tint = Vector4f(0.25f, 0.5f, 0.75f, 0.625f)
    val pbr = MetallicRoughness(transmission = Transmission(0.5f))
    val glass = Material(alphaMode = AlphaMode.BLEND, linearColor = tint, doubleSided = false, surface = pbr)
    val twoSided = Material(surface = pbr, doubleSided = true)
    check(MeshPart(0, 12, original).refractionLayers == 0)
    check(MeshPart(0, 12, glass).refractionLayers == 1)
    for (faces in 1..4) check(MeshPart(0, faces * 3, twoSided).refractionLayers == minOf(3, faces))
    val constants = ByteBuffer.allocate(128).position(64)
    MaterialTransform(glass, 0, 0).writeMask(constants, filter = true)
    check(constants.position() == 112 && constants.getFloat(76) == tint.w)
    check(constants.getFloat(92) == 1f / 255f)
    check(constants.getFloat(96) == tint.x && constants.getFloat(100) == tint.y && constants.getFloat(104) == tint.z)
    for (mode in DepthMode.entries) {
        check(!mode.cull(singleSided = false))
        check(mode.cull(!glass.doubleSided) == (mode == DepthMode.FILTER || mode == DepthMode.REFRACTION))
    }
}
