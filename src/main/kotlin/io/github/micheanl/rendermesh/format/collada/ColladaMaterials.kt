package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.TextureLibrary
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.io.ModelInput
import io.github.micheanl.rendermesh.material.*
import java.net.URI
import kotlin.math.sqrt
import org.joml.Vector4f
import org.joml.Vector4fc
import org.joml.Vector3f
import org.w3c.dom.Element

internal class ColladaMaterials(root: Element, source: ModelInput, mesh: ModelBuilder) {
    private val textures = TextureLibrary(source, mesh)
    private val format = source.pbrFormat ?: PbrFormat.LAB_PBR
    private val lights = root.child("library_lights") != null
    private val images = root.children("library_images").flatMap { it.children("image") }
        .associate { it.id() to it.child("init_from")?.textContent?.trim() }
    private val effects = root.children("library_effects").flatMap { it.children("effect") }.associateBy { it.id() }
    private val materials = root.children("library_materials").flatMap { it.children("material") }.associateBy { it.id() }
    private val cache = mutableMapOf<String, Material>()

    operator fun get(id: String) = cache.getOrPut(id) {
        val material = materials[id] ?: return@getOrPut Material.DEFAULT
        val effect = effects[material.child("instance_effect")?.ref()]?.child("profile_COMMON")
            ?: return@getOrPut Material.DEFAULT
        material(effect, material.getAttribute("name"))
    }

    fun definitions(standalone: Boolean): Map<String, MaterialDefinition> = materials.mapValues { (id, source) ->
        val effect = source.child("instance_effect")?.ref().orEmpty()
        val value = if (standalone && effect in effects) get(id) else cache[id]
        MaterialDefinition(source.getAttribute("name"), effect, value)
    }

    fun effects(standalone: Boolean): Map<String, EffectDefinition> = buildMap {
        for ((id, source) in effects) {
            val profile = source.child("profile_COMMON") ?: continue
            val shading = profile.child("technique")?.children()?.firstOrNull() ?: continue
            val colors = linkedMapOf<String, Vector4fc>()
            val scalars = linkedMapOf<String, Float>()
            val maps = linkedMapOf<String, EffectDefinition.Texture>()
            val parameters = linkedMapOf<String, String>()
            for (channel in shading.children()) {
                val key = channel.localName
                channel.child("color")?.let {
                    val c = it.textContent.floats()
                    if (c.size >= 3 && c.all(Float::isFinite)) colors[key] = Vector4f(c[0], c[1], c[2], c.getOrElse(3) { 1f })
                }
                channel.child("float")?.textContent?.trim()?.toFloatOrNull()?.takeIf(Float::isFinite)?.let { scalars[key] = it }
                channel.child("param")?.let { parameters[key] = it.getAttribute("ref") }
                channel.child("texture")?.let { texture ->
                    val samplerId = texture.getAttribute("texture")
                    val image = sampler(profile, samplerId).second
                    maps[key] = EffectDefinition.Texture(samplerId, texture.getAttribute("texcoord"), images[image])
                }
            }
            val name = source.getAttribute("name")
            val mode = shading.child("transparent")?.getAttribute("opaque").orEmpty().ifEmpty { "A_ONE" }
            put(id, EffectDefinition(name, shading.localName, colors, scalars, maps, parameters, mode,
                if (standalone) material(profile, name) else null))
        }
    }

    private fun material(effect: Element, name: String): Material {
        val shading = effect.child("technique")?.children()?.firstOrNull() ?: return Material.DEFAULT
        val unlit = shading.localName == "constant"
        val diffuse = shading.child("diffuse") ?: if (unlit) shading.child("emission") else null
        val values = diffuse?.child("color")?.textContent?.floats()
        val alpha = (values?.getOrNull(3) ?: 1f) * shading.opacity()
        val rgba = if (values == null) Material.rgba(1f, 1f, 1f, alpha)
            else Material.rgba(values[0], values[1], values[2], alpha)
        val base = diffuse?.child("texture")?.let { texture(effect, it) }
        val surface = if (unlit) null else {
            val packed = base?.let { textures.packed(it.first, it.second.sampler) }
            packed ?: surface(shading, effect)
        }
        return Material(name, rgba, base?.second, unlit = unlit, surface = surface)
    }

    private fun Element.opacity(): Float {
        val factor = child("transparency")?.child("float")?.textContent?.trim()?.toFloat() ?: 1f
        val transparent = child("transparent") ?: return factor
        val color = transparent.child("color")?.textContent?.floats() ?: return factor
        val mode = transparent.getAttribute("opaque")
        val value = if (mode.startsWith("RGB")) {
            color[0] * 0.2126f + color[1] * 0.7152f + color[2] * 0.0722f
        } else color.getOrElse(3) { 1f }
        return if (mode.endsWith("ZERO")) 1f - value * factor else value * factor
    }

    private fun surface(shading: Element, effect: Element): MetallicRoughness? {
        fun scalar(key: String) = shading.child(key)?.child("float")?.textContent?.trim()?.toFloat()
        fun color(key: String) = shading.child(key)?.child("color")?.textContent?.floats()?.let {
            Vector3f(it[0], it[1], it[2])
        }
        fun map(key: String) = shading.child(key)?.child("texture")?.let { texture(effect, it)?.second }
        val glow = map("emission")
        val emission = color("emission") ?: Vector3f(if (glow == null) 0f else 1f)
        val lit = shading.localName == "phong" || shading.localName == "blinn"
        if (!lit && !lights && glow == null && emission.lengthSquared() == 0f) return null
        val shininess = scalar("shininess")?.coerceAtLeast(0f) ?: 0f
        val ior = scalar("index_of_refraction")?.takeIf { it >= 1f } ?: 1.5f
        return MetallicRoughness(
            metallic = 0f, roughness = sqrt(sqrt(2f / (shininess + 2f))),
            emissive = emission, emission = glow, shaderFormat = format,
            specular = Specular(ior, if (lit) 1f else 0f, color("specular") ?: Vector3f(1f), colorMap = map("specular")),
        )
    }

    private fun sampler(effect: Element, id: String): Pair<Element?, String> {
        val params = effect.children("newparam").associateBy { it.getAttribute("sid") }
        val settings = params[id]?.child("sampler2D")
        val surface = settings?.child("source")?.textContent?.trim()
        val image = params[surface]?.child("surface")?.child("init_from")?.textContent?.trim() ?: id
        return settings to image
    }

    private fun texture(effect: Element, texture: Element): Pair<String, TextureMap>? {
        val (settings, imageId) = sampler(effect, texture.getAttribute("texture"))
        val uri = images[imageId]?.let { URI(it.replace('\\', '/').replace(" ", "%20")) } ?: return null
        if (uri.isOpaque || uri.authority != null || uri.isAbsolute && uri.scheme != "file" && uri.scheme.length != 1) return null
        fun wrap(key: String) = when (settings?.child(key)?.textContent?.trim()) {
            "MIRROR" -> TextureSampler.Wrap.MIRROR
            "CLAMP", "BORDER", "NONE" -> TextureSampler.Wrap.CLAMP
            else -> TextureSampler.Wrap.REPEAT
        }
        val state = TextureSampler(wrap("wrap_s"), wrap("wrap_t"))
        return textures.external(uri.path)?.let { (key, image) -> key to TextureMap(image, state) }
    }
}
