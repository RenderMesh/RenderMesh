package io.github.micheanl.rendermesh.bootstrap

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.material.PbrFormat
import java.util.Properties
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.resources.ResourceProvider

class PackModels @JvmOverloads constructor(
    private val resources: ResourceProvider,
    private val loader: RenderAPI = RenderAPI(),
) {
    @JvmOverloads
    fun load(id: Identifier, pbrFormat: PbrFormat? = textureFormat(), materialVariant: String? = null): Model =
        loader.load(id.toString(), pbrFormat, materialVariant) { name ->
            resources.getResource(resolveModelResource(id, name)).orElse(null)?.open()
        }

    fun textureFormat(): PbrFormat? {
        val resource = resources.getResource(FORMAT).orElse(null) ?: return PbrFormat.OLD_PBR
        val properties = Properties()
        resource.open().use { properties.load(it) }
        return when (properties.getProperty("format")?.substringBefore('/')?.trim()?.lowercase()) {
            "lab-pbr" -> PbrFormat.LAB_PBR
            null, "old-pbr", "seus-pbr" -> PbrFormat.OLD_PBR
            else -> null
        }
    }

    private companion object {
        val FORMAT: Identifier = Identifier.withDefaultNamespace("optifine/texture.properties")
    }
}

internal fun resolveModelResource(model: Identifier, name: String): Identifier {
    val direct = if (':' in name) Identifier.parse(name) else null
    val namespace = (direct ?: model).namespace
    require(namespace != "." && namespace != "..") { "Invalid resource namespace" }
    val path = direct?.path ?: name
    require(path.isNotEmpty() && !path.startsWith('/')) { "Invalid model resource: $name" }
    val folder = if (direct == null) model.path.substringBeforeLast('/', "") else ""
    val segments = ArrayList<String>()
    for (part in "$folder/$path".split('/')) {
        when (part) {
            "", "." -> continue
            ".." -> {
                require(segments.isNotEmpty()) { "Resource outside namespace: $name" }
                segments.removeLast()
            }
            else -> segments.add(part)
        }
    }
    require(segments.isNotEmpty()) { "Empty model resource: $name" }
    return (direct ?: model).withPath(segments.joinToString("/"))
}
