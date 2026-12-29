package io.github.micheanl.rendermesh.compat

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.FilterMode
import io.github.micheanl.rendermesh.mixins.shader.EntityPipelineAccess
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import net.irisshaders.iris.Iris
import net.irisshaders.iris.api.v0.IrisApi
import net.irisshaders.iris.gl.sampler.GlSampler
import net.irisshaders.iris.gl.sampler.SamplerHolder
import net.irisshaders.iris.pbr.TextureTracker
import net.irisshaders.iris.pbr.loader.PBRTextureLoaderRegistry
import net.irisshaders.iris.pbr.texture.PBRTextureManager
import net.irisshaders.iris.pipeline.IrisPipelines
import net.irisshaders.iris.pipeline.IrisRenderingPipeline
import net.irisshaders.iris.pipeline.transform.PatchShaderType
import net.irisshaders.iris.shadows.ShadowRenderer
import net.irisshaders.iris.targets.WorldRenderTargets
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.texture.TextureHandle

internal class IrisLoader(private val known: Boolean) : ShaderLoader {
    private val api = IrisApi.getInstance()
    override val id = "iris"
    override val active get() = api.isShaderPackInUse
    val worldPass: PackPipeline?
        get() = if (known && reverseZ) (Iris.getPipelineManager().pipelineNullable as? PackPipeline)
            ?.takeIf { it.meshEncoding() != null } else null
    override val shadowResolution get() = if (known) ShadowRenderer.RESOLUTION else 0
    override val shadowPass get() = known && api.isRenderingShadowPass
    override val reverseZ get() = !known || api.isReverseZDuringShaders
    override val supportsPbr get() = known

    init {
        if (known) {
            PBRTextureLoaderRegistry.INSTANCE.register(ShaderMaterial::class.java) { material, _, sink ->
                material.normal?.let(sink::acceptNormalTexture)
                material.specular?.let(sink::acceptSpecularTexture)
            }
            api.registerShadowRenderCallback { view, projection, x, y, z, _ ->
                IrisShadows.capture(view, projection, x, y, z)
            }
        }
    }

    override fun registerMaterial(material: ShaderMaterial): AutoCloseable? {
        if (!known) return null
        val texture = material.base.textureView().texture()
        TextureTracker.INSTANCE.trackTexture(texture, material)
        return AutoCloseable {
            val tracker = TextureTracker.INSTANCE
            if (tracker.getTexture(texture) === material) {
                PBRTextureManager.INSTANCE.onDeleteTexture(texture)
                tracker.onDeleteTexture(texture)
            }
        }
    }

