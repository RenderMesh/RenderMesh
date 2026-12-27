package io.github.micheanl.rendermesh.preview.ui

import io.github.micheanl.rendermesh.preview.commands.Command
import io.github.micheanl.rendermesh.preview.commands.Keymap
import javax.imageio.ImageIO
import kotlinx.serialization.json.Json

internal fun keycapChecks() {
    val stream = checkNotNull(Keymap::class.java.getResourceAsStream("/assets/rendermesh_preview/controls/keybindings.json"))
    val defaults = stream.bufferedReader().use { Json.decodeFromString<Map<String, List<String>>>(it.readText()) }
    check(defaults.keys == Command.entries.map { it.id }.toSet())
    val shortcuts = defaults.values.flatten() + listOf(
        "Ctrl+Shift+Tab", "key.keyboard.enter", "Alt+key.keyboard.down", "Esc", "Space", "↑", "←", "→",
        "Ctrl++", "+", "−", "CTRL+ALT+SHIFT+KEYPAD.ENTER", "CTRL+PAGE.DOWN", "key.keyboard.right.control",
    )
    for (key in shortcuts) {
        val chord = checkNotNull(KeyChord.parse(key)) { key }
        check(chord.keys == KeyChord.parse(key.uppercase())?.keys)
        check(chord === KeyChord.parse(key))
        checkKeycapBounds(chord)
    }
    fun names(key: String) = checkNotNull(KeyChord.parse(key)).keys.map { it.name }
    for (command in Command.entries) {
        check(KeyChord.parse(Keymap.label(command, emptyMap())) != null) { command }
        val custom = Keymap.label(command, mapOf(command.id to "alt+shift+key.keyboard.right"))
        check(names(custom) == listOf("alt", "shift", "right"))
    }
    for (index in 1..25) check(names("f$index") == listOf("f$index"))
    check(names("ctrl+shift+s") == listOf("ctrl", "shift", "s"))
    check(names("CTRL++") == listOf("ctrl", "plus"))
    check(names("ctrl+keypad.add") == listOf("ctrl", "keypad.add"))
    check(names("Alt+key.keyboard.page.up") == listOf("alt", "page.up"))
    check(names("key.keyboard.left.control") != names("key.keyboard.right.control"))
    check(names("keypad.period") != names("keypad.decimal"))
    check(names("keypad.1") != names("1"))
    for (invalid in listOf("", " ", "当前", "Current", "On", "Off", "1.5", "8 px", "F0", "F26", "Ctrl+",
        "Shift++a", "A+B", "Ctrl+Ctrl+S", "Ctrl+unknown", "key.keyboard.unknown", "X".repeat(100))) {
        check(KeyChord.parse(invalid) == null) { invalid }
    }
    keycapResources()
    keycapMenu()
}

private fun keycapResources() {
    val shapes = HashSet<List<Int>>()
    check(Keycap.all.size == 253)
    for ((name, key) in Keycap.all) {
        check(KeyChord.parse("key.keyboard.$name")?.keys?.single() === key)
        val path = "/assets/rendermesh_preview/textures/gui/sprites/${key.sprite}.png"
        val png = checkNotNull(Keycap::class.java.getResourceAsStream(path)) { path }.use(ImageIO::read)
        check(png.width == key.width && png.height == Keycap.HEIGHT) { path }
        val pixels = png.getRGB(0, 0, png.width, png.height, null, 0, png.width).toList()
        check(pixels.all { it ushr 24 == 0 || it ushr 24 == 255 })
        check(pixels.any { it == 0xff202124.toInt() }) { "Empty legend $name" }
        check(shapes.add(pixels)) { "Indistinguishable key $name" }
    }
}

private fun checkKeycapBounds(chord: KeyChord) {
    for (scale in 1..3) {
        val view = Viewport(1400, 900, 900, guiScale = scale)
        for (extra in -1..2) for (height in listOf(13, 14, 16, 23, 24, 30)) {
            val row = Box(18, 9, chord.width + extra, height)
            var count = 0
            var end = -1
            val drawn = chord.place(view, row) { key, cap ->
                check(cap.x >= view.pixel(row.x) && cap.right <= view.pixel(row.right))
                check(cap.y >= view.pixel(row.y) && cap.bottom <= view.pixel(row.bottom))
                check(cap.w % key.width == 0 && cap.h % Keycap.HEIGHT == 0 && cap.w / key.width == cap.h / Keycap.HEIGHT)
                if (count > 0) check(cap.x - end == 2 * (cap.h / Keycap.HEIGHT))
                check(key === chord.keys[count++])
                end = cap.right
            }
            check(drawn == (view.pixels(row).w >= chord.width && view.pixels(row).h >= Keycap.HEIGHT))
            check(count == if (drawn) chord.keys.size else 0)
        }
    }
}

private fun keycapMenu() {
    val keys = listOf("ctrl+s", "ctrl+shift+s", "ctrl+alt+shift+keypad.enter", "ctrl+alt+shift+keypad.clear.entry")
    val entries = List(31) { Popup.Entry("Action $it", keys[it % keys.size]) {} }
    val popup = Popup("Project", Box(8, 24, 28, 28), entries)
    for (height in listOf(480, 720, 900, 1080, 1200, 1600, 2160)) for (view in gameViews(height * 16 / 9, height)) {
        val layout = popup.layout(view)
        check(layout.page < entries.size && layout.listBackground.w == layout.panel.w)
        for ((i, entry) in entries.withIndex()) {
            val chord = checkNotNull(entry.keys)
            val row = layout.row(i % layout.page)
            val width = chord.widthIn(view)
            check(width + PopupLayout.LABEL_SPACE <= row.w)
            val area = row.inset(7, 1).right(width + 6)
            check(chord.place(view, area) { _, cap ->
                check(cap.y > view.pixel(layout.listBackground.y + 4) && cap.bottom < view.pixel(layout.listBackground.bottom - 9))
                check(cap.right <= view.pixel(layout.list.right))
            }) { "Incomplete keys at ${height}px, density ${view.density}, $area" }
        }
    }
}
