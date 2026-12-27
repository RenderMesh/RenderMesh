package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.preview.viewport.SavedView
import io.github.micheanl.rendermesh.scene.DrawMode
import kotlinx.serialization.Serializable

@Serializable
internal data class LightingOptions(
    val environment: String = WORLD,
    val rotation: Int = 0,
    val brightness: Int = 100,
    val reflections: Boolean = true,
    val shadows: Boolean = true,
    val surfaces: Boolean = true,
    val sunlight: Int = 100,
    val moonlight: Int = 100,
    val emission: Int = 100,
    val bloom: Int = 22,
) {
    fun validate() {
        require(environment.isNotBlank() && environment.length <= 256)
        require(rotation in 0..359 && brightness in 0..400 && sunlight in 0..400 && moonlight in 0..400)
        require(emission in 0..400 && bloom in 0..150)
    }

    companion object {
        const val WORLD = "world"
        const val DISABLED = "off"
    }
}

internal data class EditorPreferences(
    val local: Boolean = false, val overlays: Boolean = true, val handles: Boolean = true, val byName: Boolean = false,
    val previewSize: Int = 64,
)

@Serializable
internal data class EditorSettings(
    val mode: DrawMode = DrawMode.AUTO,
    val format: PbrFormat? = PbrFormat.LAB_PBR,
    val bright: Boolean = false,
    val lighting: LightingOptions = LightingOptions(),
    val pixelError: Float = 0.5f,
    val bindings: Map<String, String> = emptyMap(),
    val macros: Map<String, List<String>> = emptyMap(),
    val bookmarks: Map<String, SavedView> = emptyMap(),
) {
    val rendering get() = RenderOptions(mode, format, bright, lighting, pixelError)

    fun validate() {
        require(mode in DrawMode.entries)
        require(macros.all { (key, script) -> key.length in 1..64 && script.size in 1..256 && script.all { it.length <= 16384 } })
        require(bookmarks.all { (key, view) -> key.length in 1..64 && view.valid() })
        lighting.validate()
        require(pixelError.isFinite() && pixelError in 0f..8f)
    }
}

internal data class RenderOptions(
    val mode: DrawMode,
    val format: PbrFormat?,
    val bright: Boolean,
    val lighting: LightingOptions,
    val pixelError: Float,
) {
    fun applyTo(current: EditorSettings) = current.copy(
        mode = mode, format = format, bright = bright, lighting = lighting, pixelError = pixelError,
    )
}
