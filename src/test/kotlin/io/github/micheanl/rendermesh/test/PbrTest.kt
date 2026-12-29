package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.Retroreflection
import io.github.micheanl.rendermesh.material.Scatter
import io.github.micheanl.rendermesh.material.edit
import io.github.micheanl.rendermesh.render.material.MaterialTransform
import io.github.micheanl.rendermesh.render.material.mipmapContent
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import java.nio.ByteBuffer
import org.joml.Vector3f
import org.joml.Vector4f

private fun material(json: String, checkMaterial: (Material) -> Unit) {
    val scene = triangle(json)
    RenderAPI().decode("surface.gltf", ByteBuffer.wrap(scene.toByteArray())).use { checkMaterial(it.parts.single().material) }
}

private fun triangle(json: String, nodes: String = """{"mesh":0}""", roots: String = "0"): String {
    return """
        {"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[$roots]}],"nodes":[$nodes],
        "buffers":[{"byteLength":36,"uri":"data:application/octet-stream;base64,AAAAAAAAAAAAAAAAAACAPwAAAAAAAAAAAAAAAAAAgD8AAAAA"}],
        "bufferViews":[{"buffer":0,"byteLength":36}],
        "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[1,1,0]},
            {"bufferView":0,"componentType":5126,"count":3,"type":"VEC2"}],
        "images":[{"uri":"data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGOor///HwAGewL9SXkReQAAAABJRU5ErkJggg=="}],
        "textures":[{"source":0}],
        "materials":[$json],"meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":1,"TEXCOORD_1":1},"material":0}]}]}
    """.trimIndent()
}

private fun sharedVolume() {
    val volume = """{"extensions":{
        "KHR_materials_transmission":{"transmissionFactor":1},
        "KHR_materials_volume":{"thicknessFactor":2,"attenuationDistance":0.155}
    }}"""
    val nodes = """{"scale":[0.25,0.25,0.25],"children":[1]},{"mesh":0},{"mesh":0,"scale":[-2,1,0.5]}"""
    RenderAPI().decode("shared.gltf", ByteBuffer.wrap(triangle(volume, nodes, "0,2").toByteArray())).use { model ->
        val media = model.parts.map { checkNotNull((it.material.surface as MetallicRoughness).volume) }
        check(media.size == 2 && media.all { it.thickness == 2f && it.attenuationDistance == 0.155f })
        val small = media.single { it.meanScale == 0.25f }
        val stretched = media.single { it.meanScale == 1f }
        for (axis in listOf(Vector3f(1f, 0f, 0f), Vector3f(0f, 1f, 0f), Vector3f(0f, 0f, 1f))) {
            check(small.thickness / small.meshFromModel.transform(axis, Vector3f()).length() == 0.5f)
        }
        check(stretched.meshFromModel.transform(Vector3f(1f)) == Vector3f(-0.5f, 1f, 2f))
    }
}

internal fun pbrMaterials() {
    sharedVolume()
    for ((type, parameters) in listOf(Material::class.java to 9, MetallicRoughness::class.java to 21)) {
        val original = type.constructors.single { it.parameterCount == parameters && !it.isSynthetic }
        val signature = original.parameterTypes.toList() + Int::class.javaPrimitiveType +
            Class.forName("kotlin.jvm.internal.DefaultConstructorMarker")
        check(type.constructors.any { it.isSynthetic && it.parameterTypes.toList() == signature })
        check(type.getConstructor().newInstance().javaClass == type)
    }
    for (alpha in listOf(0.001f, 0.4999f, 0.5f, 0.5001f, 0.9999f, 1f)) {
        val direct = Material(linearColor = Vector4f(1f, 1f, 1f, alpha))
        check(direct.alphaMode == if (alpha < 1f) AlphaMode.BLEND else AlphaMode.OPAQUE)
        material("""{"alphaMode":"MASK","pbrMetallicRoughness":{"baseColorFactor":[0.00120174,0.000992374,0.21763764,$alpha]}}""") {
            val exact = Vector4f(0.00120174f, 0.000992374f, 0.21763764f, alpha)
            check(it.writeColor(Vector4f()) == exact)
            check(it.edit { color = -1 }.writeColor(Vector4f()) == Vector4f(1f))
            val other = it.edit { linearColor = Vector4f(exact).apply { x = 0.001f } }
            check(other.color == it.color && !MaterialTransform(it, 0, 0).matches(other, 0, 0))
            val bytes = ByteBuffer.allocate(32)
            MaterialTransform(it.edit { name = "edited" }, 0, 0).writeMask(bytes)
            check(bytes.getFloat(12) == alpha) { "alpha $alpha became ${bytes.getFloat(12)}" }
        }
    }
    check(Content.entries.filter { it.opaqueBase }.toSet() == setOf(Content.OPAQUE, Content.PBR_NORMAL))
    check(AlphaMode.OPAQUE.mipmapContent == Content.OPAQUE)
    for (mode in listOf(AlphaMode.MASK, AlphaMode.BLEND)) check(mode.mipmapContent == Content.COLOR)
    material("""{"extensions":{"KHR_materials_unlit":{}},"pbrMetallicRoughness":{"baseColorFactor":[1,0.21763764,0,1]}}""") {
        check(it.unlit && it.surface == null && it.linearColor == Vector4f(1f, 0.21763764f, 0f, 1f))
    }
    material("""{"extensions":{
        "KHR_materials_retroreflection":{"retroreflectionFactor":0.8,"retroreflectionTexture":{"index":0}},
        "KHR_materials_scatter":{"scatterStrengthFactor":0.4,"multiscatterColorFactor":[0.25,0,0.9],"scatterAnisotropy":-0.45,
          "scatterStrengthTexture":{"index":0,"texCoord":1},"multiscatterColorTexture":{"index":0}},
        "KHR_materials_transmission":{"transmissionFactor":0.25},
        "KHR_materials_volume":{"thicknessFactor":0.1,"attenuationDistance":0.02}}}""") {
        val pbr = it.edit { pbr { roughness = 0.8f } }.surface as MetallicRoughness
        val retro = checkNotNull(pbr.retroreflection)
        val medium = checkNotNull(pbr.scatter)
        check(retro.strength == 0.8f && retro.texture != null)
        check(medium.color == Vector3f(0.25f, 0f, 0.9f) && medium.anisotropy == -0.45f && medium.strength == 0.4f)
        check(medium.colorMap == retro.texture && medium.strengthMap?.uvSet == 1 && it.secondaryUv == 1)
        check(pbr.volume?.attenuationDistance == 0.02f && it.hasTransmission && !it.edit { unlit = true }.hasTransmission)
    }
    for (bad in listOf(-1f, 1f, Float.NaN, Float.POSITIVE_INFINITY)) {
        check(runCatching { Scatter(1f, anisotropy = bad) }.isFailure)
    }
    check(MetallicRoughness(retroreflection = Retroreflection(0f), scatter = Scatter(1f)).let {
        it.retroreflection == null && it.scatter == null
    })
}
