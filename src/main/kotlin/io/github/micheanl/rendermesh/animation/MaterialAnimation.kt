package io.github.micheanl.rendermesh.animation

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ffm.AnimationFrame
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.material.*
import java.nio.ByteBuffer
import org.joml.Vector3f
import org.joml.Vector3fc
import org.joml.Vector4f

internal class MaterialCurves(input: ByteBuffer, parts: Map<Int, IntArray>, label: (ByteBuffer) -> String) {
    val count = input.int
    val width: Int
    val groups: List<MaterialChannels>

    init {
        var offset = 0
        val channels = mutableMapOf<Int, MaterialChannels>()
        repeat(count) {
            val id = input.int
            val path = label(input)
            val size = input.int
            val initial = Vector4f(input.float, input.float, input.float, input.float)
            parts[id]?.let { indices ->
                channels.getOrPut(id) { MaterialChannels(indices, initial) }.add(path, offset)
            }
            offset = Math.addExact(offset, size)
        }
        width = offset
        groups = channels.values.toList()
    }
}

internal class MaterialAnimation(private val model: Model) {
    private val sampled = model.parts.toMutableList()
    val parts: List<MeshPart> = java.util.Collections.unmodifiableList(sampled)
    val active get() = current != null
    private var current: MaterialCurves? = null
    private var values = FloatArray(0)
    var revision = 0L
        private set

    private fun restore() {
        for (group in current?.groups ?: return) {
            for (part in group.parts) sampled[part] = model.parts[part]
        }
    }

    fun reset() {
        if (current == null) return
        restore()
        current = null
        revision++
    }

    fun sample(clip: MaterialCurves, frame: AnimationFrame, start: Int) {
        if (values.size < clip.width) values = FloatArray(clip.width)
        var changed = clip !== current
        for (i in 0 until clip.width) {
            val value = frame[start + i]
            if (values[i] != value) changed = true
            values[i] = value
        }
        if (!changed) return
        if (current !== clip) restore()
        for (i in clip.groups.indices) {
            val group = clip.groups[i]
            val material = group.sample(model.parts[group.parts.first()].material, values)
            for (part in group.parts) sampled[part] = model.parts[part].copy(material = material)
        }
        current = clip
        revision++
    }
}

internal class MaterialChannels(val parts: IntArray, private val emission: Vector4f) {
    private class Uv {
        var offset = -1
        var scale = -1
        var rotation = -1

        fun sample(map: TextureMap, v: FloatArray): TextureMap {
            val t = map.transform
            val uv = TextureTransform(
                if (offset < 0) t.offsetU else v[offset], if (offset < 0) t.offsetV else v[offset + 1],
                if (scale < 0) t.scaleU else v[scale], if (scale < 0) t.scaleV else v[scale + 1],
                if (rotation < 0) t.rotation else v[rotation],
            )
            return if (uv == t) map else map.copy(transform = uv)
        }
    }

    private val factors = HashMap<String, Int>()
    private val transforms = HashMap<String, Uv>()
    private var surfaceAnimated = false

    fun add(path: String, index: Int) {
        val marker = "/extensions/KHR_texture_transform/"
        val layer = path.substringBefore(marker)
        val name = path.substringAfterLast('/')
        if (name != "baseColorFactor" && name != "alphaCutoff" && layer != "pbrMetallicRoughness/baseColorTexture") {
            surfaceAnimated = true
        }
        if (layer == path) {
            factors[if (name == "scale") path.substringBeforeLast('/').substringAfterLast('/') else name] = index
            return
        }
        val map = transforms.getOrPut(layer.substringAfterLast('/')) { Uv() }
        when (name) {
            "offset" -> map.offset = index
            "scale" -> map.scale = index
            "rotation" -> map.rotation = index
        }
    }

