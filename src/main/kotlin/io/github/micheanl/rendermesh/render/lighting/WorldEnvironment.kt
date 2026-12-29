package io.github.micheanl.rendermesh.render.lighting

import io.github.micheanl.rendermesh.compat.AetheriumShadows
import io.github.micheanl.rendermesh.compat.IrisShadows
import io.github.micheanl.rendermesh.render.pipeline.SceneTarget
import com.mojang.blaze3d.systems.RenderSystem
import io.github.micheanl.rendermesh.camera.renderProjection
import io.github.micheanl.rendermesh.ffm.SkyPlan
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.scene.ModelBatch
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext
import net.minecraft.client.CloudStatus
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.state.OptionsRenderState
import net.minecraft.client.renderer.state.level.LevelRenderState
import net.minecraft.world.attribute.EnvironmentAttributes
import net.minecraft.world.level.MoonPhase
import net.minecraft.world.level.dimension.DimensionType
import net.minecraft.world.level.material.FogType
import org.joml.Vector3f

internal class WorldEnvironment(
    private val settings: WorldLighting, private val depth: DepthPass,
) : AutoCloseable {
    private val resources = GpuResources()
    private val frame = WorldFrame(depth)
    private val effects = WorldEffects(frame)
    private val emitters = WorldEmitters(depth)
    private var volume: WorldBlocks? = null
    val blocks get() = volume?.takeIf { it.active }
    private var prepared = false
    val active get() = plan != null || volume != null || level != null
    var plan: SkyPlan? = null
        private set
    var map: WorldRadiance? = null
        private set
    private var level: ClientLevel? = null
    private var reset = true
    private val fogColor = Vector3f()
    private var fogRange = -1f
    private var thunder = 0f

    fun extract(context: LevelExtractionContext) {
        IrisShadows.beginFrame()
        AetheriumShadows.beginFrame()
        if (level !== context.level()) {
            level = context.level()
            reset = true
        }
        val state = context.levelState()
        if (settings.shadows || settings.reflections) {
            val cache = volume ?: WorldBlocks().also { volume = it }
            cache.extract(context.level(), context.camera().blockPosition())
        }
        fogRange = -1f
        if (state.skyRenderState.skybox != DimensionType.Skybox.OVERWORLD) return
        val camera = context.camera()
        val type = camera.fogType
        if (type != FogType.ATMOSPHERIC && type != FogType.NONE) return
        val probe = camera.attributeProbe()
        val tick = state.worldPartialTicks
        fogColor.set(probe.getValue(EnvironmentAttributes.FOG_COLOR, tick))
        fogRange = probe.getValue(EnvironmentAttributes.SKY_FOG_END_DISTANCE, tick)
        thunder = context.level().getThunderLevel(tick)
    }

    fun prepare(level: LevelRenderState, options: OptionsRenderState, visible: Boolean, sunPath: Float) {
        prepared = false
        if (!settings.shadows && !settings.reflections) {
            volume?.close()
            volume = null
        }
        val camera = level.cameraRenderState
        blocks?.prepare(camera, settings)
        val next = plan ?: resources.track(SkyPlan()).also { plan = it }
        val sky = level.skyRenderState
        val day = sky.skybox == DimensionType.Skybox.OVERWORLD
        val eye = camera.pos
        val fog = camera.fogData.color
        val clouds = Minecraft.getInstance().textureManager.getTexture(WorldRadiance.CLOUDS).textureView()
        var flags = 0
        if (day) flags = flags or SkyPlan.OVERWORLD
        if (visible) flags = flags or SkyPlan.VISIBLE
        if (options.cloudStatus != CloudStatus.OFF) flags = flags or SkyPlan.CLOUDS
        if (settings.shadows) flags = flags or SkyPlan.SHADOWS
        if (settings.reflections) flags = flags or SkyPlan.REFLECTIONS
        if (reset || level.shouldResetSkyRenderer) flags = flags or SkyPlan.RESET
        if (settings.illuminateWorld) flags = flags or SkyPlan.ILLUMINATE
        if (depth.hasEmitters) flags = flags or SkyPlan.EMITTERS
        val input = next.begin()
        input.putDouble(eye.x).putDouble(eye.y).putDouble(eye.z).putLong(level.gameTime)
            .putFloat(level.worldPartialTicks).putFloat(sky.sunAngle).putFloat(sky.moonAngle).putFloat(sky.rainBrightness)
            .putFloat(settings.sunlight).putFloat(settings.moonlight).putFloat(settings.shadowRadius).putFloat(settings.indirect)
        if (day) {
            val tint = sky.sunriseAndSunsetColor
            val color = sky.skyColor
            input.putFloat(tint.x()).putFloat(tint.y()).putFloat(tint.z()).putFloat(tint.w())
                .putFloat(color.x()).putFloat(color.y()).putFloat(color.z()).putFloat(thunder)
        } else repeat(4) { input.putLong(0L) }
        input.putFloat(fogColor.x).putFloat(fogColor.y).putFloat(fogColor.z).putFloat(fogRange)
            .putFloat(fog.x).putFloat(fog.y).putFloat(fog.z).putFloat(options.renderDistance.toFloat())
            .putFloat(level.cloudHeight).putFloat(options.cloudRange.toFloat()).putInt(level.cloudColor).putInt(flags)
            .putInt(if (day) sky.moonPhase.index() else 0).putInt(MoonPhase.COUNT).putInt(sky.skybox.ordinal).putInt(SkyPlan.LEVELS)
            .putInt(clouds.getWidth(0)).putInt(clouds.getHeight(0)).putInt(SkyPlan.WIDTH).putInt(SkyPlan.HEIGHT)
            .putFloat(settings.emission).putFloat(settings.bloom).putFloat(Math.toRadians(sunPath.toDouble()).toFloat())
        next.prepare()
        if (visible) {
            val current = map ?: resources.allocate { WorldRadiance(resources, frame) }.also { map = it }
            current.prepare(next, blocks, clouds)
        }
        reset = false
        prepared = true
    }

    fun capture(level: LevelRenderState, target: SceneTarget, lights: GpuSceneLights) {
        if (!prepared) return
        prepared = false
        val pass = checkNotNull(plan)
        val direct = lights.takeIf { pass.direct && it.affectsWorld }
        val device = RenderSystem.getDevice()
        val encoder = device.createCommandEncoder()
        val sources = emitters.takeIf { pass.bounce && it.prepare(encoder) }
        val camera = level.cameraRenderState
        val color = target.color
        val field = blocks?.takeIf { settings.shadows }
        val stable = sources?.stable == true && field?.changed != true
        val capture = pass.capture(
            camera.renderProjection, camera.viewRotationMatrix, color.getWidth(0), color.getHeight(0),
            device.deviceInfo.isZZeroToOne, settings, direct != null, sources != null, stable, sources?.shared == true, field != null,
        )
        if (!capture) return
        frame.capture(encoder, target, pass)
        if (pass.composite) effects.draw(encoder, target, direct, sources, pass, field)
    }

    fun release(batch: ModelBatch) = emitters.release(batch)

    override fun close() {
        prepared = false
        plan = null
        level = null
        reset = true
        map = null
        volume.use { emitters.use { frame.use { resources.close() } } }
        volume = null
    }
}
