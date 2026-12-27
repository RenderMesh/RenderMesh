package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.pipeline.BindGroupLayout
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.UniformType
import com.mojang.renderpearl.api.textures.AddressMode
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.ffm.SkyPlan
import io.github.micheanl.rendermesh.ffm.SkyPlan.Companion.HEIGHT
import io.github.micheanl.rendermesh.ffm.SkyPlan.Companion.LEVELS
import io.github.micheanl.rendermesh.ffm.SkyPlan.Companion.WIDTH
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Optional
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.MappableRingBuffer
import net.minecraft.resources.Identifier
import net.minecraft.world.level.MoonPhase

internal class WorldRadiance(resources: GpuResources, private val frame: WorldFrame) {
    private val device = RenderSystem.getDevice()
    private val sky = resources.track(MappableRingBuffer({ "World sky" }, UNIFORMS, 128))
    private val settings = resources.track(MappableRingBuffer({ "World lighting" }, UNIFORMS, 32))
    private val camera = resources.track(MappableRingBuffer({ "Previous camera" }, UNIFORMS, 80))
    private val skyMap = RadiancePyramid("World radiance", WIDTH, HEIGHT, resources, LEVELS)
    private val irradiance = WorldFrame.attachment("World irradiance", FORMAT, 32, 16, resources)
    private val brdf = EnvironmentFilter.lookup(device.createCommandEncoder(), resources)
    var reflections = false
        private set
    var blocks: WorldBlocks? = null
        private set

    private inline fun MappableRingBuffer.write(body: (ByteBuffer) -> Unit) {
        rotate()
        currentBuffer().map(false, true).use { body(it.data().order(ByteOrder.nativeOrder())) }
    }

    private var previousClouds: GpuTextureView? = null
    private var previousSun: GpuTextureView? = null
    private var previousMoon: GpuTextureView? = null

    fun prepare(plan: SkyPlan, volume: WorldBlocks?, clouds: GpuTextureView) {
        reflections = plan.reflections && frame.valid
        blocks = volume
        settings.write { plan.writeSettings(it) }
        if (reflections) camera.write { plan.writeCamera(it) }
        val textures = Minecraft.getInstance().textureManager
        val sun = textures.getTexture(SUN).textureView()
        val moon = textures.getTexture(MOONS[plan.phase]).textureView()
        if (!plan.updateSky && clouds === previousClouds && sun === previousSun && moon === previousMoon) return
        sky.write { plan.writeSky(it) }
        render(device.createCommandEncoder(), clouds, sun, moon)
        previousClouds = clouds
        previousSun = sun
        previousMoon = moon
    }

    private fun render(encoder: CommandEncoder, clouds: GpuTextureView, sun: GpuTextureView, moon: GpuTextureView) {
        encoder.createRenderPass({ "World environment" }, WorldFrame.hdr, skyMap.target, Optional.empty()).use { pass ->
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
            pass.setUniform("WorldSky", sky.currentBuffer().slice())
            val repeat = RenderSystem.getSamplerCache().getSampler(
                AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.LINEAR, FilterMode.LINEAR, false)
            pass.setUniform("Clouds", clouds, repeat)
            val celestial = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
            pass.setUniform("SunSprite", sun, celestial)
            pass.setUniform("MoonSprite", moon, celestial)
            pass.draw(3, 1, 0, 0)
        }
        skyMap.filter(encoder)
        EnvironmentFilter.integrateSky(encoder, skyMap.view, irradiance)
    }

    fun bind(pass: RenderPass) {
        val sampler = EnvironmentFilter.sampler()
        pass.setUniform("Environment", settings.currentBuffer().slice())
        pass.setUniform("RadianceMap", skyMap.view, sampler)
        pass.setUniform("IrradianceMap", irradiance, sampler)
        pass.setUniform("BrdfLookup", brdf, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR))
        blocks?.bind(pass, true)
        if (reflections) {
            frame.bind(pass, FilterMode.LINEAR)
            pass.setUniform("ReflectionCamera", camera.currentBuffer().slice())
        }
    }

    companion object {
        private const val UNIFORMS = GpuBuffer.USAGE_UNIFORM or GpuBuffer.USAGE_MAP_WRITE
        private val FORMAT = GpuFormat.RGBA16_FLOAT
        val CLOUDS: Identifier = Identifier.withDefaultNamespace("textures/environment/clouds.png")
        private val SUN: Identifier = Identifier.withDefaultNamespace("textures/environment/celestial/sun.png")
        private val MOONS = MoonPhase.entries.sortedBy { it.index() }.map {
            Identifier.withDefaultNamespace("textures/environment/celestial/moon/${it.serializedName}.png")
        }
        private val pipeline = RenderPipeline.builder().apply {
            withLocation(ShaderAssets.id("world/sky"))
            withVertexShader(ShaderAssets.id("core/fullscreen"))
            withFragmentShader(ShaderAssets.id("core/world_environment"))
            withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            withCull(false)
            withColorTargetState(ColorTargetState.DEFAULT)
            withBindGroupLayout(BindGroupLayout.builder().apply {
                withUniform("WorldSky", UniformType.UNIFORM_BUFFER)
                withUniform("Clouds", UniformType.COMBINED_IMAGE_SAMPLER)
                withUniform("SunSprite", UniformType.COMBINED_IMAGE_SAMPLER)
                withUniform("MoonSprite", UniformType.COMBINED_IMAGE_SAMPLER)
            }.build())
        }.build()
    }
}
