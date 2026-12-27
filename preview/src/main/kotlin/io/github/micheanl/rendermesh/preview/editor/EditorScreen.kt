package io.github.micheanl.rendermesh.preview.editor

import com.mojang.blaze3d.platform.InputConstants.*
import io.github.micheanl.rendermesh.camera.GameCamera
import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.library.AssetBrowser
import io.github.micheanl.rendermesh.preview.library.AssetFile
import io.github.micheanl.rendermesh.preview.library.DrawerMotion
import io.github.micheanl.rendermesh.preview.library.Slot
import io.github.micheanl.rendermesh.preview.playback.*
import io.github.micheanl.rendermesh.preview.render.IrisControl
import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.preview.ui.combine.CombineHost
import io.github.micheanl.rendermesh.preview.ui.combine.ToolAction
import io.github.micheanl.rendermesh.preview.ui.panels.*
import io.github.micheanl.rendermesh.preview.viewport.*
import kotlin.math.floor
import kotlin.math.sign
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.input.PreeditEvent
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d

internal class EditorDialogLayout(layout: EditorLayout, input: Boolean) {
    private val height = MenuStyle.INSETS + 30
    private val bottom = if (input) layout.feedbackBottom else layout.cameraArea.cy + height / 2
    val frame = layout.cameraArea.overlayRow(if (input) 510 else 320, height, bottom)
    val line = frame.panelInset()
    val field = line.trim(72)
    val buttons = line.right(2 * line.h + 2)
}

internal class EditorScreen(val scene: EditorSession) : Screen(Component.literal("RenderMesh")) {
    private val flight = EditorFlight(scene.client)
    val actions = CommandDispatcher(this)
    val debug = DebugOverlay(this)
    val viewCamera = EditorCamera(this)
    private val selectionTool = SelectionTool(this)
    private val handles = TransformGizmo { scene.review?.view?.local ?: preferences.local }
    private var direct: DirectTransform? = null
    private var handleDrag: HandleDrag? = null
    private var directX = 0.0
    private var fieldPreview: String? = null
    private val transforming get() = direct != null || fieldPreview != null || handleDrag != null
    private val start = Vector3d()
    private val aim = Vector3d()
    val listing = SceneList()
    val category get() = listing.category
    val global get() = listing.scope == null
    private var view = Viewport(1, 1)
    private var browser: AssetBrowser? = null
    private val drawer = DrawerMotion()
    val dockMotion = DockMotion()
    private var palette: ColorPicker? = null
    private var look: ViewportPress? = null
    private var editing: ((String) -> Boolean)? = null
    private var numberEdit: NumberEdit? = null
    private var initialInput = ""
    var input: LineInput? = null
        private set
    var inputField = ""
        private set
    var draft: Placement? = null
        private set
    private val ui = Interaction()
    var preferences = EditorPreferences()
        private set
    val layout = EditorLayout(view)
    val combineHost = CombineHost(scene.client)
    val renaming get() = inputField.startsWith("rename.")
    val poses = PoseController(this)
    val renderScroll = ScrollState()
    val simulationScroll = ScrollState()
    var bodyIndex = 0
    var jointIndex = 0
    var fabricIndex = 0
    val historyScroll = ScrollState()
    var historyAt = -1
    var panel = Panel.BASE
        private set
    private var clipboard = emptyList<Placement>()
    val canPaste get() = scene.canEdit && clipboard.isNotEmpty()

    var tool = Tool.MOVE
        private set
    val folded = HashSet<String>()
    val properties = ScrollState()
    private var popup: Popup? = null
        set(value) {
            if (field !== value) {
                field?.search?.focus(false)
                editingArea.reset()
            }
            field = value
            ui.popupAnchor = value?.anchor
        }
    private var rebinding: Command? = null
    private var conflict = false
    var previewYaw = .6f
    var previewPitch = .22f

    fun showColorPicker(box: Box, title: String, initial: Int, apply: (Int) -> Unit) {
        flight.releaseKeys()
        ui.cancel()
        popup = null
        ui.popupAnchor = box
        val anchor = box.left(layout.inspector.bounds.right - box.x)
        palette = ColorPicker(anchor, title, initial, font, apply)
    }

    private fun dismissColorPicker() {
        palette?.close()
        palette = null
        ui.popupAnchor = null
        editingArea.reset()
        ui.cancel()
    }

    private fun bind(command: Command, event: KeyEvent) {
        when (event.key()) {
            KEY_ESCAPE -> rebinding = null
            KEY_LCONTROL, KEY_RCONTROL, KEY_LALT, KEY_RALT, KEY_LSHIFT, KEY_RSHIFT -> return
            else -> {
                val chord = Keymap.chord(event)
                val reserved = event.key() == KEY_F8 || event.key() == KEY_TAB && !event.hasControlDown()
                val bindings = if (reserved) null else Keymap.assign(command, chord, scene.settings.bindings)
                if (bindings == null) conflict = true else {
                    scene.configure(scene.settings.copy(bindings = bindings))
                    rebinding = null
                }
            }
        }
    }

    fun keymap(anchor: Box) {
        menu(anchor, tr("keymap"), searchable = true) {
            add(Popup.Entry(tr("reset")) { scene.configure(scene.settings.copy(bindings = emptyMap())) })
            for (command in Command.entries) {
                val key = Keymap.label(command, scene.settings.bindings)
                add(Popup.Entry(command.label, key) {
                    conflict = false
                    rebinding = command
                })
            }
        }
    }
    private var skipChar = false
    private val editingArea = TextSelection()
    var invalid = false
        private set
    fun settings(next: EditorPreferences) {
        preferences = next
        recordView()
    }

    fun releaseFlight() = flight.releaseKeys()

    fun recordView() {
        if (scene.recordingName.isEmpty() || scene.previewing) return
        val camera = viewCamera.current().takeIf(SavedView::valid)
        viewCamera.samples.recorded(camera)
        scene.recordView(ReplayView(layout.page.name, panel.name, tool, preferences.local, layout.clean, preferences.handles,
            camera, category, global, layout.objectsVisible))
    }

    fun cameraTool(action: CameraAction) {
        if (scene.selection.isEmpty() && !viewCamera.active) return actions.tell(tr("control.empty"))
        flight.releaseKeys()
        viewCamera.navigation.toggle(action)
    }

    fun focusSelection() {
        if (scene.selection.isEmpty()) return actions.tell(tr("control.empty"))
        viewCamera.focus()
    }

    fun displayValue(pose: Placement, index: Int): Double {
        if (index in 6..8 && handleDrag?.axis == index - 6) handleDrag?.rotationDegrees?.let { return it }
        return listing.offsets.value(pose, index)
    }