    companion object {
        private const val VIEW = "iris_transforms.ModelViewMat"
        private const val MAIN = "void main() {"
        private const val POSITION = "in vec3 iris_Position;"
        private val reserved = listOf(
            "skinEntity", "instanceRow", "entityPosition", "entityNormal", "entityTangent", "entityAddress",
            "entityUv0", "entityMidUv", "entityTint", "readDeformedVertex", InstanceBinding.SURFACE_SAMPLER,
            "entityJoints", "entityPoint", "entityUv", "entityBasis",
        )
        private val simple by lazy { ShaderAssets.source("include/instance_view.glsl") }
        private val transforms by lazy { ShaderAssets.source("include/entity_instances.glsl") }

        fun supportsLayers(type: RenderType, shadow: Boolean): Boolean {
            val pipeline = Iris.getPipelineManager().pipelineNullable as? IrisRenderingPipeline ?: return false
            val phase = if (shadow) WorldRenderTargets.Phase.SHADOW else WorldRenderTargets.Phase.OPAQUE
            val source = (type as? EntityPipelineAccess)?.renderPipeline() ?: return false
            val key = IrisPipelines.getPipeline(pipeline, source, phase) ?: return false
            val shader = pipeline.shaderMap.getShader(key) as? IrisVariants ?: return false
            return shader.layerShader()?.isClosed == false
        }

        @JvmStatic
        fun layerSources(sources: Map<*, String>): Map<*, String>? {
            if (!ShaderLoaders.irisLayers || sources.size != 2) return null
            val vertex = sources[PatchShaderType.VERTEX] ?: return null
            val fragment = sources[PatchShaderType.FRAGMENT] ?: return null
            val (v, f) = LayerShader.patch(vertex, fragment) ?: return null
            return mapOf(PatchShaderType.VERTEX to v, PatchShaderType.FRAGMENT to f)
        }

        @JvmStatic
        fun instanceSources(name: String, sources: Map<*, String>, posed: Boolean): Map<*, String> {
            if (!ShaderLoaders.irisPbr || sources.size != 2) return sources
            if (!name.startsWith("entities_solid") && !name.startsWith("entities_cutout") &&
                !name.startsWith("shadow_entities_")) return sources
            val vertex = sources[PatchShaderType.VERTEX] ?: return sources
            val fragment = sources[PatchShaderType.FRAGMENT] ?: return sources
            if (VIEW !in vertex || VIEW in fragment || POSITION !in vertex || MAIN !in vertex ||
                "gl_Instance" in vertex || InstanceBinding.SAMPLER in vertex || InstanceBinding.SAMPLER in fragment ||
                "entityInstanceView" in vertex || "readInstanceView" in vertex) return sources
            if (reserved.any { it in vertex } || InstanceBinding.POSE_SAMPLER in vertex ||
                InstanceBinding.POSE_SAMPLER in fragment) return sources
            var patched = vertex.replace(VIEW, "entityInstanceView")
            if (!posed) {
                patched = patched.replaceFirst(POSITION, simple + POSITION)
                    .replaceFirst(MAIN, "$MAIN\n    entityInstanceView = readInstanceView($VIEW);")
                return mapOf(PatchShaderType.VERTEX to patched, PatchShaderType.FRAGMENT to fragment)
            }
            val midType = if ("in vec2 mc_midTexCoord;" in vertex) "vec2" else "vec4"
            val inputs = buildString {
                fun attribute(type: String, input: String, local: String) {
                    val declaration = "in $type $input;"
                    if (declaration !in vertex) {
                        appendLine("    $local = $type(0.0);")
                        return
                    }
                    patched = patched.replace(Regex("\\b$input\\b"), local)
                        .replaceFirst("in $type $local;", declaration)
                    appendLine("    $local = $input;")
                }
                attribute("vec3", "iris_Position", "entityPosition")
                attribute("vec3", "iris_Normal", "entityNormal")
                attribute("vec4", "at_tangent", "entityTangent")
                attribute("vec2", "iris_UV0", "entityUv0")
                attribute(midType, "mc_midTexCoord", "entityMidUv")
                attribute("vec4", "iris_Color", "entityTint")
            }
            val functions = transforms.replace("vec4 entityMidUv;", "$midType entityMidUv;")
            patched = patched.replaceFirst(POSITION, functions + POSITION)
                .replaceFirst(MAIN, "$MAIN\n${inputs}    entityInstanceView = readInstanceView($VIEW);")
            return mapOf(PatchShaderType.VERTEX to patched, PatchShaderType.FRAGMENT to fragment)
        }

        @JvmStatic
        fun bindChannels(target: Any) {
            if (!ShaderLoaders.irisPbr || target !is SamplerHolder) return
            val layers = "renderMeshLayers"
            if (LayerBinding.SOURCES.isBound && target.hasSampler(layers)) {
                val binding = SamplerHolder.TextureBinding(
                    layers, { LayerBinding.view() }, { GlSampler.NEAREST }, { LayerBinding.sampler() },
                )
                target.addDrawTextureSampler(binding, false, layers)
            }
            val posed = target.hasSampler(InstanceBinding.POSE_SAMPLER)
            val instances = if (posed) InstanceBinding.POSE_SAMPLER else InstanceBinding.SAMPLER
            if (target.hasSampler(instances)) {
                val binding = SamplerHolder.TextureBinding(
                    instances, { InstanceBinding.view(posed) ?: PBRTextureManager.INSTANCE.defaultHolder.specularTexture().textureView() },
                    { GlSampler.NEAREST }, { RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST) },
                )
                target.addDrawTextureSampler(binding, false, instances)
            }
            val surface = InstanceBinding.SURFACE_SAMPLER
            if (target.hasSampler(surface)) {
                val binding = SamplerHolder.TextureBinding(
                    surface, { InstanceBinding.vertices() ?: PBRTextureManager.INSTANCE.defaultHolder.specularTexture().textureView() },
                    { GlSampler.NEAREST }, { RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST) },
                )
                target.addDrawTextureSampler(binding, false, surface)
            }
            for (channel in ShaderChannel.entries) {
                val name = channel.uniform
                if (!target.hasSampler(name)) continue
                val binding = SamplerHolder.TextureBinding(
                    name, { texture(channel).textureView() }, { GlSampler.MIPPED_LINEAR }, { texture(channel).sampler() },
                )
                target.addDrawTextureSampler(binding, false, name)
            }
        }

        private fun texture(channel: ShaderChannel): TextureHandle {
            val tracker = TextureTracker.INSTANCE
            val material = tracker.boundTexture?.let(tracker::getTexture) as? ShaderMaterial
            return material?.get(channel) ?: PBRTextureManager.INSTANCE.defaultHolder.specularTexture()
        }
    }
}
