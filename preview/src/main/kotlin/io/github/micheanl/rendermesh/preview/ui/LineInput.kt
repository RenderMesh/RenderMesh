package io.github.micheanl.rendermesh.preview.ui

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.PreeditEvent
import net.minecraft.network.chat.Component

internal class LineInput(font: Font, text: String = "", maxLength: Int = 512, selectAll: Boolean = false) {
    private val editor = object : EditBox(font, 0, 0, maxLength * 16, font.lineHeight, Component.empty()) {
        var pointed = false
        override fun areCoordinatesInRectangle(x: Double, y: Double) = pointed
    }

    val box: EditBox get() = editor
    val value: String get() = box.value
    val caretOffset get() = box.getScreenX(box.cursorPosition) - box.x

    init {
        box.setMaxLength(maxLength)
        box.setBordered(false)
        box.setTextColor(theme.text)
        box.value = text
        box.moveCursorToEnd(false)
        if (selectAll) box.setHighlightPos(0)
        box.setFocused(true)
    }

    fun draw(graphics: GuiGraphicsExtractor, x: Int, y: Int, hovered: Boolean) {
        editor.pointed = hovered
        editor.setPosition(x, y)
        editor.extractRenderState(graphics)
    }

    fun focus(focused: Boolean) = box.setFocused(focused)
    fun key(event: KeyEvent) = box.keyPressed(event)
    fun type(event: CharacterEvent) = box.charTyped(event)
    fun preedit(event: PreeditEvent?) = box.preeditUpdated(event)
}
