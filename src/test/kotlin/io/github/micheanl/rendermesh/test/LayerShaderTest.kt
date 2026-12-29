package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.compat.LayerShader

internal fun layerShaders() {
    val version = "#version 330 core\n#extension GL_ARB_shader_texture_lod: enable\n"
    val vertex = version + """
        flat out ivec3 iris_entityInfo;
        in ivec3 iris_Entity;
        void main() {
            iris_entityInfo = iris_Entity;
            gl_Position = vec4(0.0);
        }
    """.trimIndent()
    fun fragment(sampler: String, marker: String, reads: String) = version + """
        flat in ivec3 iris_entityInfo;
        uniform sampler2D $sampler;
        uniform sampler2D normals;
        uniform sampler2D specular;
        void $marker() {}
        void main() {
            $reads
        }
    """.trimIndent()
    val bsl = fragment("gtexture", "GetLighting", """
        vec4 albedo = texture(gtexture, texCoord);
        vec4 n = textureGrad(normals, coord, dx, dy);
        vec4 p = textureLod(specular, coord, 0);
        albedo = textureGrad(gtexture, coord, dx, dy);
        if (albedo.a < 0.5) discard;
    """.trimIndent())
    val (v, f) = checkNotNull(LayerShader.patch(vertex, bsl))
    check(v.startsWith(version) && f.startsWith(version))
    check("in ivec4 iris_Entity;" in v && "iris_entityInfo = iris_Entity.xyz;" in v)
    check("uniform sampler2DArray renderMeshLayers;" in f && "uniform sampler2D gtexture;" in f)
    check("renderMeshMaterial = iris_Entity.w;" in v && "flat out int renderMeshMaterial;" in v)
    check("flat in int renderMeshMaterial;" in f && "float((renderMeshMaterial >> 8) & 255) * (1.0 / 255.0)" in f)
    check("textureGrad(renderMeshLayers, vec3(coord, float((renderMeshMaterial & 255))), dx, dy)" in f)
    check("textureGrad(normals, coord, dx, dy)" in f && "textureLod(specular, coord, 0).gba" in f)
    check("if (albedo.a < 0.5) discard;" in f && "texture(gtexture," !in f)
    val details = bsl.replace("void GetLighting()", "uniform sampler2D renderMeshDetails;\nvoid GetLighting()")
    val withDetails = checkNotNull(LayerShader.patch(vertex, details)).second
    check("uniform sampler2D renderMeshDetails;" in withDetails && "texture(renderMeshLayers," in withDetails)
    val other = fragment("tex", "DoLighting", """
        vec4 color = texture(tex, texCoord);
        vec2 size = textureSize(tex, 0);
        vec4 p = texelFetch(tex, ivec2(texCoord * size) + ivec2(1, 0), 0);
        vec4 m = texture(specular, texCoord);
        vec4 g = textureGrad(specular, coord, dx, dy);
        float s = textureLod(tex, texCoord, 0).a;
    """.trimIndent())
    val transformed = checkNotNull(LayerShader.patch(vertex, other)).second
    check("textureSize(tex, 0)" in transformed && "texture(specular, texCoord).gba" in transformed)
    check("texelFetch(renderMeshLayers, ivec3(ivec2(texCoord * size) + ivec2(1, 0)," in transformed)
    check("textureLod(renderMeshLayers, vec3(texCoord," in transformed)
    check("textureGrad(specular, coord, dx, dy).gba" in transformed)
    val shadow = fragment("tex", "DoNaturalShadowCalculation", "vec4 color1 = textureLod(tex, texCoord, 0);")
    val shadowVertex = vertex.replace("330 core", "400 core").replace("void main()", "uniform sampler2D tex;\nvoid main()")
        .replace("gl_Position = vec4(0.0);", "gl_Position = texture(tex, uv);")
    val (sv, sf) = checkNotNull(LayerShader.patch(shadowVertex, shadow))
    check("texture(renderMeshLayers, vec3(uv, float((iris_Entity.w & 255))))" in sv)
    check("textureLod(renderMeshLayers, vec3(texCoord, float((renderMeshMaterial & 255))), 0)" in sf)
    val plain = fragment("tex", "test", "vec4 albedo = texture(tex, texCoord.xy); float premult = 0.0;")
    check("texture(renderMeshLayers, vec3(texCoord.xy," in checkNotNull(LayerShader.patch(vertex, plain)).second)
    for (invalid in listOf(
        bsl.replace("GetLighting", "other"), bsl + "\nfloat renderMeshLayers;",
        bsl + "\nint id = gl_PrimitiveID;", bsl + "\nuniform int gtextureId;",
        bsl + "\nvec4 extra = textureProj(gtexture, uvw);", bsl + "\nvec4 extra = textureOffset(specular, uv, off);",
        bsl + "\nvec4 extra = texture(gtexture, uv, bias);", bsl + "\nvec4 extra = custom(gtexture, uv);",
        bsl + "\nvec4 extra = texture(Sampler0, uv);", bsl.replace("uniform sampler2D gtexture;", ""),
    )) check(LayerShader.patch(vertex, invalid) == null)
    check(LayerShader.patch(vertex.replace("ivec3 iris_Entity", "vec3 iris_Entity"), bsl) == null)
    check(LayerShader.patch(vertex + "\nint id = gl_DrawID;", bsl) == null)
    check(LayerShader.patch(vertex + "\nuniform int gtextureId;", bsl) == null)
    check(LayerShader.patch(v, f) == null)
}