    fun quickField(c: EditorCanvas, index: Int, box: Box, value: Double) {
        val id = "quick.value.$index"
        val axis = if (index == 9) "range" else keyAxes[index]
        val frame = poses.frame
        val distance = index == 9
        val display = if (distance) number(value) + "m" else fieldNumber(value)
        val label = if (distance) tr("editor.range") else "XYZ"[index % 3].toString()
        val step = if (distance) 1.0 else if (index in 6..8) .5 else .01
        if (!scene.canEdit) {
            c.fieldSurface(box)
            c.compact("$label $display", box, theme.disabled)
            return
        }
        c.numeric(id, box, label, value, display, step, input.takeIf { inputField == id }, invalid,
            edit = { openNumber(index, value) }) { next ->
            if (!editField(axis, next, frame, true, relative = true)) c.state.cancel()
        }
    }

    private fun openNumber(index: Int, value: Double) {
        if (!scene.canEdit || draft == null) return
        val raw = if (index == 9) number(value) else fieldNumber(value)
        val frame = poses.frame
        if (index != 9 && draft?.motion?.animated == true) poses.seek(frame)
        val field = NumberEdit(index, raw, frame, listing.offsets)
        edit("quick.value.$index", raw, true) { text ->
            val accepted = field.finish(scene, text, true)
            if (field.changed) bindDraft(scene.primary, true)
            accepted
        }
        numberEdit = field
    }

    private fun inputChanged() {
        if (inputField == "filter") return refresh()
        val field = numberEdit ?: return
        val box = input ?: return
        invalid = !field.preview(scene, box.value)
    }

    private fun stepNumber(backwards: Boolean) {
        val field = numberEdit
        if (!finishInput(true) || field == null) return
        val item = draft ?: return
        val next = field.next(backwards)
        val value = if (next == 9) item.values[9] else displayValue(poses.display(item), next)
        openNumber(next, value)
    }

    fun resetPose() {
        if (!scene.canEdit || draft == null) return
        val frame = poses.frame
        try {
            if (scene.transaction(tr("inspector.reset")) { resetPose(frame, listing.offsets) }) {
                bindDraft(scene.primary, true)
            }
        } catch (failure: IllegalArgumentException) {
            actions.tell(failure.message ?: tr("invalid"))
        }
    }

    fun toggleObjects() = changePanel { layout.toggleObjects() }

    fun groupSelection() {
        if (!scene.canEdit || draft == null) return
        ask(Command.GROUP.label, draft?.group.orEmpty()) { name ->
            val group = name.trim()
            actions.submit(if (group.isEmpty()) "ungroup" else Invocation("group", listOf(group)).text)
        }
    }

    private inline fun changePanel(navigate: () -> Unit) {
        flight.releaseKeys()
        ui.clear()
        look = null
        scene.autosave()
        val wasDocked = layout.page.docked
        navigate()
        if (layout.page.docked) dockMotion.enter(System.nanoTime(), wasDocked)
        if (layout.objectsVisible) {
            panel = Panel.BASE
            refresh()
            draft?.let(::focus)
        }
        recordView()
    }

    fun show(page: Page) {
        changePanel {
            if (page == Page.TREE) layout.show(Page.TREE) else layout.open(page)
        }
    }

    fun dismissPanel(): Boolean {
        if (layout.page == Page.SCENE && !layout.clean) return false
        if (layout.page.docked) {
            dockMotion.dismiss(System.nanoTime())
            ui.clear()
        } else changePanel { layout.dismiss() }
        return true
    }

    fun toggleClean() {
        changePanel { layout.toggleClean() }
    }

    private fun cycle(step: Int) {
        val modes = Page.entries
        val target = modes[Math.floorMod(modes.indexOf(layout.page) + step, modes.size)]
        changePanel { layout.show(target) }
    }

    fun togglePanel(page: Page) {
        if (layout.page == page) dismissPanel() else show(page)
    }

    fun panel(next: Panel) {
        val page = when (next) {
            Panel.RENDER -> Page.RENDER
            Panel.COLLISION -> Page.PHYSICS
            else -> Page.INSPECTOR
        }
        if (page == Page.INSPECTOR) panel = next
        if (layout.page.docked) changePanel { layout.switchDock(page) } else show(page)
        properties.reset()
        ui.clear()
    }

    private fun resizeViewport() {
        combineHost.cancel()
        if (palette != null) dismissColorPicker()
        popup = null
        val window = minecraft.window
        view = Viewport(width, height, window.height, window.guiScale, physicalWidth = window.width)
        layout.resize(view)
    }

    val menuAnchor get() = layout.barButton(ToolAction.MENU.ordinal)

    fun menu(
        anchor: Box, title: String = "", initial: Int = 0, searchable: Boolean = false,
        entries: MutableList<Popup.Entry>.() -> Unit,
    ) {
        val items = buildList(entries)
        if (items.isEmpty()) return
        flight.releaseKeys()
        ui.clear()
        val find = if (searchable || items.size > 12) LineInput(font, maxLength = 128) else null
        popup = Popup(title, anchor, items, initial, find, anchor in layout.strip.targets)
    }

    fun confirmRemove(item: Placement, at: Box = Box(view.width / 2 - 130, view.height / 2 - 50, 0, 0)) {
        val target = if (item.id in scene.selection && scene.selection.size > 1) tr("status.objects", scene.selection.size) else item.name
        menu(at) {
            add(Popup.Entry(tr("cancel"), "Esc") {})
            add(Popup.Entry(tr("previewscreen.delete", target), icon = Glyph.DELETE) { this@EditorScreen.remove(item) })
        }
    }

    fun search() {
        show(Page.TREE)
        edit("filter", listing.filter, true) { query ->
            listing.filter = query.trim()
            refresh()
            true
        }
    }

    fun clearFilter() {
        listing.filter = ""
        refresh()
    }

    fun history(redo: Boolean, index: Int? = null) {
        val id = scene.history(redo, index)
        val entry = id?.let(scene::get)
        if (entry != null) {
            listing.filter = ""
            if (!global) listing.scope = entry.category
        }
        syncSelection()
    }

    fun visible(row: Placement) {
        if (!scene.canEdit) return
        val item = draft?.takeIf { it.id == row.id }
        if (item != null) {
            poses.write(9, if (poses.display(item).enabled) 0.0 else 1.0)
        } else scene.store(row.copy(enabled = !row.enabled), row.id)
        refresh()
    }

    fun addAs(value: Category) {
        if (!scene.canEdit) return
        if (!global && category != value) category(value)
        add(type = value)
    }

    fun selectRow(item: Placement, toggle: Boolean, doubleClick: Boolean) {
        when {
            toggle -> toggleSelection(item)
            doubleClick -> { select(item); focusSelection() }
            item.id != scene.primary || scene.selection.size > 1 -> select(item)
        }
    }

    override fun added() {
        scene.edit(draft)
        flight.enter()
    }

    override fun init() {
        viewCamera.finish(cancel = true)
        if (transforming) finishTransform(false)
        selectionTool.clear()
        resizeViewport()
        ui.cancel()
        editingArea.reset()
        scene.history.gesture(false)
        look = null
        refresh()
    }

