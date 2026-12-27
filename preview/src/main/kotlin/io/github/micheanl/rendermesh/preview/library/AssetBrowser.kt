package io.github.micheanl.rendermesh.preview.library

import com.mojang.blaze3d.platform.InputConstants.*
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.editor.EditorSession
import io.github.micheanl.rendermesh.preview.scene.Appearance
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.render.ModelRenderer
import io.github.micheanl.rendermesh.render.model
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import kotlin.math.sign
import net.minecraft.client.gui.GuiPipeline
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.PreeditEvent

internal enum class Slot { MODEL, DIFFUSE, EMISSIVE }

internal class AssetRowNames(private val list: AssetList) {
    private var rows = emptyList<AssetList.Entry>()
    private var first = 0
    private var labels = emptyList<String>()

    operator fun get(index: Int): String {
        if (rows !== list.rows || first != list.first || labels.size != list.end - first) {
            rows = list.rows
            first = list.first
            val visible = rows.subList(first, list.end)
            val counts = visible.groupingBy { it.file?.name }.eachCount()
            labels = visible.map { entry ->
                val name = entry.file?.name ?: return@map entry.label.removeSuffix("/")
                if (counts[name] == 1 || '/' !in entry.label) name
                else "$name    ·    ${entry.label.substringBeforeLast('/')}"
            }
        }
        return labels[index - first]
    }
}

