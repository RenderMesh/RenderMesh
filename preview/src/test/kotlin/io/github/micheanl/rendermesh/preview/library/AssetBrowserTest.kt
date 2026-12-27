package io.github.micheanl.rendermesh.preview.library

import io.github.micheanl.rendermesh.preview.ui.Box
import io.github.micheanl.rendermesh.preview.ui.gameViews
import io.github.micheanl.rendermesh.preview.ui.gridColor
import io.github.micheanl.rendermesh.preview.ui.previewGrid
import kotlin.math.abs
import kotlin.random.Random

internal fun assetBrowserTest() {
    drawerTransition()
    assetPickerBounds()
    scaledControls()
    drawerMotion()
    pickerTransitions()
    confirmPresentedAsset()
    pickerSearchAndSort()
    pickerRowLabels()
    pickerScroll()
    val files = listOf(
        AssetFile("a/Room.obj", AssetKind.MODEL, 8, 3),
        AssetFile("a/Broom.glb", AssetKind.MODEL, 1, 4),
        AssetFile("a/深处/细节.obj", AssetKind.MODEL, 4, 2),
        AssetFile("a/深处/贴图.png", AssetKind.IMAGE, 3, 1),
        AssetFile("a2/Room.obj", AssetKind.MODEL, 7, 5),
        AssetFile("text/data.txt", AssetKind.FILE, 1, 2),
    )
    val list = AssetList(AssetKind.MODEL)
    list.load(files)
    list.layout(1, 15)
    check(list.root && list.current?.path == "a")
    check(list.rows.map { it.label } == listOf("a/", "a2/"))
    list.move(-1)
    check(list.index == 0)
    list.search("Broom")
    check(list.current?.file == files[1])
    list.navigate("a")
    check(list.rows.map { it.label } == listOf("深处/", "Broom.glb", "Room.obj"))
    check(list.query.isEmpty() && list.current?.path == "a/深处")
    list.select(2)
    list.navigate("")
    check(list.root && list.current?.path == "a")
    list.navigate("a")
    check(list.index == 0)
    list.navigate("a/深处")
    check(list.current?.file == files[2])
    list.load(files.take(2))
    check(list.root)
    list.load(files)
    list.navigate("a/深处")
    list.navigate("a")
    check(list.current?.path == "a/深处")
    list.search("  a:room  ")
    check(list.current?.file == files[0] && list.rows.size == 1)
    list.search("深处\\细")
    check(list.current?.file == files[2])
    list.toggle(AssetKind.IMAGE)
    check(list.current == null && list.index == -1)
    list.search("")
    list.flatten()
    check(list.current?.file == files[3])
    list.toggle(AssetKind.MODEL)
    check(list.rows.map { it.file }.toSet() == files.take(3).toSet())
    list.select(1)
    val selected = list.current
    list.cycleOrder()
    check(list.current == selected && list.rows.first().file == files[1])
    list.cycleOrder()
    check(list.rows.map { it.file?.size } == listOf(1L, 4L, 8L))
    list.reverseOrder()
    check(list.rows.map { it.file?.size } == listOf(8L, 4L, 1L))
    list.cycleOrder()
    check(list.rows.map { it.file?.modified } == listOf(4L, 3L, 2L))
    check(list.current == selected)
    list.load(files.filterNot { it == selected?.file })
    check(list.index == 0 && list.current != selected)
    list.load(emptyList())
    check(list.folder.isEmpty() && list.first == 0 && list.end == 0 && list.current == null)

    val random = Random(141)
    val entries = List(103) { AssetFile("$it.glb", AssetKind.MODEL, 12, 1) }
    repeat(2_000) {
        when (random.nextInt(4)) {
            0 -> list.load(entries.take(random.nextInt(entries.size + 1)))
            1 -> list.layout(random.nextInt(1, 9), random.nextInt(1, 24))
            2 -> list.scrollBy(random.nextInt(-100, 101))
            3 -> list.select(random.nextInt(-20, 121))
        }
        check(list.first % list.columns == 0 && list.end <= list.rows.size)
        if (list.rows.isEmpty()) check(list.current == null)
        else check(list.index in list.first until list.end && list.current?.file != null)
    }
    for (box in listOf(Box(0, 0, 64, 64), Box(481, 27, 327, 531))) {
        for ((w, h) in listOf(1 to 1, 1024 to 16, 10 to 91, 61 to 23, 1 to 8192)) {
            val image = box.fitTexture(w, h)
            check(!image.empty && image.intersect(box) == image)
            check(image.cx == box.cx && image.cy == box.cy)
            check(image.w == box.w || image.h == box.h)
            check(abs(image.w * h - image.h * w) <= maxOf(w, h))
        }
    }
}

