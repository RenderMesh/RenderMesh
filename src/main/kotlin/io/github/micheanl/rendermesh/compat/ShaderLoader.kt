package io.github.micheanl.rendermesh.compat

import io.github.micheanl.rendermesh.material.PbrFormat
import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.SemanticVersion
import net.fabricmc.loader.api.Version
import net.minecraft.client.renderer.texture.TextureHandle

interface ShaderLoader {
    val id: String
    val active: Boolean
    val shadowPass: Boolean get() = false
    val reverseZ: Boolean get() = true
    val shadowResolution: Int get() = 0
    val shadowDistance: Double get() = 0.0
    val supportsPbr: Boolean get() = true

    fun registerMaterial(material: ShaderMaterial): AutoCloseable? = null
}

enum class ShaderChannel(val uniform: String) {
    DIFFUSE_TRANSMISSION(ShaderMaterial.DIFFUSE_TRANSMISSION),
    TRANSMISSION(ShaderMaterial.TRANSMISSION),
    SPECULAR_GLOSSINESS(ShaderMaterial.SPECULAR_GLOSSINESS),
    EMISSION(ShaderMaterial.EMISSION),
    BASE_COLOR(ShaderMaterial.BASE_COLOR),
    DETAILS(ShaderMaterial.DETAILS);

    internal val bit = 1 shl ordinal
}

class ShaderMaterial internal constructor(
    val base: TextureHandle,
    val normal: TextureHandle?,
    val specular: TextureHandle?,
    val format: PbrFormat,
    val diffuseTransmission: TextureHandle?,
    val transmission: TextureHandle?,
    val specularGlossiness: TextureHandle?,
    val emission: TextureHandle?,
    val baseColor: TextureHandle?,
    val details: TextureHandle?,
) {
    operator fun get(channel: ShaderChannel): TextureHandle? = when (channel) {
        ShaderChannel.DIFFUSE_TRANSMISSION -> diffuseTransmission
        ShaderChannel.TRANSMISSION -> transmission
        ShaderChannel.SPECULAR_GLOSSINESS -> specularGlossiness
        ShaderChannel.EMISSION -> emission
        ShaderChannel.BASE_COLOR -> baseColor
        ShaderChannel.DETAILS -> details
    }

    companion object {
        const val DIFFUSE_TRANSMISSION = "diffuseTransmissionMap"
        const val TRANSMISSION = "transmissionMap"
        const val SPECULAR_GLOSSINESS = "specularGlossinessMap"
        const val EMISSION = "emissiveColorMap"
        const val BASE_COLOR = "baseColorMap"
        const val DETAILS = "renderMeshDetails"
    }
}

object ShaderLoaders {
    const val ENTRYPOINT = "rendermesh:shader"

    private val iris = FabricLoader.getInstance().getModContainer("iris").orElse(null)?.metadata?.version
    internal val irisPbr = iris?.matches(1, 12, 3..5) == true
    internal val irisLayers = iris?.matches(1, 12, 5..5) == true
    internal val aetheriumPbr = FabricLoader.getInstance().getModContainer("aetherium").orElse(null)
        ?.metadata?.version?.matches(0, 1, 6..6) == true

    val available: List<ShaderLoader> by lazy {
        val fabric = FabricLoader.getInstance()
        buildList {
            if (fabric.isModLoaded("iris")) {
                add(optional("iris") { IrisLoader(irisPbr) })
            }
            fabric.getModContainer("aetherium").ifPresent { mod ->
                val version = mod.metadata.version
                if (aetheriumPbr) add(optional("aetherium") { AetheriumLoader() })
                else add(fallback("aetherium", version.friendlyString))
            }
            addAll(fabric.getEntrypoints(ENTRYPOINT, ShaderLoader::class.java))
        }
    }

    internal fun worldPass(loader: ShaderLoader): PackPipeline? = when (loader) {
        is IrisLoader -> loader.worldPass
        is AetheriumLoader -> loader.worldPass
        else -> null
    }

    val supportsWorldLighting get() = active?.let { worldPass(it) != null } ?: true

    internal val materialLoaders by lazy { available.filter { it.supportsPbr } }

    val active: ShaderLoader?
        get() {
            val loaders = available
            for (i in loaders.indices) if (loaders[i].active) return loaders[i]
            return null
        }

    private fun Version.matches(major: Int, minor: Int, patches: IntRange) =
        this is SemanticVersion && versionComponentCount == 3 && prereleaseKey.isEmpty &&
            getVersionComponent(0) == major && getVersionComponent(1) == minor && getVersionComponent(2) in patches

    private inline fun optional(id: String, create: () -> ShaderLoader): ShaderLoader {
        try {
            return create()
        } catch (failure: LinkageError) {
            return fallback(id, failure = failure)
        }
    }

    private fun fallback(id: String, version: String? = null, failure: Throwable? = null): ShaderLoader {
        val name = if (version == null) id else "$id $version"
        System.getLogger("rendermesh").log(System.Logger.Level.WARNING, "Using standard render types for $name", failure)
        return StandardShaderLoader(id) {
            when (id) {
                "iris" -> net.irisshaders.iris.api.v0.IrisApi.getInstance().isShaderPackInUse
                "aetherium" -> dev.spacebod.aetherium.shaders.engine.ShaderPackEngine.get().running()
                else -> false
            }
        }
    }
}

internal class StandardShaderLoader(override val id: String, private val inUse: () -> Boolean) : ShaderLoader {
    override val supportsPbr = false
    private var unavailable = false

    override val active: Boolean
        get() {
            if (unavailable) return false
            return try {
                inUse()
            } catch (_: LinkageError) {
                unavailable = true
                false
            }
        }
}