internal class AssetBrowser(
    private val editor: EditorScreen, slot: Slot, private val finish: (String?) -> Unit,
) : AutoCloseable {
    private val world = editor.scene
    private val library = world.library
    private val search = LineInput(world.client.font).apply { focus(false) }
    private val preview = AssetPreview(world, picker = true)
    private val tiles = AssetTiles(world)
    private val required = if (slot == Slot.MODEL) AssetKind.MODEL else AssetKind.IMAGE
    private val list = AssetList(required)
    private val rowNames = AssetRowNames(list)
    private var inventory: CompletableFuture<List<AssetFile>>? = null
    private var grid = false
    private var showPreview = true
    private var skipTyped = false
    private var typing = false
        set(value) {
            field = value
            search.focus(value)
        }
    private var error = ""
    private var queryAt = 0L

    private fun refresh() {
        val current = library.inventory
        if (current === inventory || !current.isDone) return
        inventory = current
        try {
            list.load(current.join())
            error = ""
        } catch (ex: Exception) {
            list.load(emptyList())
            error = ex.cause?.message ?: tr("assetbrowser.cannot_read_folder")
        }
        tiles.close()
        preview.close()
    }

    private fun navigate(path: String) {
        typing = false
        queryAt = 0L
        search.box.value = ""
        list.navigate(path)
        error = ""
    }

    fun back() {
        when {
            typing || list.query.isNotEmpty() -> navigate(list.folder)
            list.folder.isNotEmpty() -> navigate(list.folder.substringBeforeLast('/', ""))
            else -> finish(null)
        }
    }

    private fun pick() {
        if (typing || queryAt != 0L) applySearch()
        typing = false
        refresh()
        if (inventory !== library.inventory) return
        val entry = list.confirmed ?: return
        when {
            entry.file == null -> navigate(entry.path)
            required == AssetKind.MODEL && preview.isDocument(entry.path) -> error = tr("assetbrowser.no_drawable_geometry")
            entry.file.kind == required -> finish(entry.path)
            else -> error = if (required == AssetKind.MODEL) tr("assetbrowser.choose_a_model") else tr("assetbrowser.choose_an_image_or_material")
        }
    }

    private fun openFolder() {
        val entry = list.current
        try {
            if (entry?.file != null) editor.openFolder(entry.file)
            else {
                val dir = library.root.resolve(entry?.path ?: list.folder).toRealPath()
                require(dir.startsWith(library.root))
                com.mojang.blaze3d.Blaze3D.openPath(dir)
            }
        } catch (_: Exception) {
            error = tr("assetbrowser.cannot_read_folder")
        }
    }

    private fun applySearch() {
        queryAt = 0L
        list.search(search.value)
        error = ""
    }

    private fun zoom(delta: Int) {
        grid = true
        editor.settings(editor.preferences.copy(previewSize = (editor.preferences.previewSize + delta).coerceIn(48, 128)))
    }

    private fun action(key: Int) {
        error = ""
        if (typing && key != KEY_ESCAPE && key != KEY_F) {
            applySearch()
            typing = false
            if (key == KEY_RETURN || key == KEY_NUMPADENTER || key == KEY_F1) return
        }
        when (key) {
            KEY_M -> list.toggle(AssetKind.MODEL)
            KEY_I -> list.toggle(AssetKind.IMAGE)
            KEY_T -> list.toggle(AssetKind.FILE)
            KEY_D -> list.flatten()
            KEY_HOME -> navigate("")
            KEY_F -> typing = true
            KEY_F1 -> applySearch()
            KEY_DELETE -> finish("")
            KEY_ESCAPE -> back()
            KEY_RETURN, KEY_NUMPADENTER -> pick()
            KEY_LEFT -> if (grid) list.move(-1) else back()
            KEY_RIGHT -> if (grid) list.move(1) else pick()
            KEY_DOWN -> list.move(list.columns)
            KEY_UP -> list.move(-list.columns)
            KEY_PAGEDOWN -> list.select(list.index + list.page)
            KEY_PAGEUP -> list.select(list.index - list.page)
            KEY_END -> list.select(list.rows.lastIndex)
            KEY_O -> openFolder()
            KEY_S -> list.cycleOrder()
            KEY_R -> list.reverseOrder()
            KEY_F5 -> library.refresh(true)
            KEY_P, KEY_TAB -> showPreview = !showPreview
            KEY_G -> grid = !grid
            KEY_ADD, KEY_EQUALS -> zoom(16)
            KEY_MINUS -> zoom(-16)
        }
    }

    fun key(event: KeyEvent) {
        val key = event.key()
        skipTyped = false
        if (typing) {
            when (key) {
                KEY_ESCAPE, KEY_RETURN, KEY_NUMPADENTER, KEY_F1, KEY_TAB, KEY_DOWN, KEY_UP -> action(key)
                else -> {
                    search.key(event)
                    queryAt = System.nanoTime() + 120_000_000L
                }
            }
            return
        }
        if (event.repeat()) {
            when (key) {
                KEY_UP, KEY_DOWN, KEY_LEFT, KEY_RIGHT, KEY_PAGEUP, KEY_PAGEDOWN -> Unit
                else -> return
            }
        }
        action(key)
        skipTyped = key == KEY_F
    }

    fun type(event: CharacterEvent) {
        if (typing && !skipTyped) {
            search.type(event)
            queryAt = System.nanoTime() + 120_000_000L
        }
        skipTyped = false
    }

    fun preedit(event: PreeditEvent?) {
        if (typing) search.preedit(event)
    }

    fun scroll(amount: Double) = list.scrollBy(-amount.sign.toInt() * if (grid) 1 else 3)

    fun layout(view: Viewport, open: Double = 1.0) = AssetBrowserLayout(
        view.screen, grid, showPreview, editor.preferences.previewSize, view.span(14), open,
        showError = error.isNotEmpty() && list.rows.isNotEmpty(),
    )

    fun paint(c: EditorCanvas, layout: AssetBrowserLayout = this.layout(c.view)) {
        if (!c.visible(layout.panel)) return
        if (c.g != null) {
            refresh()
            if (queryAt != 0L && System.nanoTime() >= queryAt) applySearch()
        }
        c.block(layout.panel)
        c.clipped(layout.panel) { draw(c, layout) }
    }

    private fun draw(c: EditorCanvas, layout: AssetBrowserLayout) = with(c) {
        val parent = if (typing || list.query.isNotEmpty()) "assetbrowser.back" else "assetbrowser.parent_folder"
        iconButton("assets.back", layout.back, Glyph.UP, tr(parent), enabled = !list.root || typing) { back() }
        val directory = if (list.folder.isEmpty()) tr("assetbrowser.models2") else tr("assetbrowser.models") + list.folder
        iconButton("assets.home", layout.home, Glyph.FOLDER, tr("assetbrowser.home") + "  " + directory,
            enabled = !list.root || typing) { navigate("") }
        iconButton("assets.refresh", layout.refresh, Glyph.REFRESH, tr("assetbrowser.refresh"), shortcut = "F5",
            enabled = library.inventory.isDone) { action(KEY_F5) }
        val eye = if (showPreview) Glyph.VISIBILITY else Glyph.HIDDEN
        iconButton("assets.preview", layout.toggle, eye, tr("preview"), shortcut = "P", selected = showPreview) { action(KEY_P) }
        val filter = when (list.only) {
            AssetKind.MODEL -> Glyph.MODEL
            AssetKind.IMAGE -> Glyph.PALETTE
            AssetKind.FILE -> Glyph.SCRIPT
            null -> Glyph.HIERARCHY
        }
        iconButton("assets.filter", layout.filter, filter, tr("assetbrowser.filter") + "  " + filterLabel(list.only)) {
            filters(layout.filter)
        }
        iconButton("assets.sort", layout.sort, Glyph.SORT, tr("sort") + "  " + sortLabel(list.order, list.reverse)) {
            sorting(layout.sort)
        }
        iconButton("assets.options", layout.options, Glyph.MORE, tr("settings")) { options(layout.options) }
        searchField("assets.search", layout.search, search.value, search.takeIf { typing }, tr("search"),
            showPlaceholder = false, onClear = {
                search.box.value = ""
                applySearch()
                typing = true
            }, onFocus = { typing = true })

        val selected = list.current
        val file = selected?.file
        fieldSurface(layout.files)
        if (showPreview) previewFrame(layout.preview)
        if (g != null) {
            preview.choose(file?.path?.takeIf { showPreview && file.kind != AssetKind.FILE }, file?.kind)
            if (showPreview) clipped(layout.stage) {
                val area = layout.stage
                when {
                    selected == null -> Unit
                    file == null -> glyph(Glyph.FOLDER, area)
                    file.kind == AssetKind.FILE -> caption(tr("assetbrowser.no_preview"), area, theme.muted, Align.CENTER)
                    else -> preview.draw(c, area)
                }
            }
        }
        clipped(layout.content) { entries(c, layout) }
        if (error.isNotEmpty()) {
            caption(error, layout.error, theme.error, Align.CENTER, fit = true)
        } else if (selected == null) {
            val label = if (library.inventory.isDone) "assetbrowser.no_matches" else "assetbrowser.reading"
            caption(tr(label), layout.content, theme.muted, Align.CENTER, fit = true)
        }
        if (g != null) list.markPresented()
    }

    private fun entries(c: EditorCanvas, layout: AssetBrowserLayout) = with(c) {
        list.layout(layout.columns, layout.lines)
        if (g != null) tiles.update(list, grid, showPreview)
        for (i in list.first until list.end) {
            val entry = list.rows[i]
            val cell = layout.cell(i - list.first)
            val id = "asset$i"
            val over = hit(id, cell, entry.path, focusable = false, tip = true) {
                typing = false
                error = ""
                val pending = queryAt != 0L
                val target = if (pending) {
                    applySearch()
                    list.rows.indexOfFirst { it.path == entry.path }
                } else i
                if (list.click(target, state.doubleClick && !pending)) pick()
            }
            if (g == null) continue
            val file = entry.file
            val selected = entry === list.current
            val color = buttonFace(id, cell, over, enabled = true, selected = selected, listItem = true)
            val icon = when (file?.kind) {
                null -> Glyph.FOLDER
                AssetKind.MODEL -> Glyph.MODEL
                else -> null
            }
            val label = layout.label(cell, icon != null)
            val square = layout.image(cell)
            if (!grid) {
                if (icon != null) glyph(icon, square, color)
                caption(rowNames[i], label, color)
                continue
            }
            caption(file?.name ?: entry.label, label, color, Align.CENTER)
            val renderer = if (showPreview && selected) preview.takeIf { it.available } else file?.let(tiles::renderer)
            tiles.draw(c, renderer, square)
            if (renderer?.available == true) continue
            if (icon != null) {
                glyph(icon, square, color)
                continue
            }
            val kind = if (file?.kind == AssetKind.IMAGE) tr("assetbrowser.textures")
                else file?.name?.substringAfterLast('.', "").orEmpty()
            compact(kind, square, if (selected) color else theme.muted)
        }
    }

    private fun filterLabel(kind: AssetKind?) = when (kind) {
        null -> tr("all")
        AssetKind.MODEL -> tr("assetbrowser.only_models")
        AssetKind.IMAGE -> tr("assetbrowser.only_textures")
        AssetKind.FILE -> tr("assetbrowser.only_other")
    }

    private fun filters(at: Box) {
        if (typing) action(KEY_F1)
        val choices = listOf(null, AssetKind.MODEL, AssetKind.IMAGE, AssetKind.FILE)
        editor.menu(at, initial = choices.indexOf(list.only)) {
            for (kind in choices) {
                val shortcut = when (kind) {
                    null -> ""
                    AssetKind.MODEL -> "M"
                    AssetKind.IMAGE -> "I"
                    AssetKind.FILE -> "T"
                }
                add(Popup.Entry(filterLabel(kind), shortcut) { list.filterBy(kind) })
            }
        }
    }

    private fun sortLabel(order: AssetList.Order, descending: Boolean) =
        tr("sort.${order.name.lowercase()}") + "  " + tr(if (descending) "descending" else "ascending")

    private fun sorting(at: Box) {
        if (typing) action(KEY_F1)
        val initial = list.order.ordinal * 2 + if (list.reverse) 1 else 0
        editor.menu(at, initial = initial) {
            for (order in AssetList.Order.entries) for (descending in listOf(false, true)) {
                add(Popup.Entry(sortLabel(order, descending)) { list.sortBy(order, descending) })
            }
        }
    }

    private fun options(at: Box) {
        if (typing) action(KEY_F1)
        editor.menu(at) {
            add(Popup.Entry(tr("assetbrowser.flat"), "D", checked = { list.flat }) { action(KEY_D) })
            add(Popup.Entry(tr("assetbrowser.grid"), "G", checked = { grid }) { action(KEY_G) })
            add(Popup.Entry(tr("preview.size") + " −", "−") { action(KEY_MINUS) })
            add(Popup.Entry(tr("preview.size") + " +", "+") { action(KEY_EQUALS) })
            add(Popup.Entry(tr("folder.open"), "O") { action(KEY_O) })
            add(Popup.Entry(tr("assetbrowser.clear_binding"), "Delete", icon = Glyph.REMOVE) { action(KEY_DELETE) })
        }
    }

    override fun close() {
        typing = false
        tiles.close()
        preview.close()
    }
}

