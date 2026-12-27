package io.github.micheanl.rendermesh.preview.ui.combine

import io.github.micheanl.rendermesh.preview.commands.Command
import io.github.micheanl.rendermesh.preview.commands.Keymap
import io.github.micheanl.rendermesh.preview.scene.Panel
import io.github.micheanl.rendermesh.preview.scene.Tool
import io.github.micheanl.rendermesh.preview.ui.ButtonFaces
import io.github.micheanl.rendermesh.preview.ui.Glyph
import io.github.micheanl.rendermesh.preview.ui.InspectorTab
import io.github.micheanl.rendermesh.preview.ui.Page
import io.github.micheanl.rendermesh.preview.ui.Viewport
import io.github.micheanl.rendermesh.preview.ui.theme
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import top.fifthlight.combine.core.paint.Canvas
import top.fifthlight.combine.core.paint.Color
import top.fifthlight.combine.core.paint.Drawable
import top.fifthlight.combine.core.sound.SoundKind
import top.fifthlight.combine.core.sound.SoundManager
import top.fifthlight.combine.theme.SimpleTheme
import top.fifthlight.data.IntOffset
import top.fifthlight.data.IntPadding
import top.fifthlight.data.IntRect
import top.fifthlight.data.IntSize

internal fun toolRailChecks() {
    combineResources()
    panelToolChecks()
    var depth = 0
    val canvas = Proxy.newProxyInstance(Canvas::class.java.classLoader, arrayOf(Canvas::class.java)) { _, method, _ ->
        when (method.name) {
            "pushState" -> depth++
            "popState" -> check(--depth >= 0)
        }
        null
    } as Canvas
    buttonSkinChecks(canvas)
    val rendered = mutableListOf<ToolAction>()
    val images = ToolAction.entries.associateWith { action ->
        object : Drawable {
            override val size = IntSize(action.glyph.size, action.glyph.size)
            override val padding = IntPadding.ZERO
            override fun draw(canvas: Canvas, dstRect: IntRect, tint: Color) {
                check(dstRect.size == size) { "$action drawn at ${dstRect.size}" }
                rendered.add(action)
            }
        }
    }
    var sounds = 0
    val sound = object : SoundManager {
        override fun play(kind: SoundKind, pitch: Float) {
            check(kind == SoundKind.BUTTON_PRESS)
            sounds++
        }
    }
    ToolRail(Dispatchers.Unconfined, SimpleTheme, images, sound).use { strip ->
        for ((width, height, gui) in listOf(Triple(1920, 1080, 2), Triple(856, 488, 3), Triple(2560, 1600, 4))) {
            val grid = ToolRailLayout(Viewport(Math.ceilDiv(width, gui), Math.ceilDiv(height, gui), height, gui, physicalWidth = width))
            check(grid.buttons.all { it.w == ToolRailLayout.SIDE && it.w == it.h })
            check(grid.targets.zipWithNext().all { (a, b) -> a.bottom < b.y && a.x == b.x })
            val active = ToolRailState(grid, Tool.MOVE, editable = true, interactive = true)
            fun draw(next: ToolRailState) {
                rendered.clear()
                strip.render(next, canvas, -1.0, -1.0)
                check(rendered == ToolAction.entries.filter(next::visible)) { "Rendered $rendered for $next" }
                check(depth == 0)
            }
            val empty = active.copy(tool = null)
            draw(empty)
            for (action in ToolAction.entries.filterNot(empty::enabled)) {
                val slot = grid.targets[action.ordinal]
                strip.press(slot.cx.toDouble(), slot.cy.toDouble())
                check(!strip.pressed)
            }
            val render = grid.targets[ToolAction.RENDER.ordinal]
            strip.press(render.cx.toDouble(), render.cy.toDouble())
            check(strip.release(render.cx.toDouble(), render.cy.toDouble()) == ToolAction.RENDER)
            draw(active)
            for (action in ToolAction.entries) {
                val box = grid.targets[action.ordinal]
                val x = box.cx.toDouble()
                val y = box.cy.toDouble()
                for (px in listOf(box.x.toDouble(), box.right - .001)) for (py in listOf(box.y.toDouble(), box.bottom - .001)) {
                    val pos = grid.point(px, py)
                    check(grid.buttons[action.ordinal].contains(pos.x.toDouble(), pos.y.toDouble()))
                    check(grid.actionAt(px, py, selected = true) == action)
                }
                val count = sounds
                strip.press(x, y)
                check(strip.pressed) { "Missed $action at $x, $y" }
                check(strip.release(x, y) == action) { "No activation for $action" }
                check(strip.release(x, y) == null && sounds == count + 1)
                strip.press(x, y)
                check(strip.release(x, box.bottom + 10.0) == null && sounds == count + 1)
                strip.press(x, y)
                strip.cancel()
                check(strip.release(x, y) == null && sounds == count + 1)
            }
            val box = grid.targets[ToolAction.SAVE.ordinal]
            val x = box.cx.toDouble()
            val y = box.cy.toDouble()
            strip.press(x, y)
            draw(active.copy(interactive = false))
            check(!strip.pressed && strip.release(x, y) == null)
            draw(active.copy(tool = null, editable = false))
            strip.press(x, y)
            check(!strip.pressed)
            val move = grid.targets[ToolAction.MOVE.ordinal]
            strip.press(move.cx.toDouble(), move.cy.toDouble())
            check(!strip.pressed)
            draw(active)
            strip.press(x, y)
            draw(active.copy(tool = Tool.SCALE))
            check(strip.release(x, y) == null)
            strip.press(x, grid.targets.last().bottom + 1.0)
            check(!strip.pressed)
        }
    }
}

