package io.github.micheanl.rendermesh.preview.ui

import com.mojang.blaze3d.platform.InputConstants.MOD_SHIFT
import com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.input.MouseButtonInfo

internal class TextSelection {
    private var input: LineInput? = null
    private var left = 0.0
    private var scale = 1.0
    private lateinit var area: Box

    fun reset() { input = null }

    fun bind(input: LineInput, area: Box, left: Double, scale: Double) {
        this.input = input
        this.area = area
        this.left = left
        this.scale = scale
    }

    fun press(x: Double, y: Double, extend: Boolean, double: Boolean, state: Interaction): Boolean {
        val field = input ?: return false
        if (!area.contains(x, y)) return false
        val box = field.box
        val button = MouseButtonInfo(MOUSE_BUTTON_LEFT, if (extend) MOD_SHIFT else 0)
        fun event(at: Double) = MouseButtonEvent(box.x + ((at - left) / scale).coerceAtLeast(0.0), box.y.toDouble(), button)
        box.onClick(event(x), double)
        state.drag = Drag(x, y) { next, _, _ ->
            if (input === field) box.mouseDragged(event(next), 0.0, 0.0)
        }
        return true
    }
}