private class AssetTiles(private val world: EditorSession) : AutoCloseable {
    private companion object {
        const val MAX_BYTES = 12L * 1024 * 1024
        const val MAX_VISIBLE = 8
        const val MAX_LOADING = 2
    }

    private val visible = LinkedHashMap<AssetFile, AssetPreview>()
    private var first = -1
    private var stableAt = 0L
    private var loading = 0
    private var uploaded = false

    fun update(list: AssetList, grid: Boolean, preview: Boolean) {
        if (!grid) {
            if (visible.isNotEmpty()) close()
            return
        }
        if (first != list.first) {
            first = list.first
            stableAt = System.nanoTime() + 180_000_000L
        }
        val iterator = visible.iterator()
        while (iterator.hasNext()) {
            val (asset, tile) = iterator.next()
            if (preview && asset == list.current?.file || (first until list.end).none { list.rows[it].file == asset }) {
                tile.close()
                iterator.remove()
            }
        }
        loading = visible.values.count { it.busy }
        uploaded = false
    }

    fun renderer(file: AssetFile): AssetPreview? {
        visible[file]?.let { return it }
        if (file.kind == AssetKind.FILE || file.size > MAX_BYTES ||
            visible.size >= MAX_VISIBLE || System.nanoTime() < stableAt) return null
        val tile = AssetPreview(world)
        tile.choose(file.path, file.kind)
        visible[file] = tile
        return tile
    }

