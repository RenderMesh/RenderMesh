package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.compat.PackLighting
import io.github.micheanl.rendermesh.compat.StandardShaderLoader
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.RoughnessMetallicChannels
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.Transmission
import io.github.micheanl.rendermesh.material.edit
import io.github.micheanl.rendermesh.material.withoutPackedEmission
import io.github.micheanl.rendermesh.render.reusesEntityTexture
import io.github.micheanl.rendermesh.render.shaderKey
import io.github.micheanl.rendermesh.render.shaderSurface
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import io.github.micheanl.rendermesh.render.pipeline.SceneEncoding
import java.nio.ByteBuffer

private fun shaderPatches() {
    val bsl = """
        uniform sampler2D texture;
        vec3 lightVec;
        void main() {
            vec4 albedo = texture2D(texture, texCoord);
            float NoL = 0.5;
            vec3 newNormal = normal;
            vec3 viewPos = position;
            float subsurface = 0.0;
            float emission = 0.0;
            GetLighting(albedo.rgb, shadow, viewPos);
        }
    """.trimIndent()
    val complementary = """
        uniform sampler2D tex;
        vec3 lightVec;
        void DoLighting(inout vec4 color, vec3 viewPos, vec3 normalM) {
            float NdotL = dot(normalM, lightVec);
            float NdotLM = NdotLmax0 * 0.9999;
            color.rgb *= finalDiffuse;
        }
        void main() {
            vec4 color = texture2D(tex, texCoord);
            vec3 normalM = normal;
            vec3 viewPos = position;
            float emission = 0.0;
            DoLighting(color, shadowMult, emission);
        }
    """.trimIndent()
    check(SceneEncoding.detect(null) == null && SceneEncoding.detect("void main() {}") == null)
    check(SceneEncoding.detect(bsl) == SceneEncoding.LINEAR)
    check(SceneEncoding.detect(bsl + "albedo.rgb = sqrt(max(albedo.rgb, vec3(0.0)));") == SceneEncoding.SQUARE)
    check(SceneEncoding.detect(complementary) == SceneEncoding.GAMMA)
    for (shader in listOf(bsl, complementary)) {
        val program = "gbuffers_entities_translucent"
        val patched = PackLighting.extend(program, shader)
        check(patched != shader)
        check("renderMeshDetails" in patched && "renderMeshLighting" in patched)
        check("transmittedCoverage" in patched && "decodeSurfaceEmission" in patched)
        check(PackLighting.extend(program, patched) == patched)
        check(PackLighting.extend("composite", shader) == shader)
        val other = shader.replace("vec3 lightVec;", "vec3 otherLight;")
        check(PackLighting.extend(program, other) == other)
    }
}

internal fun checkPackMaterials() {
    shaderHooks()
    shaderPatches()
    var on = false
    val loader = StandardShaderLoader("other") { on }
    check(!loader.active && !loader.supportsPbr)
    on = true
    check(loader.active)
    var probes = 0
    val missing = StandardShaderLoader("missing") { probes++; throw NoSuchMethodError() }
    repeat(3) { check(!missing.active) }
    check(probes == 1)
    RenderDSL.model { point(vertex(0f, 0f, 0f)) }.use { model ->
        val input = byteArrayOf(0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 32, 40, 86, 44, 20, 127)
        val map = TextureMap(model.texture(ByteBuffer.wrap(input)))
        fun values(m: TextureMap?) = m?.image?.readPixels { texel -> List(4) { texel.get(it).toInt() and 255 } }
        val before = listOf(20, 44, 86, 127)
        for (format in PbrFormat.entries) {
            val lab = format == PbrFormat.LAB_PBR
            val pbr = PackedPbr(format, map, map)
            for (mask in 0..15) {
                val normal = mask and 1 != 0
                val ao = mask and 2 != 0
                val reflection = mask and 4 != 0
                val emission = mask and 8 != 0
                val result = checkNotNull(pbr.channels(normal, ao, reflection, emission, false, false))
                val expectedN = when {
                    lab && !normal && ao -> listOf(128, 128, 86, 255)
                    !normal -> null
                    lab && !ao -> listOf(20, 44, 255, 127)
                    else -> before
                }
                check(values(result.normal) == expectedN)
                val expectedS = listOf(if (reflection) 20 else 0, if (reflection) 44 else 0,
                    if (lab || emission) 86 else 0, if (lab && !emission) 255 else 127)
                check(values(result.specular) == expectedS)
                val image = checkNotNull(result.specular).image
                check(emission == if (lab) image.hasPartialAlpha else image.hasBlue)
                check(values(map) == before)
            }
        }
        for (layout in listOf(RoughnessMetallicChannels.MER, RoughnessMetallicChannels.MERS)) {
            val pbr = MetallicRoughness(properties = map, propertyChannels = layout)
            check(values(pbr.withoutPackedEmission()) == listOf(20, 0, 86, 127))
            check(values(map) == before)
        }
        val same = Material(baseColorMap = map)
        val overlay = Material(baseColorMap = map, emissionMap = map)
        val transparent = Material(baseColorMap = map, alphaMode = AlphaMode.BLEND)
        check(same.shaderKey(null, null) != overlay.shaderKey(null, null))
        check(same.shaderKey(null, null) != transparent.shaderKey(null, null))
        check(overlay.shaderKey(null, null).overlay === map)
        val mask = Material(baseColorMap = map, alphaMode = AlphaMode.MASK, cutoff = 0.25f)
        val clipped = mask.edit { cutoff = 0.75f }
        val faded = mask.edit { color = Material.rgba(1f, 1f, 1f, 0.25f) }
        for (other in listOf(transparent, same, clipped, faded)) {
            check(mask.shaderKey(null, null) != other.shaderKey(null, null))
            for (pbr in listOf(false, true)) check(!other.reusesEntityTexture(mask, pbr))
        }
        val red = mask.edit { color(1f, 0f, 0f) }
        check(red.reusesEntityTexture(mask, true))
        check(red.shaderKey(null, null) == mask.shaderKey(null, null))
        val glass = overlay.edit { pbr { transmission = Transmission(1f) } }
        check(overlay.shaderKey(null, null).content == Content.OPAQUE)
        for (source in listOf(null, glass.shaderSurface)) {
            check(glass.shaderKey(source, null).content == Content.COLOR)
        }
        check(Material(unlit = true, surface = MetallicRoughness()).shaderSurface == null)
    }
}