private fun pickerTransitions() {
    val files = buildList {
        for (dir in listOf("aestus", "armorhud", "astar", "example")) {
            add(AssetFile("$dir/mesh.obj", AssetKind.MODEL, 1, 1))
        }
        for (dir in listOf("collision", "cube", "lod", "seq", "symbol")) {
            add(AssetFile("he/$dir/mesh.obj", AssetKind.MODEL, 1, 1))
        }
        add(AssetFile("he/test/textures/color.png", AssetKind.IMAGE, 1, 1))
        add(AssetFile("he/test/test1(2).glb", AssetKind.MODEL, 1, 1))
        add(AssetFile("he/test/1.mtl", AssetKind.IMAGE, 1, 1))
        add(AssetFile("he/alpha.png", AssetKind.IMAGE, 1, 1))
    }
    fun open(kind: AssetKind): AssetList {
        val list = AssetList(kind)
        list.load(files)
        check(list.root && list.index == 0)
        list.select(4)
        check(list.current?.path == "he")
        list.navigate(checkNotNull(list.current).path)
        check(list.folder == "he" && list.current?.path == "he/collision")
        list.select(5)
        check(list.current?.path == "he/test")
        return list
    }
    val model = open(AssetKind.MODEL)
    model.navigate(checkNotNull(model.current).path)
    check(model.folder == "he/test" && model.current?.path == "he/test/textures")
    model.move(1)
    check(model.current?.label == "test1(2).glb")
    val image = open(AssetKind.IMAGE)
    image.move(1)
    check(image.current?.label == "alpha.png")
    image.move(-1)
    check(image.current?.file == null)
    image.navigate(checkNotNull(image.current).path)
    check(image.folder == "he/test" && image.current?.label == "textures/")
    check(!image.click(0, doubleClick = false))
    check(!image.click(1, doubleClick = true) && image.current?.label == "1.mtl")
    check(!image.click(1, doubleClick = true))
    image.markPresented()
    check(image.click(1, doubleClick = true))
    check(!image.click(42, doubleClick = true) && image.current?.label == "1.mtl")
    image.navigate("")
    check(image.root && image.current?.path == "he")
    image.navigate("")
    check(image.root)
    image.navigate("he/test")
    image.search("1.mtl")
    val reopened = AssetList(AssetKind.IMAGE)
    reopened.load(files)
    check(reopened.root && reopened.query.isEmpty() && reopened.index == 0 && reopened.current?.path == "aestus")
}

private fun confirmPresentedAsset() {
    val files = listOf("alpha.obj", "beta.obj", "gamma.obj").map { AssetFile(it, AssetKind.MODEL, 4, 1) }
    val list = AssetList(AssetKind.MODEL)
    list.load(files)
    check(list.confirmed == null)
    list.markPresented()
    check(list.confirmed?.file == files[0])
    list.search("beta")
    check(list.index == 0 && list.current?.file == files[1] && list.confirmed == null)
    check(!list.click(0, doubleClick = true))
    list.markPresented()
    check(list.confirmed?.file == files[1] && list.click(0, doubleClick = true))

    list.search("")
    check(list.confirmed == null)
    list.markPresented()
    list.move(1)
    check(list.current?.file == files[1] && list.confirmed == null)
    list.markPresented()
    list.load(files.drop(1))
    check(list.index == 0 && list.confirmed?.file == files[1])
    list.load(files.takeLast(1))
    check(list.index == 0 && list.current?.file == files[2] && list.confirmed == null)
    check(!list.click(0, doubleClick = true))
    list.markPresented()
    check(list.confirmed?.file == files[2])
    list.load(listOf(files[2].copy(modified = 2)))
    check(list.confirmed == null)
    list.load(emptyList())
    check(list.confirmed == null)
}

