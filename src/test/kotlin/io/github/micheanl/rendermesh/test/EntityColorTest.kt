package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.ffm.EntityVertices
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.Rgba8
import io.github.micheanl.rendermesh.material.Transmission
import io.github.micheanl.rendermesh.material.entityColor
import java.lang.foreign.Arena
import org.joml.Vector3f
import org.joml.Vector4f

internal fun entityColors() {
    entityColors(false)
    entityColors(true)
}

private fun entityColors(morph: Boolean) {
    val factor = Vector4f(0.00120174f, 0.000992374f, 0.21763764f, 0.5f)
    val materials = listOf(
        Material(linearColor = factor, surface = MetallicRoughness(), alphaMode = AlphaMode.OPAQUE),
        Material(linearColor = factor, unlit = true, alphaMode = AlphaMode.BLEND),
        Material(linearColor = factor, surface = MetallicRoughness(transmission = Transmission(1f)), alphaMode = AlphaMode.MASK),
        Material(color = 0x80102030.toInt(), unlit = true),
    )
    RenderDSL.model {
        val a = vertex(0f, 0f, 0f)
        val b = vertex(1f, 0f, 0f, color = 0x80808080.toInt())
        val c = vertex(0f, 1f, 0f)
        if (morph) {
            morphOffset(b, Vector3f(), uv = null, color = Vector4f(0.125f))
            endMorph("color")
        }
        for (material in materials) {
            triangle(a, b, c)
            endPart(material)
        }
    }.use { model ->
        Arena.ofConfined().use { arena ->
            val geometry = EntityVertices.prepare(model.mesh, model.parts, arena, null) { _, _, _ -> }
            val direct = geometry.pack(arena, 1, -1, 0, 2, false).vertices
            val packed = geometry.pack(arena, 1, -1, 0, 2, true)
            val template = packed.vertices
            val tinted = geometry.pack(arena, 1, 0x80ffffff.toInt(), 0, 2, false).vertices
            val base = intArrayOf(0xff800304.toInt(), 0x80800304.toInt(), 0xff800304.toInt(), 0x80102030.toInt())
            val mixed = intArrayOf(0xff5d0202.toInt(), 0x405d0202, 0x805d0202.toInt(), 0x40081018)
            for (i in materials.indices) {
                val at = i * 3 * EntityVertices.STRIDE
                val material = materials[i]
                check(material.entityColor().abgr == base[i])
                if (material.linearColor != null) {
                    check(material.entityColor(Rgba8.fromAbgr(0x80808080.toInt())).abgr == mixed[i])
                    if (morph) {
                        val flags = template.getInt(at + 40)
                        check(flags and 8 != 0 && flags ushr 5 == i)
                        check((flags and 16 != 0) == (material.alphaMode == AlphaMode.OPAQUE))
                        val mapping = checkNotNull(packed.mapping)
                        val offset = (geometry.count + 7 * i + 4) * 4
                        check(mapping.getFloat(offset) == factor.x && mapping.getFloat(offset + 4) == factor.y)
                        check(mapping.getFloat(offset + 8) == factor.z)
                        check(template.getInt(at + EntityVertices.STRIDE + 36) == 0x80808080.toInt())
                    } else {
                        check(template.getInt(at + EntityVertices.STRIDE + 12) == mixed[i])
                        check(template.getInt(at + EntityVertices.STRIDE + 36) == -1)
                    }
                }
                check(direct.getInt(at + 12) == base[i]) { "Base color $i was ${direct.getInt(at + 12).toHexString()}" }
                check(direct.getInt(at + EntityVertices.STRIDE + 12) == mixed[i])
                check(tinted.getInt(at + 12) ushr 24 == if (base[i] ushr 24 == 255) 128 else 64)
                check(direct.getInt(at + 28) == if (materials[i].unlit) 2 else 1)
                check(template.getInt(at + 12) == base[i])
                check(template.getInt(at + 40) and 1 == 0)
            }
        }
    }
}