    fun sample(source: Material, v: FloatArray): Material {
        fun map(key: String, value: TextureMap?) = if (value == null) null else transforms[key]?.sample(value, v) ?: value
        fun scalar(key: String, original: Float) = factors[key]?.let { v[it] } ?: original
        fun unit(key: String, original: Float) = scalar(key, original).coerceIn(0f, 1f)
        fun positive(key: String, original: Float) = scalar(key, original).coerceAtLeast(0f)
        fun color(key: String, original: Vector3fc, max: Float = 1f): Vector3fc {
            val index = factors[key] ?: return original
            return Vector3f(v[index].coerceIn(0f, max), v[index + 1].coerceIn(0f, max), v[index + 2].coerceIn(0f, max))
        }
        val builder = MaterialBuilder(source.name, source)
        factors["baseColorFactor"]?.let {
            builder.linearColor = Vector4f(v[it], v[it + 1], v[it + 2], v[it + 3]).max(ZERO).min(ONE)
        }
        builder.cutoff = positive("alphaCutoff", source.cutoff)
        builder.baseColorMap = map("baseColorTexture", source.baseColorMap)
        if (!surfaceAnimated) return builder.build()
        val base = source.surface as? MetallicRoughness ?: return builder.build()
        val p = PbrBuilder(base)
        p.properties = map("metallicRoughnessTexture", p.properties)
        p.normal = map("normalTexture", p.normal)
        p.bentNormal = map("bentNormalTexture", p.bentNormal)
        p.occlusion = map("occlusionTexture", p.occlusion)
        p.emission = map("emissiveTexture", p.emission)
        p.normalScale = scalar("normalTexture", p.normalScale)
        p.occlusionStrength = unit("strength", p.occlusionStrength)
        p.metallic = unit("metallicFactor", p.metallic)
        p.roughness = unit("roughnessFactor", p.roughness)
        if ("emissiveFactor" in factors || "emissiveStrength" in factors) {
            val rgb = color("emissiveFactor", Vector3f(emission.x, emission.y, emission.z))
            p.emissive.set(rgb).mul(positive("emissiveStrength", emission.w))
        }
        val spec = base.specular
        val ior = positive("ior", spec.ior)
        p.specular = Specular(
            if (ior == 0f) 0f else maxOf(1f, ior), unit("specularFactor", spec.strength),
            color("specularColorFactor", spec.color, Float.MAX_VALUE),
            map("specularTexture", spec.strengthMap), map("specularColorTexture", spec.colorMap),
        )
        base.clearcoat?.let {
            p.clearcoat = Clearcoat(
                unit("clearcoatFactor", it.strength), unit("clearcoatRoughnessFactor", it.roughness),
                map("clearcoatTexture", it.strengthMap), map("clearcoatRoughnessTexture", it.roughnessMap),
                map("clearcoatNormalTexture", it.normal), scalar("clearcoatNormalTexture", it.normalScale),
            )
        }
        base.anisotropy?.let {
            p.anisotropy = Anisotropy(
                unit("anisotropyStrength", it.strength), scalar("anisotropyRotation", it.rotation),
                map("anisotropyTexture", it.texture),
            )
        }
        base.sheen?.let {
            p.sheen = Sheen(
                color("sheenColorFactor", it.color), unit("sheenRoughnessFactor", it.roughness),
                map("sheenColorTexture", it.colorMap), map("sheenRoughnessTexture", it.roughnessMap),
            )
        }
        base.iridescence?.let {
            p.iridescence = Iridescence(
                unit("iridescenceFactor", it.strength), maxOf(1f, scalar("iridescenceIor", it.ior)),
                positive("iridescenceThicknessMinimum", it.minimumNanometers),
                positive("iridescenceThicknessMaximum", it.maximumNanometers),
                map("iridescenceTexture", it.strengthMap), map("iridescenceThicknessTexture", it.thicknessMap),
            )
        }
        base.diffuseTransmission?.let {
            p.diffuseTransmission = DiffuseTransmission(
                unit("diffuseTransmissionFactor", it.strength), color("diffuseTransmissionColorFactor", it.color),
                map("diffuseTransmissionTexture", it.strengthMap), map("diffuseTransmissionColorTexture", it.colorMap),
            )
        }
        base.transmission?.let {
            p.transmission = Transmission(
                unit("transmissionFactor", it.strength), map("transmissionTexture", it.texture),
                positive("dispersion", it.dispersion),
            )
        }
        base.volume?.let {
            p.volume = Volume(
                positive("thicknessFactor", it.thickness), map("thicknessTexture", it.thicknessMap),
                color("attenuationColor", it.attenuationColor),
                maxOf(Float.MIN_VALUE, scalar("attenuationDistance", it.attenuationDistance)), it.meshFromModel,
            )
        }
        base.retroreflection?.let {
            p.retroreflection = Retroreflection(
                unit("retroreflectionFactor", it.strength), map("retroreflectionTexture", it.texture),
            )
        }
        base.scatter?.let {
            p.scatter = Scatter(
                unit("scatterStrengthFactor", it.strength), color("multiscatterColorFactor", it.color),
                scalar("scatterAnisotropy", it.anisotropy).coerceIn(-0.99999994f, 0.99999994f),
                map("scatterStrengthTexture", it.strengthMap), map("multiscatterColorTexture", it.colorMap),
            )
        }
        builder.surface = p.build()
        return builder.build()
    }

    private companion object {
        val ZERO = Vector4f(0f)
        val ONE = Vector4f(1f)
    }
}
