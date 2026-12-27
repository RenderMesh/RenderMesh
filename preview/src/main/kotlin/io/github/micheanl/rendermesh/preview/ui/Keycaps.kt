package io.github.micheanl.rendermesh.preview.ui

import kotlinx.serialization.json.Json
import top.fifthlight.combine.core.data.Identifier
import top.fifthlight.combine.core.paint.Texture
import top.fifthlight.combine.core.paint.TextureFactory
import top.fifthlight.data.IntOffset
import top.fifthlight.data.IntPadding
import top.fifthlight.data.IntRect
import top.fifthlight.data.IntSize

internal class Keycap(val name: String, val width: Int) {
    val sprite = "keycaps/" + name.replace('.', '/')
    val image by lazy {
        val id = Identifier.of("rendermesh_preview", sprite)
        TextureFactory.createSprite(Texture.SpriteTextureData.Native(id, IntSize(width, HEIGHT)), IntPadding.ZERO)
    }

    companion object {
        const val HEIGHT = 14
        val all = checkNotNull(Keycap::class.java.getResourceAsStream("/assets/rendermesh_preview/controls/keycaps.json"))
            .bufferedReader().use { Json.decodeFromString<Map<String, Int>>(it.readText()) }
            .mapValues { (name, width) -> Keycap(name, width) }
    }
}

internal class KeyChord private constructor(val keys: List<Keycap>) {
    val width = keys.sumOf { it.width } + GAP * (keys.size - 1)

    fun widthIn(view: Viewport) = view.span(width * scale(view))

    private fun scale(view: Viewport) = minOf(
        view.guiUnit, (view.density * 26 / Keycap.HEIGHT).toInt(),
    ).coerceAtLeast(1)

    inline fun place(view: Viewport, box: Box, draw: (Keycap, Box) -> Unit): Boolean {
        val left = view.pixel(box.x)
        val top = view.pixel(box.y)
        val w = view.pixel(box.right) - left
        val h = view.pixel(box.bottom) - top
        val step = minOf(scale(view), w / width, h / Keycap.HEIGHT)
        if (step < 1) return false
        val height = Keycap.HEIGHT * step
        var x = left + (w - width * step) / 2
        val y = top + (h - height) / 2
        for (key in keys) {
            draw(key, Box(x, y, key.width * step, height))
            x += (key.width + GAP) * step
        }
        return true
    }

    companion object {
        private const val GAP = 2
        private val modifiers = setOf("ctrl", "alt", "shift", "super", "meta")
        private val aliases = mapOf(
            "control" to "ctrl", "esc" to "escape", "return" to "enter", "ins" to "insert", "del" to "delete",
            "left.super" to "left.win", "right.super" to "right.win", "left.meta" to "left.win", "right.meta" to "right.win",
            "↵" to "enter", "⏎" to "enter", "↹" to "tab", "␣" to "space", "↑" to "up", "↓" to "down",
            "←" to "left", "→" to "right", "-" to "minus", "−" to "minus", "=" to "equal", "." to "period",
            "," to "comma", "/" to "slash", "\\" to "backslash", "[" to "left.bracket", "]" to "right.bracket",
            ";" to "semicolon", "'" to "apostrophe", "`" to "grave.accent",
        )
        private val cache = HashMap<String, KeyChord?>()

        fun parse(text: String): KeyChord? {
            if (text.length !in 1..96) return null
            if (text in cache) return cache[text]
            if (cache.size >= 128) cache.clear()
            return resolve(text.trim().lowercase()).also { cache[text] = it }
        }

        private fun resolve(text: String): KeyChord? {
            val chord = if (text == "+" || text.endsWith("++")) text.dropLast(1) + "plus" else text
            val parts = chord.split('+', limit = 7)
            val keys = ArrayList<Keycap>(parts.size)
            for ((index, part) in parts.withIndex()) {
                val raw = part.trim().removePrefix("key.keyboard.")
                val key = Keycap.all[aliases[raw] ?: raw] ?: return null
                if (key in keys || index != parts.lastIndex && key.name !in modifiers) return null
                keys.add(key)
            }
            return KeyChord(keys)
        }
    }
}

internal fun EditorCanvas.keycaps(chord: KeyChord, box: Box): Boolean {
    val canvas = combine ?: return false
    val pose = g?.pose() ?: return false
    if (!visible(box)) return false
    pose.pushMatrix()
    try {
        pose.scale((1.0 / view.density).toFloat())
        return chord.place(view, box) { key, pixels ->
            key.image.draw(canvas, IntRect(IntOffset(pixels.x, pixels.y), IntSize(pixels.w, pixels.h)))
        }
    } finally {
        pose.popMatrix()
    }
}
