package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.TextureImage
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.render.material.LayerPlan
import java.lang.foreign.Arena
import java.nio.ByteBuffer

internal fun entityCodes() = Arena.ofConfined().use { arena ->
    val maps = List(256) { TextureMap(TextureImage(ByteBuffer.allocate(0), 0x100000001L)) }
    fun material(layer: Int, roughness: Float, metallic: Float = 0f) =
        Material(baseColorMap = maps[layer], surface = MetallicRoughness(metallic, roughness))
    fun codes(materials: List<Material>, bake: (FloatArray) -> ByteArray? = { values ->
        ByteArray(values.size) { Math.rint(values[it] * 255.0).toInt().toByte() }
    }) = RenderDSL.model {
        for (material in materials) {
            triangle(vertex(0f, 0f, 0f), vertex(1f, 0f, 0f), vertex(0f, 1f, 0f))
            endPart(material)
        }
    }.use { model -> checkNotNull(LayerPlan.create(model, arena)).entityCodes(model.parts, bake) }

    val all = checkNotNull(codes(List(256) { material(it, it / 255f) }))
    check(all.contentEquals(ShortArray(256) { ((255 - it) shl 8 or it).toShort() }))
    val first = material(0, 1f)
    val repeated = codes(listOf(first, material(1, 0.4999f), material(0, 0.5001f), material(1, 0f)))
    check(repeated.contentEquals(shortArrayOf(0, 0x8001.toShort(), 0x7f00, 0xff01.toShort())))
    val boundary = listOf(material(0, 0.9666292f), material(1, 0.5f), material(0, 0.5f))
    check(codes(boundary) { values ->
        check(values.contentEquals(floatArrayOf(1f - 0.9666292f, 0.5f, 0.5f)))
        byteArrayOf(8, 127, 127)
    }.contentEquals(shortArrayOf(0x0800, 0x7f01, 0x7f00)))
    check(codes(boundary) { ByteArray(it.size) } == null)
    check(codes(boundary) { null } == null)
    check(codes(listOf(first, material(1, 1f, 1f))) == null)
}
