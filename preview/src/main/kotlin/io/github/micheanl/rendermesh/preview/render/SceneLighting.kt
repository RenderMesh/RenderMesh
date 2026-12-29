package io.github.micheanl.rendermesh.preview.render

import io.github.micheanl.rendermesh.bootstrap.ClientEntrypoint
import io.github.micheanl.rendermesh.compat.ShaderLoaders
import io.github.micheanl.rendermesh.preview.editor.EditorSession
import io.github.micheanl.rendermesh.preview.scene.LightingOptions
import io.github.micheanl.rendermesh.preview.ui.tr
import io.github.micheanl.rendermesh.render.lighting.EnvironmentMap
import io.github.micheanl.rendermesh.scene.environmentMap
import java.nio.file.Files
import java.nio.file.Path

internal class SceneLighting(private val world: EditorSession) : AutoCloseable {
    private val scene = ClientEntrypoint.scene
    private val native = scene.worldLighting
    private val previous = scene.environment
    private val restore: () -> Unit = with(native) {
        val enabledBefore = enabled
        val indirectBefore = indirect
        val reflectionsBefore = reflections
        val shadowsBefore = shadows
        val illuminateBefore = illuminateWorld
        val sunlightBefore = sunlight
        val moonlightBefore = moonlight
        val emissionBefore = emission
        val bloomBefore = bloom
        return@with {
            enabled = enabledBefore
            indirect = indirectBefore
            reflections = reflectionsBefore
            shadows = shadowsBefore
            illuminateWorld = illuminateBefore
            sunlight = sunlightBefore
            moonlight = moonlightBefore
            emission = emissionBefore
            bloom = bloomBefore
        }
    }
    private val folder = world.library.root.resolveSibling("environments")
    private val maps = if (Files.isDirectory(folder)) Files.list(folder).use { stream ->
        stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".hdr", ignoreCase = true) }
            .sorted().toList().associateBy { it.fileName.toString() }
    } else emptyMap()
    val choices = listOf(LightingOptions.WORLD) + maps.keys + LightingOptions.DISABLED
    private var current: EnvironmentMap? = null
    private var loaded: Path? = null
    private var applied: LightingOptions? = null
    val options get() = world.settings.lighting
    val followsWorld get() = options.environment == LightingOptions.WORLD || options.environment !in choices
    val label get() = labelFor(options.environment)
    fun labelFor(name: String) = when (name) {
        LightingOptions.WORLD -> tr("previewlighting.world")
        LightingOptions.DISABLED -> tr("inspector.off")
        "studio_small_08.hdr" -> tr("previewlighting.studio")
        "kloofendal_48d_partly_cloudy_puresky.hdr" -> tr("previewlighting.outdoor")
        else -> if (name in maps) name.substringBeforeLast('.') else tr("previewlighting.world")
    }

    fun configure(next: LightingOptions) {
        world.configure(world.settings.copy(lighting = next))
    }

    fun update(visible: Boolean) {
        val config = if (visible && ShaderLoaders.supportsWorldLighting) options else null
        if (applied === config) return
        if (applied != null) restore()
        applied = config
        if (config == null) {
            release()
            return
        }
        native.enabled = followsWorld
        val power = config.brightness * 0.01f
        if (native.enabled) {
            native.indirect = power
            native.reflections = config.reflections
            native.shadows = config.shadows
            native.illuminateWorld = config.surfaces
            native.sunlight = config.sunlight * 0.01f
            native.moonlight = config.moonlight * 0.01f
            native.emission = config.emission * 0.01f
            native.bloom = config.bloom * 0.01f
        }
        val file = maps[config.environment]
        if (file == null) {
            release()
            return
        }
        val rotation = Math.toRadians(config.rotation.toDouble()).toFloat()
        if (loaded == file) {
            current?.intensity = power
            current?.rotationRadians = rotation
            return
        }
        try {
            val light = environmentMap(file) {
                intensity = power
                rotationRadians = rotation
                directLight = 0.2f
            }
            scene.environment = light
            val old = current
            loaded = file
            current = light
            old?.close()
        } catch (ex: Exception) {
            world.resetEnvironment()
            release()
            world.problem(tr("previewlighting.environment_load_failed"), ex)
        }
    }

    override fun close() {
        if (applied != null) restore()
        applied = null
        release()
    }

    private fun release() {
        val owned = current ?: return
        if (scene.environment === owned) scene.environment = previous?.takeUnless { it.isClosed }
        current = null
        loaded = null
        owned.close()
    }
}
