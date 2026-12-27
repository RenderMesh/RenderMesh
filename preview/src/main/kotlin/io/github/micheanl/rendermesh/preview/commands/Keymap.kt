package io.github.micheanl.rendermesh.preview.commands

import com.mojang.blaze3d.platform.InputConstants
import io.github.micheanl.rendermesh.preview.ui.tr
import kotlinx.serialization.json.Json
import net.minecraft.client.input.KeyEvent

internal enum class Command {
    SAVE, SAVE_COPY, OPEN, SETTINGS, UNDO, REDO, COPY, CUT, PASTE, DUPLICATE, FIND, SELECT_ALL, GROUP,
    NEXT_VIEW, PREVIOUS_VIEW, MAXIMIZE, RENAME, REFRESH, ADD, DELETE, MOVE, ROTATE, SCALE,
    GRAB, TURN, RESIZE, INSPECT, HISTORY, PANELS, IMPORT_MODEL, FOCUS;

    val id get() = name.lowercase()
    val label get() = tr("command.$id")
}

internal object Keymap {
    private val defaults = checkNotNull(Keymap::class.java.getResourceAsStream("/assets/rendermesh_preview/controls/keybindings.json"))
        .bufferedReader().use { Json.decodeFromString<Map<String, List<String>>>(it.readText()) }

    fun chord(event: KeyEvent) = buildString {
        if (event.hasControlDown()) append("ctrl+")
        if (event.hasAltDown()) append("alt+")
        if (event.hasShiftDown()) append("shift+")
        append(InputConstants.getKey(event).name.removePrefix("key.keyboard."))
    }

    fun lookup(
        chord: String, bindings: Map<String, String>, flightKey: Boolean = false,
    ): Command? {
        if (bindings.isNotEmpty()) Command.entries.firstOrNull { bindings[it.id] == chord }?.let { return it }
        if (flightKey) return null
        return Command.entries.firstOrNull { it.id !in bindings && chord in defaults.getValue(it.id) }
    }

    fun label(command: Command, bindings: Map<String, String>): String {
        val key = bindings[command.id] ?: defaults.getValue(command.id).firstOrNull { lookup(it, bindings) == command }
        return key.orEmpty().uppercase()
    }

    fun assign(command: Command, chord: String, overrides: Map<String, String>): Map<String, String>? {
        val conflict = lookup(chord, overrides)
        return if (conflict != null && conflict != command) null else overrides + (command.id to chord)
    }
}