private fun panelToolChecks() {
    val shortcuts = mapOf(
        ToolAction.INSPECTOR to InspectorTab.OBJECT,
        ToolAction.MATERIAL to InspectorTab.MATERIAL,
        ToolAction.PHYSICS to InspectorTab.PHYSICS,
        ToolAction.RENDER to InspectorTab.RENDER,
    )
    val destinations = InspectorTab.header + shortcuts.values
    check(destinations.size == InspectorTab.entries.size && destinations.toSet() == InspectorTab.entries.toSet())
    for ((action, tab) in shortcuts) {
        check(action.tab == tab && action.glyph == tab.icon && action.label == tab.panel.title)
        check(action.visible(false))
        check(action.command == if (tab == InspectorTab.OBJECT) Command.INSPECT else null)
        check(action.enabled(true, false) == (tab == InspectorTab.RENDER))
        check(action.enabled(true, true) && action.enabled(false, true))
    }
    for (action in ToolAction.entries) action.command?.let { Keymap.label(it, emptyMap()) }
    check(ToolAction.current(Page.INSPECTOR, Panel.BASE) == ToolAction.INSPECTOR)
    check(ToolAction.current(Page.INSPECTOR, Panel.DATA) == null)
    check(ToolAction.current(Page.INSPECTOR, Panel.DISPLAY) == ToolAction.MATERIAL)
    for (panel in Panel.entries) {
        check(ToolAction.current(Page.RENDER, panel) == ToolAction.RENDER)
        check(ToolAction.current(Page.PHYSICS, panel) == ToolAction.PHYSICS)
    }
}

private fun buttonSkinChecks(canvas: Canvas) {
    val colors = mutableListOf<Int>()
    val texture = object : Drawable {
        override val size = IntSize(9, 9)
        override val padding = IntPadding.ZERO
        override fun draw(canvas: Canvas, dstRect: IntRect, tint: Color) {
            colors.add(tint.value)
        }
    }
    val button = SimpleTheme.drawables.button.copy(normal = texture, hover = texture, focus = texture)
    val skin = SimpleTheme.drawables.copy(button = button, selectedIconButton = button)
    val faces = ButtonFaces(skin)
    fun face(icon: Glyph, selected: Boolean = false) = faces.face(icon.buttonTone(), selected, icon = true)
    check(face(Glyph.MOVE) === skin.iconButton && face(Glyph.MOVE, true) === skin.selectedIconButton)
    for (icon in listOf(Glyph.DELETE, Glyph.CLEAR, Glyph.STOP)) check(face(icon) === skin.warningButton)
    val accept = face(ToolAction.DONE.glyph)
    check(accept === face(Glyph.CONFIRM) && accept === face(Glyph.PLAY))
    check(accept.disabled === button.disabled && accept.active === button.active)
    val area = IntRect(IntOffset(0, 0), IntSize(34, 34))
    for (drawable in listOf(accept.normal, accept.hover, accept.focus)) drawable.draw(canvas, area)
    check(colors == listOf(0xff409f49.toInt(), 0xff48ad53.toInt(), 0xff48ad53.toInt()))
    for (icon in listOf(Glyph.PALETTE, Glyph.PHYSICS, Glyph.RENDER)) {
        check(face(icon) === skin.iconButton && face(icon, true) === skin.selectedIconButton)
    }
    check(Glyph.PLAY.buttonTone().menuIcon(theme.ink) == 0xff145221.toInt())
    check(Glyph.PLAY.buttonTone().menuIcon(theme.text) == 0xff92e899.toInt())
    check(theme.focusLine == 0xffcecece.toInt())
}
