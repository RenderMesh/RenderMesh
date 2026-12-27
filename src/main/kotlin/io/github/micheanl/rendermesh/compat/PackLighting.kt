package io.github.micheanl.rendermesh.compat

internal object PackLighting {
    private const val SAMPLER = ShaderMaterial.DIFFUSE_TRANSMISSION
    private const val MAIN = "void main() {"
    private const val BSL = "GetLighting(albedo.rgb, shadow,"
    private const val COMPLEMENTARY = "void DoLighting(inout vec4 color,"
    private const val DIRECTION = "float NdotL = dot(normalM, lightVec);"
    private const val WEIGHT = "float NdotLM = NdotLmax0 * 0.9999;"
    private const val SAMPLE = "diffuseTransmissionSample = texture2D($SAMPLER, texCoord);"
    private const val DECLARATION = "uniform sampler2D $SAMPLER;\n"
    private const val GLASS = ShaderMaterial.TRANSMISSION
    private const val SAMPLE_GLASS = "transmissionSample = texture2D($GLASS, texCoord);"
    private const val EMISSION = ShaderMaterial.EMISSION
    private const val BASE_COLOR = ShaderMaterial.BASE_COLOR
    private const val LIT_COLOR = "DoLighting(color, shadowMult,"

    private val radiance = """
        uniform sampler2D $EMISSION;
        vec3 decodeSurfaceEmission(vec4 glow) {
            vec3 linearGlow = mix(glow.rgb / 12.92, pow((glow.rgb + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), glow.rgb));
            return linearGlow * exp2(floor(glow.a * 255.0 + 0.5) - 1.0);
        }
    """.trimIndent()
    private val readGlow = """
        vec4 emissionSample = texture2D($EMISSION, texCoord);
        hasOriginalAlbedo = emissionSample.a > 0.0 && emissionSample.a < 1.0;
        bool hasSurfaceEmission = hasOriginalAlbedo && any(greaterThan(emissionSample.rgb, vec3(0.0)));
    """.trimIndent()

    private val bslReads = listOf("texture2D(texture, texCoord)", "texture2DGradARB(texture, newCoord, dcdx, dcdy)")
    private val complementaryReads = listOf("texture2D(tex, texCoord)", "texture2DLod(tex, texCoord, 0)",
        "textureGrad(tex, texCoordM, dcdx, dcdy)")

    private fun String.originalColor(glow: Boolean, sampler: String, reads: List<String>): String {
        if (!glow) return this
        val declaration = "uniform sampler2D $sampler;"
        var result = replaceFirst(declaration, "$declaration\nuniform sampler2D $BASE_COLOR;\nbool hasOriginalAlbedo;")
        for (read in reads) {
            val original = read.replace("($sampler,", "($BASE_COLOR,")
            result = result.replace(read, "(hasOriginalAlbedo ? $original : $read)")
        }
        return result
    }

    private val transmission = """
        uniform sampler2D $GLASS;
        vec4 transmissionSample;
        float transmittedCoverage(float opacity, vec3 n, vec3 eye) {
            if (transmissionSample.a <= 0.0 || opacity <= 0.0 || opacity >= 1.0) return opacity;
            float angle = abs(dot(n, eye)) * inversesqrt(max(1e-12, dot(n, n) * dot(eye, eye)));
            float edge = 1.0 - min(angle, 1.0);
            float edge2 = edge * edge;
            float through = transmissionSample.a * dot(transmissionSample.rgb, vec3(0.2126, 0.7152, 0.0722));
            return opacity + min(1.0 - opacity, through) * edge2 * edge2 * edge;
        }
    """.trimIndent()

    private val bsl = """
        float frontLighting = NoL;
        if (diffuseTransmissionSample.a > 0.0) {
            float rear = clamp(-dot(newNormal, lightVec), 0.0, 1.0);
            NoL = mix(NoL, rear, diffuseTransmissionSample.a);
            float tint = diffuseTransmissionSample.a * (1.0 + rear - NoL);
            albedo.rgb = mix(albedo.rgb, pow(diffuseTransmissionSample.rgb, vec3(2.2)), tint);
            subsurface = 0.0;
        }
    """.trimIndent()

    private val complementary = """
        if (diffuseTransmissionSample.a > 0.0) {
            float rear = clamp(-NdotL, 0.0, 1.0);
            NdotLM = mix(NdotLM, rear, diffuseTransmissionSample.a);
            float tint = diffuseTransmissionSample.a * (1.0 + rear - NdotLM);
            color.rgb = mix(color.rgb, diffuseTransmissionSample.rgb, tint);
        }
    """.trimIndent()

    @JvmStatic
    fun iris(name: String, source: String?): String? =
        if (source != null && ShaderLoaders.irisPbr) extend(name, source) else source