    override fun removed() {
        try {
            closeEditor()
        } finally {
            flight.close()
        }
    }

    private fun closeEditor() {
        combineHost.close()
        viewCamera.finish(cancel = true)
        finishTransform(false)
        recordView()
        actions.cancel()
        viewCamera.close()
        selectionTool.clear()
        if (inputField == "prompt" || numberEdit != null || !finishInput(true)) finishInput(false)
        dismissColorPicker()
        browser?.close()
        browser = null
        handles.close()
        scene.history.gesture(false)
        popup = null
        rebinding = null
        ui.cancel()
        look = null
        scene.edit(null)
        scene.flush()
    }

    override fun isInputCaptured() = direct != null || actions.locked || input != null || browser != null || popup != null || palette != null || ui.focus != null || rebinding != null
    override fun isPauseScreen() = false
    override fun extractBackground(graphics: GuiGraphicsExtractor) = Unit

    override fun tick() {
        if (minecraft.level !== scene.level || minecraft.player == null) {
            onClose()
            return
        }
        if (!minecraft.isWindowActive || minecraft.gui.overlay() != null) combineHost.cancel()
        if (layout.page.docked && dockMotion.dismissed(System.nanoTime())) changePanel { layout.dismiss() }
        if (browser != null && drawer.closing && drawer.progress(System.nanoTime()) == 0.0) {
            browser?.close()
            browser = null
            layout.drawer = null
        }
        handleDrag?.let { gesture ->
            try {
                if (canDragHandle()) gesture.tick(scene, handlePointer()) else cancelHandle()
            } catch (failure: IllegalArgumentException) {
                cancelHandle()
                scene.info(failure.message ?: tr("invalid"))
            }
        }
        actions.poll()
        if (scene.recordingName.isNotEmpty() && !scene.previewing && !viewCamera.dragging && look == null &&
            viewCamera.samples.due(viewCamera.current(), System.nanoTime())) recordView()
        if (layout.objectsVisible && (input == null || inputField == "filter")) refresh()
    }

    val objectQuery get() = if (inputField == "filter") input?.value?.trim().orEmpty() else listing.filter

    private fun refresh(force: Boolean = false) {
        if (!force && !layout.objectsVisible) {
            layout.measureObjects(0, scene.primary != null)
            return
        }
        scene.camera(listing.eye)
        listing.update(scene.entries, scene.revision, preferences.byName, objectQuery)
        layout.measureObjects(listing.rows.size, scene.primary != null)
        listing.scroll.measure(listing.rows.size, layout.listRows)
    }

    private fun focus(item: Placement) {
        if (!layout.objectsVisible) return
        val index = listing.indexOf(item)
        if (index >= 0) {
            listing.scroll.reveal(index, layout.listRows)
        }
    }

    fun category(value: Category?) {
        listing.scope = value
        if (value != null && scene.selection.any { scene.item(it)?.category != value }) {
            selectMany(scene.selection.filter { scene.item(it)?.category == value })
        }
        refresh()
        recordView()
    }

    fun chooseTool(value: Tool) {
        viewCamera.navigation.reset()
        cancelHandle()
        if (layout.clean) toggleClean()
        if (!preferences.handles) settings(preferences.copy(handles = true))
        tool = value
        recordView()
    }

    fun selectMany(ids: Collection<Long>) {
        scene.select(ids)
        syncSelection()
    }

    fun toggleSelection(item: Placement) {
        val ids = scene.selection
        selectMany(if (item.id in ids) ids - item.id else ids + item.id)
    }

    fun syncSelection() {
        val item = scene.primary?.let(scene::get)
        if (item != null && !global && category != item.category) listing.scope = null
        select(item, true)
    }

    fun select(item: Placement?, preserve: Boolean = false) {
        cancelHandle()
        scene.autosave()
        ui.clear()
        properties.reset()
        if (draft?.id != item?.id) {
            if (layout.scenePage) panel = Panel.BASE
            simulationScroll.reset()
            bodyIndex = 0
            jointIndex = 0
            fabricIndex = 0
        }
        bindDraft(item?.id, preserve)
        if (item != null) focus(item)
        recordView()
    }

    private fun bindDraft(id: Long?, preserve: Boolean) {
        draft = id?.let(scene::get)?.copyForEdit()
        scene.edit(draft, preserve)
        listing.bind(scene.selection, scene::get)
        viewCamera.navigation.select(scene.selection)
        refresh()
    }

    fun add(file: String = "", type: Category = category) {
        listing.filter = ""
        actions.submit(Invocation("add", listOf(file.ifEmpty { "cube" }, type.name.lowercase())).text)
    }

