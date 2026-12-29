package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.render.material.MaterialFrames
import io.github.micheanl.rendermesh.render.material.Optics
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import org.joml.Vector4f

internal fun materialAnimations() {
    val bytes = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN)
    for (v in floatArrayOf(
        0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f,
        0f, 2f,
        1f, 0f, 0f, 1f, 0f, 0f, 1f, 0.5f,
        0f, 0f, 1f, 0.5f,
        0f, 1f,
    )) bytes.putFloat(v)
    val buffer = Base64.getEncoder().encodeToString(bytes.array())
    val properties = listOf(
        "pbrMetallicRoughness/baseColorFactor" to 0,
        "pbrMetallicRoughness/baseColorTexture/extensions/KHR_texture_transform/offset" to 1,
        "pbrMetallicRoughness/roughnessFactor" to 2,
        "extensions/KHR_materials_clearcoat/clearcoatFactor" to 2,
        "normalTexture/extensions/KHR_texture_transform/rotation" to 2,
        "extensions/KHR_materials_transmission/transmissionFactor" to 2,
        "extensions/KHR_materials_emissive_strength/emissiveStrength" to 2,
    )
    val channels = properties.joinToString { (key, sampler) ->
        """{"sampler":$sampler,"target":{"path":"pointer","extensions":{"KHR_animation_pointer":{"pointer":"/materials/1/$key"}}}}"""
    }
    val json = """
        {"asset":{"version":"2.0"},"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0,
        "extensionsUsed":["KHR_animation_pointer","KHR_materials_clearcoat","KHR_materials_transmission","KHR_materials_emissive_strength","KHR_texture_transform"],
        "buffers":[{"byteLength":128,"uri":"data:application/octet-stream;base64,$buffer"}],
        "bufferViews":[{"buffer":0,"byteLength":128}],
        "accessors":[
            {"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[0,0,0],"max":[1,1,0]},
            {"bufferView":0,"byteOffset":36,"componentType":5126,"count":2,"type":"SCALAR","min":[0],"max":[2]},
            {"bufferView":0,"byteOffset":44,"componentType":5126,"count":2,"type":"VEC4"},
            {"bufferView":0,"byteOffset":76,"componentType":5126,"count":2,"type":"VEC2"},
            {"bufferView":0,"byteOffset":92,"componentType":5126,"count":2,"type":"SCALAR"},
            {"bufferView":0,"componentType":5126,"count":3,"type":"VEC2"}
        ],
        "images":[{"uri":"data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGOor///HwAGewL9SXkReQAAAABJRU5ErkJggg=="}],
        "textures":[{"source":0}],
        "materials":[{},{"pbrMetallicRoughness":{"baseColorFactor":[1,1,1,1],"roughnessFactor":1,"baseColorTexture":{"index":0,"extensions":{"KHR_texture_transform":{"offset":[0,0]}}}},
            "normalTexture":{"index":0,"extensions":{"KHR_texture_transform":{"rotation":0}}},
            "extensions":{"KHR_materials_clearcoat":{"clearcoatFactor":0},"KHR_materials_transmission":{"transmissionFactor":0},"KHR_materials_emissive_strength":{"emissiveStrength":0}},
            "emissiveFactor":[0.5,1,0]}],
        "meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":5},"material":1},{"attributes":{"POSITION":0},"material":0}]}],
        "animations":[{"name":"paint","samplers":[{"input":1,"output":2},{"input":1,"output":3},{"input":1,"output":4}],"channels":[$channels]}]}
    """.trimIndent()
    RenderAPI().decode("material.gltf", ByteBuffer.wrap(json.toByteArray())).use { model ->
        val clip = model.animations.single()
        check(clip.duration == 2f && clip.materialCount == properties.size)
        check(clip.morphCount == 0 && clip.jointCount == 0)
        val a = model.newState()
        val b = model.newState()
        var live = 0
        var uploads = 0
        val pending = ArrayDeque<Runnable>()
        val frames = MaterialFrames(checkNotNull(a.materials), model.parts[0].material, pending::addLast) { parts, owner ->
            live++
            uploads++
            owner.track(AutoCloseable { live-- })
            parts[0].material
        }
        check(frames.current() === model.parts[0].material && uploads == 0)
        a.animate(0, 1f)
        val material = a.material(0)
        check(material.writeColor(Vector4f()) == Vector4f(0.5f, 0f, 0.5f, 0.75f))
        check(frames.current() === material && live == 1 && uploads == 1)
        val uv = checkNotNull(material.baseColorMap).transform
        check(uv.offsetU == 0.5f && uv.offsetV == 0.25f)
        val pbr = material.surface as MetallicRoughness
        check(material.hasTransmission && Optics.of(pbr).refractive)
        check(pbr.roughness == 0.5f && pbr.clearcoat?.strength == 0.5f)
        check(pbr.emissive.x() == 0.25f && pbr.emissive.y() == 0.5f)
        check(pbr.normal?.transform?.rotation == 0.5f)
        check(a.material(1) === model.parts[1].material && b.material(0) === model.parts[0].material)
        a.animate(0, 3f, true)
        check(a.material(0) === material)
        check(frames.current() === material && uploads == 1)
        repeat(32) { i ->
            a.animate(0, i / 16f)
            val sample = frames.current()
            check(live == 2) { "The previous submission must remain valid until the render task runs" }
            pending.removeFirst().run()
            check(sample === a.material(0) && live == 1)
            check(sample.hasTransmission == (i != 0))
            check(Optics.of(checkNotNull(sample.surface)).refractive == sample.hasTransmission)
        }
        a.reset()
        check(frames.current() === b.material(0) && live == 1)
        pending.removeFirst().run()
        check(live == 0)
        for (time in listOf(0f, 0.5f, 1f)) {
            a.animate(0, time)
            frames.current()
        }
        check(live == 3)
        pending.removeFirst().run()
        check(live == 1)
        a.animate(0, 1.5f)
        frames.current()
        frames.close()
        check(live == 0)
        pending.removeFirst().run()
        check(live == 0 && pending.isEmpty())
        a.reset()
        check(a.material(0) === b.material(0))
        a.animate(0, 2f)
        check(runCatching { frames.current() }.exceptionOrNull() is IllegalStateException)
        check(live == 0)
    }
}