private fun pickerSearchAndSort() {
    val files = listOf(
        AssetFile("props/Torch.glb", AssetKind.MODEL, 8, 1),
        AssetFile("props/Torch.png", AssetKind.IMAGE, 6, 2),
        AssetFile("props/torch.obj", AssetKind.MODEL, 2, 3),
        AssetFile("props/notes.txt", AssetKind.FILE, 1, 4),
        AssetFile("props/布料/织物.png", AssetKind.IMAGE, 9, 5),
        AssetFile("buildings/Tower.glb", AssetKind.MODEL, 4, 6),
    )
    val list = AssetList(AssetKind.MODEL)
    list.load(files)
    check(list.rows.map { it.path } == listOf("buildings", "props"))
    list.sortBy(AssetList.Order.NAME, true)
    check(list.rows.map { it.path } == listOf("props", "buildings") && list.index == 1)
    list.navigate("props")
    list.search("torch")
    list.select(1)
    list.markPresented()
    list.filterBy(null)
    list.sortBy(AssetList.Order.SIZE, true)
    check(list.rows.map { it.file } == listOf(files[0], files[1], files[2]))
    check(list.confirmed?.file == files[0])
    list.filterBy(AssetKind.IMAGE)
    check(list.current?.file == files[1] && list.confirmed == null)
    check(!list.click(0, doubleClick = true))
    list.markPresented()
    list.load(files.filterNot { it == files[1] })
    check(list.current == null && list.confirmed == null)
    list.load(files)

    val queries = listOf("t", "to", "ToR", "torch.", "torch.o", "torch.p", "p", "pr", "props", "props:",
        "props:t", "props:布", "布", "布料\\", "布料/织", "props/", "props/布", "x", "xy")
    for (folder in listOf("", "props")) for (kind in listOf(null) + AssetKind.entries) {
        list.navigate(folder)
        list.filterBy(kind)
        for (order in AssetList.Order.entries) for (descending in listOf(true, false)) {
            list.sortBy(order, descending)
            for (text in queries) {
                list.search(text)
                val query = text.replace('\\', '/')
                val prefix = if (folder.isEmpty()) "" else "$folder/"
                val expected = files.filter {
                    it.path.startsWith(prefix) && (kind == null || it.kind == kind) &&
                        (it.path.removePrefix(prefix).contains(query, true) || it.path.reference().contains(query, true))
                }
                check(list.rows.map { it.file }.toSet() == expected.toSet()) { "$folder $kind $query" }
                val incremental = list.rows
                list.load(files)
                check(incremental == list.rows)
            }
        }
    }
}

private fun pickerRowLabels() {
    val list = AssetList(AssetKind.MODEL)
    val labels = AssetRowNames(list)
    val files = listOf("左/小屋.glb", "右/小屋.glb", "右/花园/树.glb").map { AssetFile(it, AssetKind.MODEL, 2, 1) }
    list.load(files)
    list.layout(1, 3)
    check(labels[0] == list.rows[0].path)
    list.flatten()
    for ((index, row) in list.rows.withIndex()) {
        val file = checkNotNull(row.file)
        val name = labels[index]
        check(name.startsWith(file.name))
        if (file.name == "小屋.glb") check(name.endsWith(file.path.substringBeforeLast('/')))
        else check(name == file.name)
    }
    list.layout(1, 1)
    for (i in list.rows.indices) {
        list.select(i)
        check(labels[i] == list.current?.file?.name)
        list.markPresented()
        check(list.confirmed?.path == list.rows[i].path)
    }
    list.load(listOf(files.first().copy(path = "新目录/新模型.glb")))
    check(labels[0] == "新模型.glb")
}

private fun pickerScroll() {
    val list = AssetList(AssetKind.MODEL)
    list.load(List(31) { AssetFile("$it.glb", AssetKind.MODEL, 1, 1) })
    list.layout(4, 3)
    list.select(2)
    list.markPresented()
    list.scrollBy(3)
    check(list.first == 12 && list.index == 14 && list.confirmed == null)
    list.move(list.columns)
    check(list.index == 18)
    list.move(list.page)
    check(list.index == 30 && list.first == 20)
    list.scrollBy(-100)
    check(list.first == 0 && list.index == 10)
    list.layout(1, 4)
    check(list.first == 7 && list.end == 11)
    list.scrollBy(100)
    check(list.first == 27 && list.index == 27 && list.end == 31)
    list.search("none")
    list.scrollBy(10)
    check(list.first == 0 && list.end == 0)
}