    fun draw(c: EditorCanvas, tile: AssetPreview?, box: Box) {
        if (tile == null) return
        val ready = tile.available
        val busy = tile.busy
        if (!ready && (uploaded || !busy && loading >= MAX_LOADING)) return
        tile.draw(c, box, compact = true, animate = false)
        if (!ready && tile.available) uploaded = true
        if (!busy && tile.busy) loading++
    }

    override fun close() {
        first = -1
        visible.values.forEach(AssetPreview::close)
        visible.clear()
    }
}

internal class AssetPreview(private val world: EditorSession, private val picker: Boolean = false) : AutoCloseable {
    @Volatile private var file: String? = null
    private var kind: AssetKind? = null
    private var changed = 0L
    private var task: CompletableFuture<Model>? = null
    private var renderer: ModelRenderer? = null
    private var error: String? = null
    private var details: List<String> = emptyList()
    private var issues: String? = null

    fun isDocument(path: String) = path == file && details.isNotEmpty()

    fun choose(path: String?, kind: AssetKind?) {
        if (path == file && this.kind == kind) return
        close()
        file = path
        this.kind = kind
        changed = System.nanoTime()
        if (picker && path != null && kind == AssetKind.IMAGE) request(path, kind)
    }

    private fun request(path: String, kind: AssetKind) {
        val appearance = when (kind) {
            AssetKind.MODEL -> Appearance(model = path)
            AssetKind.IMAGE -> Appearance(texture = path, unlit = true)
            AssetKind.FILE -> return
        }
        val format = world.format
        task = world.library.background {
            if (path != file) throw CancellationException()
            world.library.load(appearance, format)
        }
    }

