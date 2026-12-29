package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.ffm.EntityVertices
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import java.lang.foreign.Arena
import org.joml.Vector2f
import org.joml.Vector3f

internal fun entityLayers() {
    entityColors()
    verifyLayers(shortArrayOf(0, 1, Short.MIN_VALUE, -1), attributes = false)
    verifyLayers(ShortArray(65536) { it.toShort() }, attributes = true)
}

private fun verifyLayers(codes: ShortArray, attributes: Boolean) {
    val lit = Material(color = 0xffcafede.toInt(), surface = MetallicRoughness())
    val unlit = Material(unlit = true)
    RenderDSL.model {
        val a = vertex(0f, 0f, 0f, nz = 1f)
        val b = vertex(1f, 0f, 0f, u = 1f, nz = 1f)
        val c = vertex(0f, 1f, 0f, v = 1f, nz = 1f)
        if (attributes) {
            morphOffset(a, Vector3f(), uv = Vector2f(0.25f, 0f), color = null)
            endMorph("uv")
        }
        for (i in codes.indices) {
            triangle(a, b, c)
            endPart(if (i % 2 == 0) lit else unlit)
        }
    }.use { model ->
        Arena.ofConfined().use { arena ->
            check(model.mesh.hasMorphAttributes == attributes)
            fun prepare(layers: ShortArray?) = EntityVertices.prepare(
                model.mesh, model.parts, arena, null, layers,
            ) { packed, indices, width ->
                check(packed.count == codes.size * 3)
                check(width == if (packed.count <= 65536) 2 else 4)
                for (i in 0 until packed.count) {
                    val index = if (width == 2) indices.short.toInt() and 65535 else indices.int
                    check(index == i)
                }
            }
            val plain = prepare(null)
            val layered = prepare(codes)
            fun EntityVertices.pack(template: Boolean) = pack(arena, 0x00120034, 0xff689abc.toInt(), 5, 0x00f000f0, template)
            val expected = plain.pack(false).vertices
            for (i in 0 until plain.count) {
                val metadata = i * EntityVertices.STRIDE + 36
                check(expected.getLong(metadata) == 0L)
                expected.putShort(metadata + 6, codes[i / 3])
            }
            check(expected == layered.pack(false).vertices)
            val template = plain.pack(true)
            val actual = layered.pack(true)
            check(template.vertices == actual.vertices && template.mapping == actual.mapping)
            check(template.mapping?.remaining() == plain.count * 4 + if (attributes) codes.size * 28 else 0)
            check(runCatching { prepare(ShortArray(0)) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
}
