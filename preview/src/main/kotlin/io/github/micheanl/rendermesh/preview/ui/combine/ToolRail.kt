package io.github.micheanl.rendermesh.preview.ui.combine

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.micheanl.rendermesh.preview.commands.Command
import io.github.micheanl.rendermesh.preview.scene.Panel
import io.github.micheanl.rendermesh.preview.scene.Tool
import io.github.micheanl.rendermesh.preview.ui.Box
import io.github.micheanl.rendermesh.preview.ui.ButtonFaces
import io.github.micheanl.rendermesh.preview.ui.Glyph
import io.github.micheanl.rendermesh.preview.ui.InspectorTab
import io.github.micheanl.rendermesh.preview.ui.Page
import io.github.micheanl.rendermesh.preview.ui.Viewport
import io.github.micheanl.rendermesh.preview.ui.tr
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import top.fifthlight.combine.core.input.pointer.PointerButton
import top.fifthlight.combine.core.input.pointer.PointerEvent
import top.fifthlight.combine.core.input.pointer.PointerEventType
import top.fifthlight.combine.core.modifier.Modifier
import top.fifthlight.combine.core.modifier.placement.size
import top.fifthlight.combine.core.node.CombineOwner
import top.fifthlight.combine.core.paint.Canvas
import top.fifthlight.combine.core.paint.Drawable
import top.fifthlight.combine.core.sound.LocalSoundManager
import top.fifthlight.combine.core.sound.SoundManager
import top.fifthlight.combine.core.widget.layout.Column
import top.fifthlight.combine.core.widget.layout.Spacer
import top.fifthlight.combine.theme.Theme
import top.fifthlight.combine.theme.invoke
import top.fifthlight.combine.widget.ContentScale
import top.fifthlight.combine.widget.Icon
import top.fifthlight.combine.widget.IconButton
import top.fifthlight.data.IntSize
import top.fifthlight.data.Offset

internal enum class ToolAction(
    private val key: String, val command: Command? = null, val tool: Tool? = null,
    private val edits: Boolean = false, val tab: InspectorTab? = null,
) {
    PROJECT("nav.project"),
    IMPORT_MODEL("import.model", Command.IMPORT_MODEL, edits = true),
    ADD("editor.add", Command.ADD, edits = true),
    SAVE("save", Command.SAVE, edits = true),
    MOVE("tool.move", Command.MOVE, Tool.MOVE),
    ROTATE("tool.rotate", Command.ROTATE, Tool.ROTATE),
    SCALE("tool.scale", Command.SCALE, Tool.SCALE),
    CAMERA("camera"),
    HIERARCHY("hierarchy"),
    INSPECTOR("placement.object", Command.INSPECT, tab = InspectorTab.OBJECT),
    MATERIAL("placement.material", tab = InspectorTab.MATERIAL),
    PHYSICS("placement.physics", tab = InspectorTab.PHYSICS),
    RENDER("placement.render", tab = InspectorTab.RENDER),
    MENU("editor.menu", Command.PANELS),
    DONE("editor.done");

    val label get() = tr(key)
    val glyph get() = tab?.icon ?: if (this == HIERARCHY) Glyph.WORLD else Glyph.valueOf(name)
    fun visible(selected: Boolean) = selected || tool == null
    fun enabled(canEdit: Boolean, selected: Boolean): Boolean {
        if (!selected && (this == INSPECTOR || this == MATERIAL || this == PHYSICS || tool != null)) return false
        return canEdit || !edits && tool == null
    }

    companion object {
        fun current(page: Page, panel: Panel): ToolAction? =
            if (page == Page.TREE) HIERARCHY else entries.firstOrNull { it.tab?.selected(page, panel) == true }
    }
}

internal class ToolRailLayout(view: Viewport) {
    private val packed = 2 * EDGE + (ToolAction.entries.size - 1) * PITCH + SIDE
    val scale = minOf(view.guiUnit / view.density, view.height.toDouble() / (packed + 3 * 8), view.width / 320.0)
    val height = (view.height / scale).toInt()
    val buttons = ToolAction.entries.map { action ->
        val group = when {
            action < ToolAction.MOVE -> 0
            action < ToolAction.HIERARCHY -> 1
            action < ToolAction.MENU -> 2
            else -> 3
        }
        val y = EDGE + action.ordinal * PITCH + (height - packed) * group / 3
        Box(0, y, SIDE, SIDE)
    }
    val targets = buttons.map { button ->
        val x = (EDGE * scale).roundToInt()
        val y = (button.y * scale).roundToInt()
        Box(x, y, ((EDGE + SIDE) * scale).roundToInt() - x, (button.bottom * scale).roundToInt() - y)
    }
    val right = targets.first().right

