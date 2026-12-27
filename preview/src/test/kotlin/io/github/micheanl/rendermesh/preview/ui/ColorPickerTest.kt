package io.github.micheanl.rendermesh.preview.ui

import kotlin.random.Random

internal fun colorPickerChecks() {
    paletteRoundTrips()
    paletteTransitions()
    paletteBounds()
}

private fun paletteRoundTrips() {
    val rng = Random(4859)
    val presets = paletteColors.toSet()
    check(presets.size == 16)
    val values = presets + (0..255).map { it * 0x10101 } + List(2048) { rng.nextInt(0x1000000) }
    val copy = PaletteColor(0)
    for (rgb in values) {
        val color = PaletteColor(rgb)
        check(color.hex.length == 7 && color.hex.startsWith('#'))
        copy.enter(color.hex.lowercase())
        check(copy.valid && copy.rgb == rgb)
        copy.set()
        check(copy.rgb == rgb)
    }
}

private fun paletteTransitions() {
    val color = PaletteColor(0x4278de)
    color.enter(" #f8b ")
    check(color.valid && color.hex == "#FF88BB")
    color.enter("aa22Cc")
    check(color.rgb == 0xaa22cc)
    for (bad in listOf("", "0", "+12345", "#f", "#abcde", "zz33dd", "#1234567", "##123", "#ffaabbcc")) {
        color.enter(bad)
        check(!color.valid && color.rgb == 0xaa22cc)
    }
    color.select(color.original)
    check(color.valid && color.rgb == 0x4278de)
    val plane = Box(16, 29, 220, 220)
    color.set(h = 1f / 3, s = 1f, v = 1f)
    check(color.rgb == 0x00ff00)
    color.set(v = 0f)
    check(color.rgb == 0 && color.saturation == 1f)
    color.set(v = 1f)
    check(color.rgb == 0x00ff00)
    color.select(0xffffff)
    color.point(plane, 1000.0, -100.0)
    check(color.rgb == 0x00ff00)
    color.set(h = 1f)
    check(color.rgb == 0xff0000 && color.hue == 1f)
    color.point(plane, -1.0, 0.0)
    check(color.rgb == 0xffffff)
    color.point(plane, 500.0, 500.0)
    check(color.rgb == 0)
    color.point(plane, plane.cx.toDouble(), plane.cy.toDouble())
    check(color.rgb == 0x804040)
    check(color.marker(plane).cx == plane.cx && color.marker(plane).cy == plane.cy)
    color.set(h = Float.NaN)
    check(color.rgb == 0x804040 && color.original == 0x4278de)
}

private fun paletteBounds() {
    for ((width, height) in listOf(96 to 54, 256 to 144, 320 to 240, 1280 to 720, 1920 to 1080, 2560 to 1600, 3840 to 2160)) {
        for (view in gameViews(width, height)) {
            val dock = EditorLayout(view).inspector
            val swatch = dock.inner.right(90).row(0, dock.control)
            val anchored = ColorPickerLayout(view, swatch.left(dock.bounds.right - swatch.x))
            check(anchored.frame.intersect(view.screen) == anchored.frame)
            check(anchored.frame.x >= dock.bounds.right + 6)
            check(anchored.apply.w > 0 && anchored.cancel.w > 0)
            for (x in listOf(0, view.width / 2, view.width - 64)) for (y in listOf(0, view.height - 28)) {
                val anchor = Box(x, y, 64, 28)
                val layout = ColorPickerLayout(view, anchor)
                check(layout.frame.intersect(view.screen) == layout.frame)
                if (x == 0) check(layout.frame.x > anchor.right)
                if (x == view.width - 64) check(layout.frame.right < anchor.x)
                val bounds = layout.frame.panelInset()
                check(layout.plane.y == bounds.y + 5 && layout.cancel.bottom == bounds.bottom - 5)
                val controls = buildList {
                    add(layout.plane)
                    repeat(3) {
                        add(layout.channel(it))
                        add(layout.slider(it))
                    }
                    add(layout.hex)
                    add(layout.original)
                    add(layout.current)
                    add(layout.originalLabel)
                    add(layout.currentLabel)
                    repeat(16) { add(layout.chip(it)) }
                    add(layout.reset)
                    add(layout.cancel)
                    add(layout.apply)
                }
                for ((i, box) in controls.withIndex()) {
                    check(!box.empty && box.intersect(bounds) == box) { "$box outside $bounds" }
                    for (j in i + 1 until controls.size) check(box.intersect(controls[j]).empty)
                }
                val color = PaletteColor(0)
                for (s in listOf(0f, 1f)) for (v in listOf(0f, 1f)) {
                    color.set(s = s, v = v)
                    val marker = color.marker(layout.plane.inset(1))
                    check(bounds.intersect(marker) == marker)
                }
            }
        }
    }
}