private fun assetPickerBounds() {
    check(AssetKind.IMAGE.previewDelay(true) == 0L)
    check(AssetKind.IMAGE.previewDelay(false) > 0 && AssetKind.MODEL.previewDelay(true) > 0)
    val dimensions = listOf(320 to 240, 800 to 1200, 1920 to 1080, 3440 to 1440)
    val screens = dimensions.flatMap { (width, height) ->
        gameViews(width, height).map { it.screen }
    } + listOf(Box(62, 23, 1858, 1057), Box(4, 6, 320, 240), Box(5, 7, 256, 180))
    for (screen in screens) for (mode in 0..3) for (size in listOf(48, 64, 96, 128)) {
        val grid = mode and 1 != 0
        val preview = mode and 2 != 0
        val layout = AssetBrowserLayout(screen, grid, preview, size)
        val panel = layout.panel
        check(panel.x > screen.cx && panel.cy == screen.cy && panel.intersect(screen) == panel)
        check(panel.w <= screen.w * 2 / 5 && screen.right - panel.right == panel.y - screen.y)
        val left = listOf(layout.back, layout.home, layout.refresh, layout.toggle)
        val right = listOf(layout.filter, layout.sort, layout.options)
        val gap = layout.home.x - layout.back.right
        check(gap in 2..3 && layout.back.y == panel.y)
        check(layout.back.x == panel.x && layout.options.right == panel.right)
        for (group in listOf(left, right)) {
            check(group.all { it.y == panel.y && it.w == it.h && it.h == layout.back.h })
            check(group.zipWithNext().all { (a, b) -> b.x - a.right == gap })
        }
        check(layout.toggle.right + gap <= layout.filter.x)
        check(layout.search.x == panel.x && layout.search.right == panel.right)
        check(layout.back.bottom + gap == layout.search.y)
        check(layout.search.bottom + gap == if (preview) layout.preview.y else layout.files.y)
        check(layout.files.bottom == panel.bottom && layout.files.x == panel.x && layout.files.right == panel.right)
        if (preview) {
            check(layout.stage == layout.preview.inset(4) && !layout.stage.empty)
            check(layout.preview.bottom + gap == layout.files.y)
            check(layout.files.x == layout.preview.x && layout.files.w == layout.preview.w)
            val hidden = AssetBrowserLayout(screen, grid, false, size)
            check(hidden.files.y == layout.preview.y && hidden.files.bottom == layout.files.bottom)
        }
        val areas = left + right + listOf(layout.search, layout.files, layout.preview)
        check(layout.preview.empty != preview)
        for (area in areas) {
            if (area == layout.preview && !preview) continue
            check(!area.empty && area.intersect(panel) == area) { area }
            check(areas.count { !area.intersect(it).empty } == 1) { area }
        }
        check(layout.columns >= 1 && layout.lines >= 1)
        check(layout.content == layout.files.inset(4))
        val failed = AssetBrowserLayout(screen, grid, preview, size, showError = true)
        check(failed.error.y == layout.content.y && failed.error.bottom + gap == failed.content.y)
        check(failed.content.bottom == layout.content.bottom && failed.content.intersect(failed.error).empty)
        check(failed.cell(0).let { !it.empty && it.intersect(failed.content) == it })
        check(layout.cell(0).x == layout.content.x && layout.cell(layout.columns - 1).right == layout.content.right)
        if (!grid) check(layout.columns == 1)
        for (index in 0 until layout.columns * layout.lines) {
            val cell = layout.cell(index)
            check(!cell.empty && cell.intersect(layout.content) == cell)
            if (index > 0) check(cell.intersect(layout.cell(index - 1)).empty)
            val picture = layout.image(cell)
            val label = layout.label(cell, true)
            check(!picture.empty && picture.w == picture.h && picture.intersect(cell.inset(3)) == picture)
            check(!label.empty && label.intersect(cell.inset(3)) == label)
            check(label.intersect(picture).empty)
            if (grid) {
                check(picture.w == layout.thumbnail && label.h == layout.line)
                check(label.y >= picture.bottom && label.bottom <= cell.bottom - 4)
            } else {
                check(label.x >= picture.right + 4)
                check(layout.label(cell, false).x == picture.x)
            }
        }
    }
}