    fun makePlacement(file: String, category: Category): Placement {
        val player = requireNotNull(minecraft.player)
        val item = Placement(category = category)
        if (file.isNotEmpty()) {
            item.look = Appearance(model = file)
            item.name = file.substringAfterLast('/').take(512)
        }
        if (category == Category.BLOCK) {
            val eye = player.eyePosition
            val camera = GameCamera.current
            val hit = if (viewCamera.active && camera != null) {
                camera.ray(camera.width * .5f, camera.height * .5f, start, aim)
                val from = Vec3(start.x, start.y, start.z)
                scene.level.clip(ClipContext(from, from.add(aim.x * 64, aim.y * 64, aim.z * 64),
                    ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
            } else (minecraft.hitResult as? BlockHitResult)?.takeIf { it.type == HitResult.Type.BLOCK }
                ?: scene.level.clip(ClipContext(eye, eye.add(player.lookAngle.scale(64.0)), ClipContext.Block.OUTLINE,
                    ClipContext.Fluid.NONE, player))
            require(hit.type == HitResult.Type.BLOCK) { tr("previewscreen.etarget_a_block_first") }
            val pos = hit.blockPos
            item.anchor = pos.asLong()
            item.target = BuiltInRegistries.BLOCK.getKey(scene.level.getBlockState(pos).block).toString()
            item.moveTo(pos.x.toDouble(), pos.y + 1.0, pos.z.toDouble())
        } else {
            if (category == Category.ITEM) {
                item.collision = false
                require(!player.mainHandItem.isEmpty) { tr("previewscreen.ehold_an_item_first") }
                item.target = BuiltInRegistries.ITEM.getKey(player.mainHandItem.item).toString()
            }
            val camera = GameCamera.current
            if (camera != null) {
                camera.ray(camera.width * .5f, camera.height * .5f, start, aim)
            }
            else {
                val p = player.eyePosition
                val d = player.lookAngle
                start.set(p.x, p.y, p.z)
                aim.set(d.x, d.y, d.z)
            }
            start.fma(3.0, aim)
            item.moveTo(floor(start.x), floor(start.y), floor(start.z))
        }
        return item.withPlacementOrigin()
    }

    fun duplicate(item: Placement) {
        if (item.id !in scene.selection) select(item)
        actions.submit("duplicate")
    }

    fun clipboardAction(name: String) {
        scene.autosave()
        if (name == "paste") {
            require(canPaste) { tr("console.empty") }
            scene.transaction(tr("paste")) {
                select(clipboard.map { add(it) })
            }
            syncSelection()
        } else {
            require(scene.selection.isNotEmpty()) { tr("console.select") }
            val copies = scene.selection.map { requireNotNull(scene.item(it)).copyForEdit() }
            if (name == "cut") {
                require(scene.canEdit) { tr("console.readOnly") }
                scene.transaction(tr("command.cut")) { delete() }
                syncSelection()
            }
            clipboard = copies
        }
    }

    fun rename(item: Placement) {
        if (!scene.canEdit) return
        if (!layout.objectsVisible) show(Page.TREE)
        if (listing.indexOf(item) < 0) clearFilter()
        focus(item)
        edit("rename.${item.id}", item.name) { name ->
            name.isNotBlank() && name.length <= 512 && actions.submit(renameAction(item.id, name))
        }
    }

    fun remove(item: Placement) {
        if (item.id !in scene.selection) select(item)
        actions.submit("delete")
    }

    fun canTravel() = minecraft.singleplayerServer?.isPublished == false && minecraft.player?.isSpectator == true

    fun travel(entry: Placement) {
        val item = if (entry.id == draft?.id) poses.display(entry) else entry
        val player = minecraft.player ?: return
        if (!canTravel()) return
        val r = (scene.model(item.id)?.mesh?.bounds?.radius?.toDouble() ?: 1.0) *
            maxOf(item.values[3], item.values[4], item.values[5])
        val range = (r * 2.5).coerceIn(3.0, 120.0)
        val d = player.lookAngle
        val x = item.x - d.x * range
        val y = item.y - d.y * range - player.eyeHeight
        val z = item.z - d.z * range
        flight.travel(x, y, z)
    }

    fun save(notify: Boolean = true) {
        scene.flush(explicit = true)
        if (notify) actions.tell(if (scene.saveFailed) tr("console.saveFailed") else tr("previewscreen.scene_saved"))
    }

    fun snap(item: Placement): Boolean {
        if (!scene.canEdit || item.category == Category.ITEM) return false
        if (Track.POSITION in item.motion.locked) {
            actions.tell(tr("console.locked"))
            return false
        }
        val pose = poses.display(item)
        val x = floor(pose.x).toInt()
        val z = floor(pose.z).toInt()
        if (scene.level.chunkSource.getChunkNow(x shr 4, z shr 4) == null) {
            scene.info(tr("previewscreen.echunk_is_not_loaded"))
            return false
        }
        val floor = scene.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z).toDouble()
        val offset = if (scene.ready(item)) (scene.surface(item.id)?.min?.y ?: pose.y) - pose.y else 0.0
        val frame = poses.frame
        return try {
            if (scene.transaction(tr("floor")) { snapTo(item.id, floor - offset, frame) }) {
                bindDraft(scene.primary, true)
                if (1 in item.motion.channels) poses.seek(frame)
            }
            true
        } catch (failure: IllegalArgumentException) {
            actions.tell(failure.message ?: tr("invalid"))
            false
        }
    }

    fun edit(key: String, text: String, select: Boolean = false, commit: (String) -> Boolean) {
        flight.releaseKeys()
        ui.clear()
        editingArea.reset()
        invalid = false
        inputField = key
        initialInput = text
        input = LineInput(font, text, selectAll = select)
        editing = commit
    }

    private fun finishInput(commit: Boolean): Boolean {
        val box = input ?: return true
        if (commit && (numberEdit != null || inputField == "prompt" || renaming || box.value != initialInput) &&
            editing?.invoke(box.value) != true) {
            invalid = true
            return false
        }
        if (!commit) numberEdit?.finish(scene, box.value, false)
        numberEdit = null
        invalid = false
        if (input !== box) {
            box.focus(false)
            return true
        }
        if (commit) scene.autosave()
        initialInput = ""
        val resetFilter = !commit && inputField == "filter"
        inputField = ""
        input = null
        if (resetFilter) refresh()
        editing = null
        editingArea.reset()
        box.focus(false)
        return true
    }

    private fun dismissFiles(): Boolean {
        if (!drawer.close(System.nanoTime())) return false
        editingArea.reset()
        ui.cancel()
        popup = null
        return true
    }

    private fun files(slot: Slot, selected: (String) -> Unit) {
        if (!scene.canEdit || browser != null) return
        flight.releaseKeys()
        ui.cancel()
        look = null
        scene.library.refresh()
        browser = AssetBrowser(this, slot) { path ->
            if (dismissFiles() && path != null) selected(path)
        }
        drawer.open(System.nanoTime())
    }

    fun openFolder(file: AssetFile?) {
        val folder = file?.let { scene.library.file(it.path).parent } ?: scene.library.root
        com.mojang.blaze3d.Blaze3D.openPath(folder)
    }

    private var prompt = ""

    fun ask(title: String, initial: String, confirm: (String) -> Boolean) {
        prompt = title
        edit("prompt", initial, true, confirm)
    }

    fun project(name: String, create: Boolean = false, copy: Boolean = false): Boolean {
        if (!scene.openProject(name.trim(), create, copy)) return false
        projectOpened()
        return true
    }

    fun projectOpened() {
        listing.reset()
        viewCamera.close()
        clipboard = emptyList()
        folded.clear()
        syncSelection()
        show(Page.SCENE)
    }

    fun browse(slot: Slot, create: Boolean = false) {
        if (!scene.canEdit) return
        val item = draft.takeUnless { create }
        if (item == null && slot != Slot.MODEL) return
        files(slot) { file ->
            if (item == null) {
                if (file.isNotEmpty()) {
                    show(Page.SCENE)
                    add(file)
                }
            } else {
                when (slot) {
                    Slot.MODEL -> {
                        actions.submit(Invocation("replace", listOf(file.ifEmpty { "cube" })).text)
                        return@files
                    }
                    Slot.DIFFUSE -> item.look = item.look.copy(texture = file)
                    Slot.EMISSIVE -> item.look = item.look.copy(glow = file, emission = true)
                }
                scene.changed()
            }
        }
    }

    fun irisSettings() {
        try {
            IrisControl.screen(this)?.let { minecraft.gui.setScreen(it) }
        } catch (ex: Exception) {
            scene.problem(tr("previewscreen.cannot_open_iris"), ex)
        }
    }

    fun irisToggle(next: Boolean = false) {
        try {
            if (next) IrisControl.next() else IrisControl.toggle()
        } catch (ex: Exception) {
            scene.problem(tr("previewscreen.shader_switch_failed"), ex)
        }
    }

    fun reflections(world: Boolean) {
        try {
            scene.autosave()
            IrisControl.reflections(world)
            scene.labPbr()
        } catch (ex: Exception) {
            scene.problem(tr("previewscreen.reflection_preset_failed"), ex)
        }
    }

    private fun paint(c: EditorCanvas) {
        val menu = popup
        val dialog = input.takeIf { inputField == "prompt" }
        val unlocked = menu == null && palette == null && dialog == null && rebinding == null
        val files = browser
        val now = if (files == null) 0L else System.nanoTime()
        val fileLayout = files?.layout(view, drawer.progress(now))
        layout.drawer = fileLayout?.panel
        c.interactive = unlocked && files == null
        if (files == null || c.g != null) {
            val camera = GameCamera.current
            val item = if (scene.previewing) scene.primary?.let(scene::get) else draft
            val review = scene.review?.view
            if (!(review?.clean ?: layout.clean) && c.g != null) {
                if (camera != null) {
                    debug.draw(c, camera)
                    selectionTool.paint(c, camera)
                    if (item != null && (review?.handles ?: preferences.handles) &&
                        (scene.review != null || viewCamera.action == null)) {
                        val pose = poses.display(item)
                        if (pose.enabled) {
                            val hover = c.interactive && !isInputCaptured && !actions.locked &&
                                !layout.blocksGizmo(c.mx, c.my) && ui.drag == null && !selectionTool.active
                            handles.draw(camera, c, pose, direct?.tool ?: review?.tool ?: tool,
                                handleDrag?.axis ?: direct?.axis, hoverEnabled = hover)
                        }
                    }
                }
            }
            val manipulating = transforming || selectionTool.active
            if (!layout.clean && !actions.locked) {
                if (manipulating || viewCamera.dragging) c.interactive = false
                drawInterface(c)
            }
            val occupied = when {
                actions.locked -> actions.transport(c)
                dialog == null -> direct?.let { transformHint(c, it) }
                else -> null
            }
            if (dialog == null && rebinding == null) actions.feedback(c, occupied)
        }
        if (files != null && fileLayout != null) {
            c.interactive = unlocked && drawer.interactive(now) && !viewCamera.dragging
            files.paint(c, fileLayout)
        }
        if (dialog != null) {
            c.interactive = true
            c.block(view.screen)
            val boxes = EditorDialogLayout(layout, input = true)
            c.panelSurface(boxes.frame)
            c.prompt(dialog, boxes.field, prompt, standalone = false)
            if (invalid) c.outline(boxes.field, theme.error, 2)
            c.iconButton("prompt.cancel", boxes.buttons.cell(0, 2), Glyph.CLEAR, tr("nav.cancel"), shortcut = "Esc") { finishInput(false) }
            c.iconButton("prompt.confirm", boxes.buttons.cell(1, 2), Glyph.CONFIRM, tr("nav.confirm"), shortcut = "Enter") { finishInput(true) }
        }
        if (menu != null) {
            c.interactive = true
            menu.paint(c) { popup = null }
        }
        palette?.let { picker ->
            c.interactive = true
            picker.paint(c, ::dismissColorPicker)
        }
        rebinding?.let { command ->
            val boxes = EditorDialogLayout(layout, input = false)
            c.fill(view.screen, theme.scrim)
            c.panelSurface(boxes.frame)
            val message = tr(if (conflict) "keymap.conflict" else "keymap.press")
            c.caption("${command.label}  $message", boxes.line.inset(6, 0),
                if (conflict) theme.error else theme.muted, Align.CENTER, fit = true)
        }
        c.finish()
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor) {
        val pose = graphics.pose()
        pose.pushMatrix()
        try {
            pose.scale(view.scale)
            editingArea.reset()
            if (layout.clean || actions.locked || browser != null) combineHost.cancel()
            combineHost.frame(graphics) { canvas ->
                paint(minecraft.canvas(view, graphics, ui, editingArea, canvas))
            }
        } finally {
            pose.popMatrix()
        }
    }

    override fun getNarrationMessage(): Component {
        direct?.let { return Component.literal(it.label + "   " + it.error.ifEmpty { tr("control.direct") }) }
        val name = palette?.description ?: popup?.description ?: ui.description.ifEmpty { draft?.name ?: tr("previewscreen.scene") }
        return Component.literal("RenderMesh  ${layout.page.title}  $name")
    }

    private fun probe(x: Double, y: Double, keyboard: Boolean = false): EditorCanvas {
        if (keyboard) ui.begin()
        return EditorCanvas(null, font, view, x, y, ui, keyboard).also(::paint)
    }

    private fun pointerPage(x: Double, y: Double): Page? {
        when (val page = layout.at(x, y)) {
            Page.TREE -> return page
            else -> Unit
        }
        val consumed = probe(x, y).consumed
        return layout.at(x, y).takeUnless { it == Page.SCENE && consumed }
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (combineHost.pressed) return true
        if (actions.locked) {
            if (event.isLeftMouse) probe(view.logical(event.x()), view.logical(event.y())).action?.invoke()
            return true
        }
        if (viewCamera.dragging) {
            if (event.isRightMouse) {
                viewCamera.finish(cancel = true)
                look = null
            }
            return true
        }
        if (direct != null) {
            if (event.isLeftMouse || event.isRightMouse) finishTransform(event.isLeftMouse)
            return true
        }
        val x = view.logical(event.x())
        val y = view.logical(event.y())
        if (event.isLeftMouse && doubleClick && !isInputCaptured && layout.clean) {
            toggleClean()
            return true
        }
        if (rebinding != null) { rebinding = null; return true }
        if (palette != null) {
            ui.shift = event.hasShiftDown()
            if (event.isRightMouse) dismissColorPicker()
            else if (event.isLeftMouse && !editingArea.press(x, y, event.hasShiftDown(), doubleClick, ui)) {
                val target = probe(x, y)
                target.press()
                target.action?.invoke()
            }
            return true
        }
        if (layout.page.docked && dockMotion.leaving) return true
        val page = layout.at(x, y)
        val files = browser
        if (files != null && popup == null) {
            if (!drawer.interactive(System.nanoTime())) return true
            if (!files.layout(view).panel.contains(x, y)) {
                if (event.isLeftMouse) dismissFiles()
                else if (layout.cameraArea.contains(x, y) && ui.drag == null) {
                    if (event.isRightMouse) viewCamera.begin(CameraButton.RIGHT)
                    if (event.isMiddleMouse) viewCamera.begin(CameraButton.MIDDLE)
                }
                return true
            }
        }
        if (event.isMiddleMouse && !isInputCaptured && ui.drag == null && pointerPage(x, y) == Page.SCENE) {
            viewCamera.begin(CameraButton.MIDDLE)
            return true
        }
        if (event.isRightMouse) {
            when {
                popup != null -> popup = null
                input != null -> finishInput(false)
                browser != null -> browser?.back()
                layout.onTool(x, y) -> panelMenu(Box(x.toInt(), y.toInt(), 0, 0))
                layout.selection.contains(x, y) -> objectMenu(Box(x.toInt(), y.toInt(), 0, 0))
                page == Page.TREE -> {
                    val index = layout.rowAt(x, y) ?: return true
                    val row = listing.rows.getOrNull(listing.scroll.offset + index) ?: return true
                    if (row.id !in scene.selection) select(row)
                    objectMenu(Box(x.toInt(), y.toInt(), 0, 0), row)
                }
                else -> if (pointerPage(x, y) == Page.SCENE) {
                    ui.clear()
                    look = ViewportPress(x, y).also { if (layout.clean || flight.moving) it.navigate() }
                }
            }
            return true
        }
        if (!event.isLeftMouse) return true
        look = null
        if (editingArea.press(x, y, event.hasShiftDown(), doubleClick, ui)) return true
        if (input != null && inputField != "prompt") {
            if (!finishInput(true)) return true
        }
        ui.clear()
        if (!isInputCaptured && layout.onTool(x, y)) {
            combineHost.press(x, y)
            return true
        }
        ui.shift = event.hasShiftDown()
        ui.control = event.hasControlDown()
        ui.alt = event.hasAltDown()
        ui.doubleClick = doubleClick
        val c = probe(x, y)
        c.press()
        scene.history.gesture(true)
        if (c.consumed || browser != null || popup != null) {
            c.action?.invoke()
            if (actions.locked) scene.history.gesture(false)
            return true
        }
        if (layout.at(x, y) != Page.SCENE || layout.clean || !layout.viewport.contains(x, y)) return true
        if (viewCamera.begin(CameraButton.LEFT)) {
            scene.history.gesture(false)
            return true
        }
        val camera = GameCamera.current ?: return true
        val item = draft
        if (!ui.alt && scene.canEdit && item != null && preferences.handles) {
            val pose = poses.display(item)
            val handle = if (pose.enabled) handles.press(camera, c, pose, tool) else null
            if (handle != null) {
                flight.releaseKeys()
                scene.autosave()
                handleDrag = HandleDrag(item, poses.beginHandle(item), handle, poses.frame)
                return true
            }
        }
        camera.ray((x * camera.width / view.width).toFloat(), (y * camera.height / view.height).toFloat(), start, aim)
        val value = if (ui.alt) selectionTool.cycle(start, aim) else scene.pick(start, aim, listing.scope)
        if (ui.shift || value == null && !ui.alt) selectionTool.begin(c, value, ui.control || ui.shift)
        else if (ui.control && value != null) toggleSelection(value)
        else if (value != null && doubleClick && !ui.alt) {
            if (value.id != item?.id || scene.selection.size > 1) select(value)
            panel(Panel.BASE)
        } else if (value?.id != item?.id || scene.selection.size > 1) select(value)
        return true
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (combineHost.pressed) {
            if (!event.isLeftMouse) return true
            if (isInputCaptured || !minecraft.isWindowActive || minecraft.gui.overlay() != null) {
                combineHost.cancel()
            } else {
                combineHost.release(view.logical(event.x()), view.logical(event.y()))?.let(::activateTool)
            }
            return true
        }
        if (direct != null || actions.locked) return true
        if (viewCamera.dragging) {
            val button = when {
                event.isLeftMouse -> CameraButton.LEFT
                event.isMiddleMouse -> CameraButton.MIDDLE
                event.isRightMouse -> CameraButton.RIGHT
                else -> return true
            }
            if (viewCamera.finish(button)) look = null
            return true
        }
        if (event.isMiddleMouse && (transforming || selectionTool.active)) return true
        if (event.isLeftMouse || event.isMiddleMouse) {
            val drag = ui.drag
            ui.pressed = null
            ui.drag = null
            drag?.finish(view.logical(event.x()), view.logical(event.y()))
            finishTransform(true, event)
            scene.autosave()
            scene.history.gesture(false)
        }
        if (event.isRightMouse) {
            val press = look
            look = null
            if (press != null && press.canOpenMenu && !isInputCaptured && !layout.clean) {
                val camera = GameCamera.current ?: return true
                camera.ray((press.x * camera.width / view.width).toFloat(), (press.y * camera.height / view.height).toFloat(), start, aim)
                val target = scene.pick(start, aim, listing.scope)
                if (target != null && target.id !in scene.selection) select(target)
                objectMenu(Box(press.x.toInt(), press.y.toInt(), 0, 0), target)
            }
        }
        return true
    }

    override fun mouseMoved(x: Double, y: Double) {
        val operation = direct ?: return
        val current = view.logical(x)
        val delta = current - directX
        directX = current
        if (delta == 0.0 || operation.input.isNotEmpty()) return
        operation.drag(delta, isShiftDown(), isKeyDown(KEY_LCONTROL) || isKeyDown(KEY_RCONTROL))
        operation.preview(scene)
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        if (combineHost.pressed) return true
        ui.control = event.hasControlDown()
        ui.alt = event.hasAltDown()
        ui.drag?.let {
            if (event.isLeftMouse || event.isMiddleMouse) it.move(view.logical(event.x()), view.logical(event.y()), event.hasShiftDown())
            return true
        }
        if (viewCamera.dragging) {
            viewCamera.drag(view.logical(dx), view.logical(dy), event.hasShiftDown())
            return true
        }
        if (isInputCaptured) return true
        if (event.isRightMouse && look?.drag(view.logical(event.x()), view.logical(event.y())) == true) {
            if ((viewCamera.active || !flight.moving) && viewCamera.begin(CameraButton.RIGHT)) {
                viewCamera.drag(view.logical(dx), view.logical(dy), event.hasShiftDown())
            } else minecraft.player?.turn(view.logical(dx), view.logical(dy))
            return true
        }
        if (event.isLeftMouse) handleDrag?.move(handlePointer(event))
        return true
    }

    private fun canDragHandle() = minecraft.isWindowActive && minecraft.gui.overlay() == null && scene.canEdit

    private fun handlePointer(event: MouseButtonEvent? = null): DragPointer? {
        val mouse = minecraft.mouseHandler
        val window = minecraft.window
        val x = view.logical(event?.x() ?: mouse.getScaledXPos(window))
        val y = view.logical(event?.y() ?: mouse.getScaledYPos(window))
        if (layout.blocksGizmo(x, y)) return null
        return DragPointer(x, y, isShiftDown(), isKeyDown(KEY_LCONTROL) || isKeyDown(KEY_RCONTROL),
            isKeyDown(KEY_LALT) || isKeyDown(KEY_RALT))
    }

    private fun cancelHandle() {
        if (handleDrag == null) return
        finishTransform(false)
        scene.history.gesture(false)
    }

    override fun mouseScrolled(mx: Double, my: Double, dx: Double, dy: Double): Boolean {
        if (dy == 0.0 && dx == 0.0 || rebinding != null || palette != null) return true
        if (combineHost.pressed || actions.locked || transforming || selectionTool.active || viewCamera.dragging) return true
        look?.navigate()
        val step = -dy.sign.toInt()
        val x = view.logical(mx)
        val y = view.logical(my)
        when {
            popup != null -> popup?.step(step)
            browser != null -> browser?.let { files ->
                if (!drawer.interactive(System.nanoTime())) return true
                if (files.layout(view).panel.contains(x, y)) files.scroll(dy)
                else if (layout.cameraArea.contains(x, y)) viewCamera.zoom(dy)
            }
            input != null && !layout.scrollWhileEditing(inputField, x, y) -> return true
            else -> when (pointerPage(x, y)) {
                Page.TREE -> listing.scroll.move(listing.scroll.offset + step * 3)
                Page.INSPECTOR -> if (layout.page == Page.INSPECTOR) properties.move(properties.offset + step * 48)
                Page.RENDER -> renderScroll.move(renderScroll.offset + step * 48)
                Page.PHYSICS -> simulationScroll.move(simulationScroll.offset + step * 48)
                Page.HISTORY -> historyScroll.move(historyScroll.offset + step * 3)
                null -> Unit
                Page.SCENE -> {
                    val player = minecraft.player ?: return true
                    if ((viewCamera.active || !flight.moving) && viewCamera.zoom(dy)) return true
                    if (player.isSpectator) player.setDeltaMovement(player.lookAngle.scale(dy * if (isShiftDown()) 0.35 else 2.0))
                }
            }
        }
        return true
    }

    fun beginDirect(mode: Tool) {
        if (draft == null) return actions.tell(tr("control.empty"))
        if (!scene.canEdit) return actions.tell(tr("console.readOnly"))
        if (transforming || scene.previewing || ui.drag != null || actions.locked) return
        viewCamera.navigation.reset()
        flight.releaseKeys()
        look = null
        ui.cancel()
        scene.autosave()
        scene.history.gesture(false)
        val frame = poses.frame
        if (draft?.motion?.animated == true) poses.seek(frame)
        directX = view.logical(minecraft.mouseHandler.getScaledXPos(minecraft.window))
        val operation = DirectTransform(mode, frame, preferences.local)
        direct = operation
        operation.preview(scene)
    }

    private fun transformHint(c: EditorCanvas, op: DirectTransform): Box = with(c) {
        val axis = if (op.axis < 0) "XYZ" else "XYZ"[op.axis].toString()
        val text = op.tool.title + "   " + axis + "   " + op.input.ifEmpty { op.value?.let(::number).orEmpty() }
        val error = op.error
        val hint = error.ifEmpty { tr("control.direct") }
        val room = layout.cameraArea
        val title = (widthOf(text) + 22).coerceIn(72, room.w / 3)
        val box = room.overlayRow(title + widthOf(hint) + 24, 30, layout.feedbackBottom)
        fill(box, theme.overlay)
        fill(box.left(title), theme.field)
        compact(text, box.left(title).inset(7, 0), theme.focus)
        compact(hint, box.after(title).inset(10, 0), if (error.isEmpty()) theme.muted else theme.error)
        box
    }

    fun editField(field: String, value: Double, frame: Int, preview: Boolean, relative: Boolean = false): Boolean {
        val item = draft ?: return false
        if (!scene.canEdit) return false
        val title = "set $field $value"
        val edit: SceneEdit.() -> Unit = {
            if (field == "scale") scaleProportionally(value, frame)
            else setField(field, value, frame, relative, listing.offsets)
        }
        val freeze = field != "range" && item.motion.animated
        try {
            if (preview) {
                if (fieldPreview == null) flight.releaseKeys()
                if (!scene.previewEdit(edit)) return false
                if (fieldPreview == null && freeze) poses.seek(frame)
                fieldPreview = title
            } else if (scene.transaction(title, edit)) {
                bindDraft(scene.primary, true)
                if (freeze) poses.seek(frame)
            }
        } catch (error: IllegalArgumentException) {
            if (preview) {
                finishTransform(false)
                scene.history.gesture(false)
            }
            actions.tell("!  " + (error.message ?: tr("invalid")))
            return false
        }
        return true
    }

    private fun finishTransform(commit: Boolean, release: MouseButtonEvent? = null) {
        if (!transforming) return
        val op = direct
        if (op != null && commit && op.error.isNotEmpty()) return
        val label = fieldPreview ?: tool.title
        val gesture = handleDrag
        handleDrag = null
        direct = null
        fieldPreview = null
        if (gesture != null) {
            try {
                val accept = commit && canDragHandle()
                val pointer = if (accept) handlePointer(release) else null
                if (gesture.finish(scene, accept, pointer)) bindDraft(scene.primary, true)
            } catch (failure: IllegalArgumentException) {
                scene.finishPreview(false)
                scene.info(failure.message ?: tr("invalid"))
            }
        } else if (op != null) {
            if (!commit || op.unchanged) scene.finishPreview(false)
            else if (actions.confirm(op)) {
                tool = op.tool
                recordView()
            }
        } else if (scene.finishPreview(commit, label)) bindDraft(scene.primary, true)
    }

    private fun isShiftDown() = isKeyDown(KEY_LSHIFT) || isKeyDown(KEY_RSHIFT)

    override fun keyPressed(event: KeyEvent): Boolean {
        if (combineHost.pressed) {
            combineHost.cancel()
            if (event.key() == KEY_ESCAPE) return true
        }
        val key = event.key()
        val enter = key == KEY_RETURN || key == KEY_NUMPADENTER
        val shift = event.hasShiftDown()
        val ctrl = event.hasControlDown()
        skipChar = false
        if (key == KEY_F8 && rebinding == null) {
            finishTransform(false)
            onClose()
            return true
        }
        if (viewCamera.dragging) {
            if (key == KEY_ESCAPE || enter) {
                viewCamera.finish(cancel = key == KEY_ESCAPE)
                look = null
            }
            return true
        }
        if (actions.locked) {
            if (scene.review != null && !event.repeat()) actions.reviewKey(key)
            else if (key == KEY_ESCAPE) actions.cancel()
            return true
        }
        direct?.let { operation ->
            when {
                key == KEY_ESCAPE || enter -> finishTransform(enter)
                key == KEY_BACKSPACE -> { operation.backspace(); operation.preview(scene) }
                key in KEY_X..KEY_Z && !event.repeat() -> {
                    operation.constrain(key - KEY_X)
                    operation.preview(scene)
                }
                key == KEY_LCONTROL || key == KEY_RCONTROL -> {
                    operation.drag(0.0, shift, true)
                    operation.preview(scene)
                }
            }
            return true
        }
        if (transforming || selectionTool.active) {
            if (key == KEY_ESCAPE || enter) {
                finishTransform(enter)
                selectionTool.clear()
                ui.cancel()
                scene.history.gesture(false)
            }
            return true
        }
        palette?.let { it.key(event, ::dismissColorPicker); return true }
        rebinding?.let { bind(it, event); return true }
        popup?.let { menu ->
            when {
                key == KEY_ESCAPE -> popup = null
                key == KEY_UP || key == KEY_TAB && shift -> menu.step(-1)
                key == KEY_DOWN || key == KEY_TAB -> menu.step(1)
                enter || key == KEY_SPACE && menu.search == null -> menu.invoke { popup = null }
                else -> {
                    menu.search?.key(event)
                    menu.filter()
                }
            }
            return true
        }
        val text = input
        if (text != null) {
            when {
                key == KEY_ESCAPE -> finishInput(false)
                ctrl && key == KEY_S -> if (finishInput(true)) save()
                key == KEY_TAB -> if (!event.repeat()) stepNumber(shift)
                enter -> finishInput(true)
                else -> {
                    invalid = false
                    val before = text.value
                    text.key(event)
                    if (before != text.value) inputChanged()
                }
            }
            return true
        }
        browser?.let {
            if (!drawer.closing) {
                if (key == KEY_ESCAPE && !drawer.interactive(System.nanoTime())) dismissFiles()
                else it.key(event)
            }
            return true
        }
        if (key == KEY_TAB && !ctrl && !shift && layout.tabTogglesTree(ui.focus)) {
            if (!event.repeat() && ui.drag == null) {
                toggleObjects()
            }
            return true
        }
        if ((key == KEY_TAB && !ctrl) || (ui.focus != null && (enter || key == KEY_SPACE))) {
            flight.releaseKeys()
            probe(-1.0, -1.0, true)
            if (key == KEY_TAB) ui.next(shift)
            else {
                ui.doubleClick = false
                ui.control = ctrl
                ui.shift = shift
                ui.alt = event.hasAltDown()
                ui.activate()
                skipChar = true
                scene.autosave()
            }
            return true
        }
        if (ui.focus != null && (key == KEY_LEFT || key == KEY_RIGHT)) {
            probe(-1.0, -1.0, true)
            if (ui.adjust(if (key == KEY_LEFT) -1 else 1)) return true
        }
        if (ui.focus != null) {
            ui.clear()
            if (key == KEY_ESCAPE) return true
        }
        val item = draft
        val command = Keymap.lookup(Keymap.chord(event), scene.settings.bindings,
            flightKey = !ctrl && !event.hasAltDown() && flight.bound(event))
        look?.navigate()
        if (event.repeat() && command != null) return true
        if (command != null) {
            when (command) {
                Command.SAVE -> actions.submit("save")
                Command.SAVE_COPY -> saveProjectAs()
                Command.SETTINGS -> options(menuAnchor)
                Command.COPY -> actions.submit("copy")
                Command.CUT -> actions.submit("cut")
                Command.PASTE -> actions.submit("paste")
                Command.DUPLICATE -> if (item != null && scene.canEdit) duplicate(item)
                Command.OPEN -> openProjectMenu(menuAnchor)
                Command.FIND -> search()
                Command.UNDO -> history(false)
                Command.REDO -> history(true)
                Command.MAXIMIZE -> toggleClean()
                Command.NEXT_VIEW -> cycle(1)
                Command.PREVIOUS_VIEW -> cycle(-1)
                Command.RENAME -> item?.let(::rename)
                Command.REFRESH -> scene.reload()
                Command.ADD -> addAs(category)
                Command.DELETE -> if (item != null && scene.canEdit) confirmRemove(item)
                Command.MOVE -> chooseTool(Tool.MOVE)
                Command.ROTATE -> chooseTool(Tool.ROTATE)
                Command.SCALE -> chooseTool(Tool.SCALE)
                Command.SELECT_ALL -> { refresh(true); selectMany(listing.rows.map { it.id }) }
                Command.GROUP -> groupSelection()
                Command.GRAB -> beginDirect(Tool.MOVE)
                Command.TURN -> beginDirect(Tool.ROTATE)
                Command.RESIZE -> beginDirect(Tool.SCALE)
                Command.INSPECT -> activateTool(ToolAction.INSPECTOR)
                Command.HISTORY -> togglePanel(Page.HISTORY)
                Command.PANELS -> panelMenu(menuAnchor)
                Command.IMPORT_MODEL -> browse(Slot.MODEL, true)
                Command.FOCUS -> focusSelection()
            }
            if (input != null || popup != null || palette != null) skipChar = true
            return true
        }
        if (ctrl) return true
        if (key == KEY_PAGEUP || key == KEY_PAGEDOWN) {
            val direction = if (key == KEY_PAGEUP) -1 else 1
            when (layout.page) {
                Page.HISTORY -> historyScroll.page(direction)
                Page.PHYSICS -> simulationScroll.page(direction, 24)
                Page.RENDER -> renderScroll.page(direction, 24)
                Page.SCENE, Page.TREE -> if (layout.objectsVisible) listing.scroll.page(direction, 0)
                Page.INSPECTOR -> properties.page(direction, 24)
            }
            return true
        }
        if (event.repeat()) return true
        if (flight.canMove && flight.direction(event)) viewCamera.free()
        if (viewCamera.active && flight.bound(event)) return true
        if (flight.movement(event, true)) return true
        when (key) {
            KEY_ESCAPE -> when {
                dismissPanel() -> Unit
                viewCamera.navigation.tool != null -> viewCamera.navigation.reset()
                viewCamera.active -> viewCamera.free()
                item != null -> select(null)
                else -> onClose()
            }
            KEY_RETURN, KEY_NUMPADENTER -> if (item != null) panel(Panel.BASE) else panelMenu(menuAnchor)
        }
        return true
    }

    override fun keyReleased(event: KeyEvent): Boolean {
        flight.movement(event, false)
        direct?.let {
            if (event.key() == KEY_LCONTROL || event.key() == KEY_RCONTROL) {
                it.drag(0.0, event.hasShiftDown(), event.hasControlDown())
                it.preview(scene)
            }
        }
        return true
    }

    override fun charTyped(event: CharacterEvent): Boolean {
        direct?.let {
            val character = event.codepointAsString().singleOrNull()
            if (character != null && it.type(character)) it.preview(scene)
            return true
        }
        if (!skipChar) {
            invalid = false
            val menu = popup
            if (palette != null) palette?.type(event)
            else if (menu != null) {
                menu.search?.type(event)
                menu.filter()
            } else if (browser != null) browser?.takeUnless { drawer.closing }?.type(event)
            else input?.let {
                val before = it.value
                it.type(event)
                if (before != it.value) inputChanged()
            }
        }
        skipChar = false
        return true
    }

    override fun preeditUpdated(event: PreeditEvent?): Boolean {
        palette?.preedit(event) ?: popup?.search?.preedit(event) ?: browser?.takeUnless { drawer.closing }?.preedit(event) ?: input?.preedit(event)
        return true
    }
}
