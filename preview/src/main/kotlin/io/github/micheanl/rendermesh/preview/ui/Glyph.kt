package io.github.micheanl.rendermesh.preview.ui

import top.fifthlight.combine.core.data.Identifier
import top.fifthlight.combine.core.paint.Canvas
import top.fifthlight.combine.core.paint.Color
import top.fifthlight.combine.core.paint.Drawable
import top.fifthlight.combine.core.paint.Texture
import top.fifthlight.combine.core.paint.TextureFactory
import top.fifthlight.data.IntOffset
import top.fifthlight.data.IntPadding
import top.fifthlight.data.IntRect
import top.fifthlight.data.IntSize

internal enum class Glyph(folder: String? = "common", val size: Int = 14) {
    PROJECT("project", 16),
    UNDO("project"),
    REDO("project"),
    NEW_FILE("project"),
    SAVE_AS("project"),
    RECOVER("project"),
    REPLAY("project"),
    IMPORT_MODEL("project"),
    SAVE("project"),
    FOLDER("project", 16),
    UP("project"),
    REFRESH("project"),
    ORBIT("view"),
    PAN("view"),
    ZOOM("view"),
    FRONT("view"),
    SIDE("view"),
    TOP("view"),
    ORTHO("view"),
    PERSPECTIVE("view"),
    FREE("view"),
    BOOKMARK("view"),
    LOCAL("view"),
    MOVE("view"),
    ROTATE("view"),
    SCALE("view"),
    CAMERA("view", 16),
    FOCUS("view"),
    GROUND("view"),
    HIERARCHY("view"),
    INSPECTOR("view"),
    PALETTE("view", 16),
    GROUP("object"),
    UNGROUP("object"),
    COPY("object"),
    PASTE("object"),
    RENAME("object"),
    LOCATE("object"),
    MODEL("object"),
    WORLD("object", 16),
    BLOCK(null, 16),
    ITEM(null, 16),
    DUPLICATE("object"),
    DELETE("object"),
    VISIBILITY("object"),
    HIDDEN("object"),
    PLAY("playback"),
    PAUSE("playback"),
    STOP("playback"),
    FIRST("playback"),
    LAST("playback"),
    PREVIOUS("playback"),
    NEXT("playback"),
    KEYBOARD, OVERLAYS, DEBUG, SCRIPT, MACRO, SORT, ADD, REMOVE, MENU, DONE, SEARCH, CLEAR, MORE, COLLAPSE, RESET, BACK, HISTORY,
    RENDER(size = 16), PHYSICS(size = 16), CONFIRM, SETTINGS;

    val colored get() = when (this) {
        WORLD, CAMERA, PROJECT, FOLDER, PALETTE, PHYSICS, RENDER -> true
        else -> false
    }

    fun tint(ink: Int) = when {
        !colored -> ink
        ink == theme.disabled -> theme.disabledIcon
        else -> -1
    }

    val sprite = folder?.let { "$it/" + name.lowercase() }
    val image by lazy {
        val id = Identifier.of("rendermesh_preview", requireNotNull(sprite))
        TextureFactory.createSprite(Texture.SpriteTextureData.Native(id, IntSize(size, size)), IntPadding.ZERO)
    }

    fun buttonTone(embedded: Boolean = false) = when (this) {
        CLEAR -> if (embedded) ButtonTone.NORMAL else ButtonTone.DANGER
        DELETE, STOP -> ButtonTone.DANGER
        DONE, CONFIRM, PLAY -> ButtonTone.POSITIVE
        else -> ButtonTone.NORMAL
    }
}

internal fun Drawable.tinted(color: Int) = object : Drawable by this {
    override fun draw(canvas: Canvas, dstRect: IntRect, tint: Color) {
        this@tinted.draw(canvas, dstRect, Color(color))
    }
}

internal fun EditorCanvas.drawable(image: Drawable, box: Box) {
    val canvas = combine ?: return
    if (visible(box)) image.draw(canvas, IntRect(IntOffset(box.x, box.y), IntSize(box.w, box.h)))
}

internal fun EditorCanvas.glyph(icon: Glyph, box: Box, tint: Int = theme.text) {
    if (icon.sprite == null) return vanillaIcon(icon, box)
    val canvas = combine ?: return
    val pose = g?.pose() ?: return
    if (!visible(box)) return
    val pixels = view.spriteBox(box, icon.size)
    if (pixels.empty) return
    val color = icon.tint(tint)
    pose.pushMatrix()
    try {
        pose.scale((1.0 / view.density).toFloat())
        icon.image.draw(canvas, IntRect(IntOffset(pixels.x, pixels.y), IntSize(pixels.w, pixels.h)), Color(color))
    } finally {
        pose.popMatrix()
    }
}

internal fun EditorCanvas.iconButton(
    id: String, slot: Box, icon: Glyph, hint: String, enabled: Boolean = true, selected: Boolean = false,
    flat: Boolean = false, shortcut: String = "", click: () -> Unit,
) {
    val box = slot.centeredSquare(slot.h)
    val over = hit(id, box, hint, enabled, tip = true, shortcut = shortcut, click = click)
    if (combine == null || !visible(box)) return
    val active = over || interactive && state.focus == id
    if (flat && !selected && !active) {
        glyph(icon, box, if (enabled) theme.text else theme.disabled)
        return
    }
    val ink = buttonFace(id, box, over, enabled, selected, icon = true, tone = icon.buttonTone(embedded = flat))
    glyph(icon, box.inset(2), ink)
}