private fun scaledControls() {
    for ((w, h) in listOf(320 to 240, 854 to 480, 1280 to 720, 1920 to 1080, 2560 to 1600)) {
        for (view in gameViews(w, h)) {
            for (grid in listOf(false, true)) {
                val layout = AssetBrowserLayout(view.screen, grid, true, 48, view.span(14))
                fun checkIcon(box: Box) {
                    check(view.pixel(box.right) - view.pixel(box.x) >= 14)
                    check(view.pixel(box.bottom) - view.pixel(box.y) >= 14)
                }
                for (button in listOf(layout.back, layout.home, layout.refresh, layout.toggle,
                    layout.filter, layout.sort, layout.options)) {
                    check(button.w == button.h)
                    checkIcon(button.inset(3))
                }
                val area = view.pixels(layout.stage)
                val step = maxOf(8, view.pixel(10))
                var major = 0
                var minor = 0
                area.previewGrid(step) { x, y, width, height, color ->
                    val line = Box(x, y, width, height)
                    check(line.intersect(area) == line)
                    val offset = if (width == 1 && height == area.h) x - area.cx else {
                        check(height == 1 && width == area.w)
                        y - area.cy
                    }
                    check(offset % step == 0)
                    if (color == gridColor(0)) major++ else minor++
                }
                check(major >= 2 && minor > 0)
                val last = layout.columns * layout.lines - 1
                for (index in listOf(0, last)) {
                    val cell = layout.cell(index)
                    val label = layout.label(cell, true)
                    checkIcon(layout.image(cell))
                    check(view.pixel(label.bottom) - view.pixel(label.y) >= 10)
                    check(layout.content.intersect(cell) == cell)
                }
            }
        }
    }
}

private fun drawerMotion() {
    val screen = Box(18, 37, 1439, 879)
    fun drawer(open: Double) = AssetBrowserLayout(screen, true, true, 96, open = open)
    val target = drawer(1.0)
    val hidden = drawer(0.0)
    check(hidden.panel.x == screen.right && hidden.panel.intersect(screen).empty)
    check(drawer(-1.0).panel == hidden.panel && drawer(2.0).panel == target.panel)
    fun areas(d: AssetBrowserLayout) = listOf(d.panel, d.back, d.search, d.filter, d.sort, d.preview,
        d.files, d.cell(d.columns * d.lines - 1), d.stage, d.content, d.home,
        d.refresh, d.toggle, d.options)
    val settled = areas(target)
    var previous = screen.right
    for (step in 0..60) {
        val layout = drawer(step / 60.0)
        check(layout.panel.x in target.panel.x..previous)
        previous = layout.panel.x
        check(!layout.panel.contains(screen.cx.toDouble(), screen.cy.toDouble()))
        check(layout.columns == target.columns && layout.lines == target.lines)
        val offset = layout.panel.x - target.panel.x
        for ((index, area) in areas(layout).withIndex()) {
            val end = settled[index]
            check(area == end.copy(x = end.x + offset))
        }
    }
}

private fun drawerTransition() {
    val drawer = DrawerMotion()
    for (start in listOf(0L, Long.MAX_VALUE - 80_000_000L)) {
        for (cancelAt in listOf(0, 8, 64, 120, 170, 241)) {
            drawer.open(start)
            var previous = 0.0
            for (ms in 0..cancelAt) {
                val now = start + ms * 1_000_000L
                val value = drawer.progress(now)
                check(value in previous..1.0 && drawer.interactive(now) == (ms >= 170))
                previous = value
            }
            val end = start + cancelAt * 1_000_000L
            check(drawer.close(end) && !drawer.close(end + 1))
            check(drawer.progress(end) == previous)
            for (ms in 0..150) {
                val now = end + ms * 1_000_000L
                val value = drawer.progress(now)
                check(value in 0.0..previous && !drawer.interactive(now))
                if (ms >= 120) check(value == 0.0)
                previous = value
            }
        }
    }
}