    fun point(x: Double, y: Double): Offset {
        val index = targets.indexOfFirst { it.contains(x, y) }
        if (index < 0) return Offset(-1f, -1f)
        val target = targets[index]
        val slot = buttons[index]
        val px = (x - target.x) * slot.w / target.w
        val py = slot.y + (y - target.y) * slot.h / target.h
        return Offset(px.toFloat().coerceAtMost(slot.right - .001f), py.toFloat().coerceAtMost(slot.bottom - .001f))
    }

    fun actionAt(x: Double, y: Double, selected: Boolean): ToolAction? {
        if (x < targets.first().x || x >= right) return null
        return ToolAction.entries.firstOrNull { it.visible(selected) && targets[it.ordinal].contains(x, y) }
    }

    companion object {
        const val EDGE = 7
        const val SIDE = 22
        private const val PITCH = 26
    }
}

internal data class ToolRailState(
    val layout: ToolRailLayout, val tool: Tool?, val editable: Boolean, val interactive: Boolean,
    val panel: ToolAction? = null,
) {
    fun visible(action: ToolAction) = action.visible(tool != null)
    fun available(action: ToolAction) = action.enabled(editable, tool != null)
    fun enabled(action: ToolAction) = interactive && available(action)
    fun selected(action: ToolAction) = action == panel || action.tool != null && action.tool == tool
}

internal class ToolRail(
    dispatcher: CoroutineDispatcher,
    private val skin: Theme,
    private val icons: Map<ToolAction, Drawable>,
    private val sound: SoundManager,
    private val disabled: Map<ToolAction, Drawable> = icons,
) : AutoCloseable {
    private val faces = ButtonFaces(skin.drawables)
    private val owner = CombineOwner(dispatcher)
    private var state by mutableStateOf<ToolRailState?>(null)
    private var hovered = Offset(-1f, -1f)
    private var captured: ToolAction? = null
    private var activated: ToolAction? = null
    val pressed get() = captured != null

    init {
        owner.start()
        owner.setContent {
            CompositionLocalProvider(LocalSoundManager provides sound) {
                skin { state?.let { buttons(it) } }
            }
        }
    }

    @Composable
    private fun buttons(current: ToolRailState) {
        Column {
            var end = 0
            for (action in ToolAction.entries) {
                if (!current.visible(action)) continue
                val slot = current.layout.buttons[action.ordinal]
                key(action) {
                    Spacer(Modifier.size(1, slot.y - end))
                    val enabled = current.available(action)
                    val selected = enabled && current.selected(action)
                    IconButton(
                        modifier = Modifier.size(slot.w, slot.h),
                        focusable = false,
                        enabled = enabled,
                        selected = selected,
                        drawableSet = faces.face(action.glyph.buttonTone(), selected, icon = true),
                        onClick = { activated = action },
                    ) {
                        val images = if (enabled) icons else disabled
                        Icon(images.getValue(action), contentScale = ContentScale.Center)
                    }
                }
                end = slot.bottom
            }
        }
    }

    private fun send(type: PointerEventType, at: Offset): Boolean = owner.onPointerEvent(
        PointerEvent(0, at, button = if (type == PointerEventType.Move) null else PointerButton.Left, type = type)
    )

    private fun move(at: Offset) {
        if (at == hovered) return
        hovered = at
        send(PointerEventType.Move, at)
    }

    fun render(next: ToolRailState, canvas: Canvas, x: Double, y: Double) {
        val changed = state != next
        if (changed) {
            cancel()
            state = next
        }
        val cursor = if (next.interactive) next.layout.point(x, y) else Offset(-1f, -1f)
        if (!changed) move(cursor)
        owner.render(IntSize(ToolRailLayout.SIDE, next.layout.height), cursor, canvas)
        if (changed) move(cursor)
    }

    fun press(x: Double, y: Double) {
        val current = state ?: return
        if (pressed || !current.interactive) return
        val at = current.layout.point(x, y)
        val action = current.layout.actionAt(x, y, current.tool != null) ?: return
        if (!current.enabled(action)) return
        move(at)
        if (send(PointerEventType.Press, at)) captured = action
    }

    fun release(x: Double, y: Double): ToolAction? {
        val current = state ?: return null
        val action = captured ?: return null
        val at = current.layout.point(x, y)
        val inside = current.layout.actionAt(x, y, current.tool != null) == action
        captured = null
        activated = null
        send(if (inside) PointerEventType.Release else PointerEventType.Cancel, at)
        move(at)
        return activated.takeIf { it == action && current.enabled(action) }
    }

    fun cancel() {
        if (pressed) send(PointerEventType.Cancel, hovered)
        captured = null
        activated = null
        move(Offset(-1f, -1f))
    }

    override fun close() {
        cancel()
        owner.close()
    }
}
