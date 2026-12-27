package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.ffm.DrawPlan
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Clearcoat
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.Specular
import io.github.micheanl.rendermesh.material.TextureImage
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.TextureSampler
import io.github.micheanl.rendermesh.material.TextureTransform
import io.github.micheanl.rendermesh.material.Transmission
import io.github.micheanl.rendermesh.render.material.LayerPlan
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.IntBuffer
import org.joml.Vector3f

private fun layerMap(size: Int = 2) = TextureMap(TextureImage(ByteBuffer.allocate(0), size.toLong() shl 32 or size.toLong()))

private fun faces(materials: List<Material>, shared: Boolean = false): Model = RenderDSL.model {
    for (material in materials) {
        val a = if (shared && vertexCount > 0) 0 else vertex(0f, 0f, 0f)
        triangle(a, vertex(1f, 0f, 0f), vertex(0f, 1f, 0f))
        endPart(material)
    }
}

private fun IntBuffer.words() = List(remaining()) { get(position() + it) }

internal fun layerPlans() = Arena.ofConfined().use { arena ->
    orderedLayers(arena)
    val a = layerMap()
    val b = layerMap()
    val precise = 0.67891234f
    fun material(map: TextureMap, pbr: MetallicRoughness = MetallicRoughness(0.1f, precise, specular = Specular())) =
        Material(baseColorMap = map, surface = pbr)
    val first = material(a)
    val second = material(b, MetallicRoughness(0.2f, Math.nextUp(precise)))
    val materials = listOf(first, second, material(a.copy(), MetallicRoughness(0.3f, 1f)))
    faces(materials).use { model ->
        val original = model.mesh.indices.hashCode()
        val plan = checkNotNull(LayerPlan.create(model, arena))
        check(plan.maps == listOf(a, b))
        check(plan.ranges.data.words() == listOf(0, 3, 3, 3, 6, 3))
        check(plan.ranges.indirect(arena, 2, 7).asIntBuffer().words() == listOf(3, 2, 0, 7, 3, 2, 3, 7, 3, 2, 6, 7))
        val split = mutableListOf<Pair<Int, Int>>()
        plan.ranges.chunks(2) { start, count -> split.add(start to count) }
        check(split == listOf(0 to 2, 2 to 1))
        val data = plan.factors
        check(data.isDirect && data.order() == LITTLE_ENDIAN && data.remaining() == model.mesh.vertexCount * 12)
        for (i in materials.indices) {
            val pbr = materials[i].surface as MetallicRoughness
            repeat(3) { j ->
                val offset = (i * 3 + j) * 12
                check(data.getFloat(offset) == pbr.metallic && data.getFloat(offset + 4) == pbr.roughness)
                check(data.getFloat(offset + 8) == if (i == 1) 1f else 0f)
            }
        }
        check(model.mesh.indices.hashCode() == original)
    }
    faces(listOf(first, material(a.copy())), shared = true).use { check(LayerPlan.create(it, arena) != null) }
    faces(List(128) { first }).use { check(LayerPlan.create(it, arena, 128) == null) }
    faces(listOf(first, first, material(a.copy())), shared = true).use {
        val plan = checkNotNull(LayerPlan.create(it, arena, 2))
        check(plan.ranges.data.words() == listOf(0, 6, 0, 6, 3, 0))
        check(plan.ranges.indirect(arena, 3, 5).asIntBuffer().words() == listOf(6, 3, 0, 0, 5, 3, 3, 6, 0, 5))
    }
    for (other in listOf(
        material(b), material(a, MetallicRoughness(0.1f, Math.nextUp(precise))),
        material(a, MetallicRoughness(Math.nextUp(0.1f), precise)),
    )) {
        faces(listOf(first, other), shared = true).use { check(LayerPlan.create(it, arena) == null) }
    }
    val incompatible = listOf(
        Material.DEFAULT, Material(baseColorMap = a, surface = first.surface, unlit = true),
        Material(baseColorMap = a, surface = first.surface, doubleSided = false),
        Material(baseColorMap = a, surface = first.surface, color = 0xff00ff00.toInt()),
        Material(baseColorMap = a, surface = first.surface, emissionMap = b),
        material(layerMap(0)), material(layerMap(4)), material(a.copy(uvSet = 1)),
        material(a.copy(sampler = TextureSampler.CLAMP)), material(a.copy(transform = TextureTransform(rotation = 0.2f))),
        material(b, MetallicRoughness(specular = Specular(ior = 1.4f))),
        material(b, MetallicRoughness(specular = Specular(strength = 0.5f))),
        material(b, MetallicRoughness(specular = Specular(color = Vector3f(0.5f)))),
        material(b, MetallicRoughness(specular = Specular(colorMap = a))),
        material(b, MetallicRoughness(normal = b)), material(b, MetallicRoughness(clearcoat = Clearcoat(1f))),
        material(b, MetallicRoughness(emissive = Vector3f(0.1f))), material(b, MetallicRoughness(transmission = Transmission(1f))),
    ) + listOf(AlphaMode.MASK, AlphaMode.BLEND).map { Material(baseColorMap = a, surface = first.surface, alphaMode = it) }
    for (other in incompatible) {
        faces(listOf(first, other)).use { check(LayerPlan.create(it, arena) == null) }
    }
    RenderDSL.model {
        point(vertex(0f, 0f, 0f))
        endPart(first)
    }.use { check(LayerPlan.create(it, arena) == null) }
    for (size in listOf(256, 257)) {
        faces(List(size) { material(layerMap()) }).use { check((LayerPlan.create(it, arena) != null) == (size == 256)) }
    }
    for (size in listOf(0, 4096)) {
        faces(List(2) { material(layerMap(size)) }).use { check(LayerPlan.create(it, arena) == null) }
    }
}

private fun orderedLayers(arena: Arena) {
    val maps = List(100) { layerMap() }
    val materials = List(10_000) { index ->
        Material(baseColorMap = maps[index % maps.size], surface = MetallicRoughness(0.25f, index / 10_000f))
    }
    faces(materials).use { model ->
        val plan = checkNotNull(LayerPlan.create(model, arena, 128))
        check(plan.maps == maps)
        val ranges = plan.ranges
        check(ranges.count == materials.size)
        val commands = ranges.indirect(arena, 2, 5).asIntBuffer()
        var cursor = 0
        DrawPlan.forEach(model.parts, null, { materials[it] }) { part, _, count, _ ->
            val offset = cursor++ * 4
            check(commands[offset] == count && commands[offset + 1] == 2)
            check(commands[offset + 2] == model.parts[part].firstIndex && commands[offset + 3] == 5)
            for (i in 0 until count) {
                val v = model.mesh.indexAt(commands[offset + 2] + i)
                check(plan.factors.getFloat(v * 12) == 0.25f)
                check(plan.factors.getFloat(v * 12 + 4) == part / 10_000f)
                check(plan.factors.getFloat(v * 12 + 8) == (part % 100).toFloat())
            }
        }
        check(cursor == ranges.count)
    }
}
