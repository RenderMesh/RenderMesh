package io.github.micheanl.rendermesh.compat

internal object LayerShader {
    private const val ATTRIBUTE = "in ivec3 iris_Entity;"
    private const val ASSIGN = "iris_entityInfo = iris_Entity;"
    private const val VARYING = "flat in ivec3 iris_entityInfo;"
    private const val SAMPLER = "uniform sampler2DArray renderMeshLayers;"
    private val input = Regex("""\biris_Entity\b""")
    private val reads = Regex(
        """\b(texture|textureLod|textureGrad|texelFetch)\((gtexture|tex|specular), """ +
            """(\w+(?:\.\w+)?|ivec2\([^();\n]+\)(?: \+ ivec2\([^();\n]+\))?)(, [\w.]+)?(, [\w.]+)?\)""",
    )
    private val unchanged = Regex("""uniform sampler2D (?:gtexture|tex);|textureSize\((?:gtexture|tex|specular), \d+\)""")
    private val unsupported = Regex("""\b(?:gtexture|tex|Sampler0|u_MainSampler)\b|[(,]\s*specular\b""")

    fun patch(vertex: String, fragment: String): Pair<String, String>? {
        if (!vertex.startsWith("#version 330 core\n") && !vertex.startsWith("#version 400 core\n") ||
            !fragment.startsWith("#version 330 core\n") || "renderMeshLayers" in vertex || "renderMeshLayers" in fragment ||
            "renderMeshMaterial" in vertex || "renderMeshMaterial" in fragment ||
            ATTRIBUTE !in vertex || ASSIGN !in vertex || input.findAll(vertex).count() != 2 ||
            VARYING !in fragment || "flat out ivec3 iris_entityInfo;" !in vertex ||
            "void main() {" !in vertex || "void main() {" !in fragment) return null
        if ("gtextureId" in vertex || "gtextureId" in fragment ||
            "gl_PrimitiveID" in fragment || "gl_DrawID" in vertex || "gl_BaseVertex" in vertex) return null
        val known = when {
            "void GetLighting(" in fragment -> "texture(gtexture, texCoord)" in fragment
            "void DoLighting(" in fragment -> "texture(tex, texCoord)" in fragment
            "void DoNaturalShadowCalculation(" in fragment -> "textureLod(tex, texCoord, 0)" in fragment
            else -> "texture(tex, texCoord.xy)" in fragment && "float premult =" in fragment
        }
        if (!known) return null
        val v = rewrite(vertex, true) ?: return null
        val f = rewrite(fragment, false) ?: return null
        return v.replace(ATTRIBUTE, "in ivec4 iris_Entity;\nflat out int renderMeshMaterial;")
            .replace(ASSIGN, "iris_entityInfo = iris_Entity.xyz;\n    renderMeshMaterial = iris_Entity.w;") to
            f.replace(VARYING, "$VARYING\nflat in int renderMeshMaterial;")
    }

    private fun rewrite(source: String, vertex: Boolean): String? {
        if (unsupported.containsMatchIn(source.replace(reads, "").replace(unchanged, ""))) return null
        val packed = if (vertex) "iris_Entity.w" else "renderMeshMaterial"
        val layer = "($packed & 255)"
        var cursor = 0
        var array = false
        val result = StringBuilder(source.length)
        for (match in reads.findAll(source)) {
            val (op, sampler, uv, a, b) = match.destructured
            val valid = when (op) {
                "texture" -> a.isEmpty()
                "textureGrad" -> b.isNotEmpty()
                else -> a.isNotEmpty() && b.isEmpty()
            }
            if (!valid || "uniform sampler2D $sampler;" !in source) return null
            result.append(source, cursor, match.range.first)
            if (sampler == "specular") {
                result.append("vec4(float(($packed >> 8) & 255) * (1.0 / 255.0), ${match.value}.gba)")
            } else {
                array = true
                val coord = if (op == "texelFetch") "ivec3($uv, $layer)" else "vec3($uv, float($layer))"
                result.append("$op(renderMeshLayers, $coord$a$b)")
            }
            cursor = match.range.last + 1
        }
        if (cursor == 0) return source
        val text = result.append(source, cursor, source.length).toString()
        val marker = if (vertex) ATTRIBUTE else VARYING
        return if (array) text.replaceFirst(marker, "$marker\n$SAMPLER") else text
    }
}