    val busy get() = task != null
    val available get() = renderer != null
    fun draw(c: EditorCanvas, bounds: Box, compact: Boolean = false, animate: Boolean = true) {
        if (bounds.empty) return
        val selected = file ?: return
        val graphics = c.g ?: return
        val kind = kind ?: return
        val elapsed = System.nanoTime() - changed
        if (elapsed < kind.previewDelay(picker)) return
        val seconds = elapsed * 1e-9f
        if (!compact && seconds >= .17f && renderer == null && details.isEmpty() && error == null && task?.isDone != true) {
            c.caption(tr("loading"), bounds, theme.muted, Align.CENTER)
        }
        if (renderer == null && error == null && details.isEmpty()) {
            val future = task
            if (future == null) {
                request(selected, kind)
                return
            }
            if (!future.isDone) return
            task = null
            try {
                future.join().use { model ->
                    issues = model.issueSummary()
                    if (model.isRenderable) renderer = ModelRenderer.upload(model)
                    else details = model.documentLines()
                }
            } catch (ex: Exception) {
                error = generateSequence<Throwable>(ex) { it.cause }.last().message.orEmpty().ifEmpty { tr("assetbrowser.preview_failed") }
            }
        }
        if (compact && renderer == null) return
        val line = minOf(bounds.h, maxOf(23, c.view.span(10)))
        val area = if (compact || issues == null) bounds else bounds.row(0, bounds.h - line - 2)
        error?.let { c.caption(it, area.inset(8, 0), theme.error, Align.CENTER) }
        if (!compact) issues?.let { c.caption(it, bounds.row(bounds.h - line, line), theme.focus, Align.CENTER, 1.45f) }
        if (details.isNotEmpty()) {
            val count = minOf(details.size, area.h / line)
            val first = (area.h - count * line) / 2
            for (i in 0 until count) {
                c.caption(details[i], area.row(first + i * line, line).inset(9, 0),
                    if (i == 0) theme.text else theme.muted, Align.CENTER)
            }
            return
        }
        val loaded = renderer ?: return
        if (area.empty) return
        if (kind == AssetKind.IMAGE) {
            val id = loaded.texture(0)
            val texture = world.client.textureManager.getTexture(id).textureView()
            val b = area.fitTexture(texture.getWidth(0), texture.getHeight(0))
            graphics.blit(GuiPipeline.TEXTURED, id, b.x, b.y, 0f, 0f, b.w, b.h, b.w, b.h)
        } else {
            if (animate && loaded.state.animations.isNotEmpty()) loaded.state.animate(0, seconds, true)
            val square = area.centeredSquare(area.w)
            graphics.model(loaded, square.x, square.y, square.w, square.h) {
                transform.rotateX(0.28f).rotateY(if (animate) seconds * 0.55f else .65f)
            }
        }
    }

    override fun close() {
        task?.thenAccept(Model::close)
        task = null
        renderer?.close()
        renderer = null
        details = emptyList()
        issues = null
        error = null
        file = null
        kind = null
    }
}