    @JvmStatic
    fun aetherium(name: String, source: String?): String? =
        if (source != null && ShaderLoaders.aetheriumPbr) extend(name, source) else source

    fun extend(name: String, source: String): String {
        val translucent = when (name) {
            "gbuffers_entities", "gbuffers_entities_glowing", "gbuffers_block" -> false
            "gbuffers_entities_translucent", "gbuffers_block_translucent", "gbuffers_hand" -> true
            else -> return source
        }
        if (SAMPLER in source || GLASS in source || EMISSION in source || BASE_COLOR in source ||
            "diffuseTransmissionSample" in source || "transmissionSample" in source ||
            "transmittedCoverage" in source || "vec3 lightVec" !in source) return source
        val main = source.indexOf(MAIN)
        if (main < 0 || main != source.lastIndexOf(MAIN)) return source
        val body = main + MAIN.length
        val lighting = source.indexOf(BSL, body)
        if (lighting >= 0) {
            val end = source.indexOf(';', lighting)
            if (end < 0 || source.indexOf("vec4 albedo = texture2D(texture, texCoord)", body) !in body until lighting ||
                source.indexOf("float NoL =", body) !in body until lighting ||
                source.indexOf("vec3 newNormal", body) !in body until lighting ||
                source.indexOf("float subsurface", body) !in body until lighting) return source
            val glow = source.indexOf("float emission", body) in body until lighting && "uniform sampler2D texture;" in source
            val glass = (translucent || name == "gbuffers_block") &&
                source.indexOf("vec3 viewPos =", body) in body until lighting
            return buildString(source.length + bsl.length + transmission.length + 384) {
                append(source, 0, main).append(DECLARATION)
                if (glow) appendLine(radiance)
                if (glass) appendLine(transmission)
                append(MAIN)
                append("\nvec4 ").appendLine(SAMPLE)
                if (glow) appendLine(readGlow)
                if (glass) appendLine(SAMPLE_GLASS)
                append(source, body, lighting).appendLine(bsl)
                if (glass) appendLine("albedo.a = transmittedCoverage(albedo.a, newNormal, viewPos);")
                if (glow) appendLine("if (hasSurfaceEmission) emission = 0.0;")
                append(source, lighting, end + 1).append("\nNoL = frontLighting;\n")
                if (glow) appendLine("if (hasSurfaceEmission) albedo.rgb += decodeSurfaceEmission(emissionSample);")
                append(source, end + 1, source.length)
            }.originalColor(glow, "texture", bslReads)
        }
        val function = source.indexOf(COMPLEMENTARY)
        val call = source.indexOf(LIT_COLOR, body)
        if (function !in 0 until main || call < 0 ||
            source.indexOf("vec4 color = texture2D(tex, texCoord)", body) < 0) return source
        val after = source.indexOf(';', call) + 1
        val glow = after > call && "uniform sampler2D tex;" in source && source.indexOf("emission =", body) in body until call &&
            source.indexOf("emission", call) in call until after
        val direction = source.indexOf(DIRECTION, function)
        val end = source.indexOf("color.rgb *= finalDiffuse;", function)
        if (direction !in function until end || end >= main) return source
        val weight = source.indexOf(WEIGHT, direction)
        val directional = weight in direction until end
        val split = if (directional) weight + WEIGHT.length else direction + DIRECTION.length
        val glass = translucent && source.indexOf("vec3 viewPos,", function) in function until direction
        return buildString(source.length + complementary.length + transmission.length + 384) {
            append(source, 0, function).append(DECLARATION).append("vec4 diffuseTransmissionSample;\n")
            if (glow) appendLine(radiance)
            if (glass) appendLine(transmission)
            val facing = direction + DIRECTION.length
            append(source, function, facing).appendLine()
            if (glass) appendLine("color.a = transmittedCoverage(color.a, normalM, viewPos);")
            append(source, facing, split).appendLine()
            if (directional) appendLine(complementary)
            else appendLine("if (diffuseTransmissionSample.a > 0.0) color.rgb = mix(color.rgb, diffuseTransmissionSample.rgb, diffuseTransmissionSample.a);")
            append(source, split, body).appendLine().appendLine(SAMPLE)
            if (glass) appendLine(SAMPLE_GLASS)
            if (glow) {
                appendLine(readGlow)
                append(source, body, call).appendLine("if (hasSurfaceEmission) emission = 0.0;")
                append(source, call, after).appendLine()
                appendLine("if (hasSurfaceEmission) color.rgb = sqrt(color.rgb * color.rgb + decodeSurfaceEmission(emissionSample));")
                append(source, after, source.length)
            } else append(source, body, source.length)
        }.originalColor(glow, "tex", complementaryReads)
    }
}
