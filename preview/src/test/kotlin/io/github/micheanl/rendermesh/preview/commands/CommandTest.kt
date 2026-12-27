package io.github.micheanl.rendermesh.preview.commands

import io.github.micheanl.rendermesh.preview.playback.*
import io.github.micheanl.rendermesh.preview.scene.*
import java.nio.file.Files

internal fun commandChecks() {
    val ready = Appearance(model = "rig.glb", variant = "red")
    check(ready.sameModel(ready.copy(texture = "rig.png")))
    check(!ready.sameModel(ready.copy(variant = "blue")))
    check(!ready.sameModel(Appearance(model = "other.glb")))
    check(!ready.sameModel(null))
    val edits = setOf(
        "add", "replace", "select", "move", "set", "position", "rotate", "scale", "reset", "duplicate", "delete",
        "rename", "group", "ungroup", "hide", "show", "shadow", "collision",
    )
    val objects = setOf("material", "texture", "physics", "body", "joint", "cloth")
    val controls = setOf("save", "reopen", "recover", "replay", "copy", "cut", "paste", "debug", "macro", "script")
    check(commands.keys == edits + objects + controls)
    for (name in edits + objects) check(Invocation(name, listOf("x")).batchEdit) { name }
    for (name in controls) check(!Invocation(name, listOf("x")).batchEdit) { name }
    val mixed = parseCommands("move x 1; replay stop; texture base 'graph.png'; macro play 'animation'")
    check(mixed.map { it.batchEdit } == listOf(true, false, true, false))
    check(!parseCommands("help; workspace animation; graph reset; key list; repeat 2 'move x 5'").any { it.batchEdit })
    check(parseCommands("replay play 'graph'; macro play 'animation'").map { it.args.last() } == listOf("graph", "animation"))
    val names = listOf("城堡 #1", "one;two", "a\\b", "a\"b", "tab\there", "😀", "Bob's house", "a\nb", "")
    for (spec in commands.values) {
        val plain = Invocation(spec.name)
        val quoted = Invocation(spec.name, names)
        val sequence = "/${spec.name.uppercase()}; ${quoted.text}\r\n${plain.text}"
        check(parseCommands(sequence) == listOf(plain, quoted, plain))
    }
    check(parseCommands("save;".repeat(256)).size == 256)
    check(parseCommands("x".repeat(16384)).single().name.length == 16384)
    val broken = "rename '名称'; add \"missing"
    val failure = runCatching { parseCommands(broken) }.exceptionOrNull()
    check(failure is CommandSyntax && failure.offset == broken.indexOf('"'))
    check(parseCommands("  /MOVE y -1.25; rotate x 90\nselect 'A B'").map { it.name } == listOf("move", "rotate", "select"))
    check(parseCommands("add \"a b; c.glb\"").single().args == listOf("a b; c.glb"))
    check(parseCommands(" ; \n ").isEmpty())
    for (bad in listOf("rename 'open", "move x 2; add \"open", "save ".repeat(4097), "save;".repeat(257))) {
        check(runCatching { parseCommands(bad) }.isFailure)
    }
}

internal fun editCommandChecks() {
    val processor = SceneCommands(10, false, image = { it }) { path, type ->
        Placement(category = type ?: Category.WORLD, look = Appearance(model = path))
    }
    fun run(edit: SceneEdit, line: String) = processor.execute(edit, parseCommands(line))
    val axes = SceneEdit(emptyList())
    run(axes, "add cube; duplicate; select all; set range 42; set rx 23; set sy 2.5; set z -18")
    for (row in axes.entries) {
        check(row.values[9] == 42.0 && row.enabled)
        check(row.values[6] == 23.0 && row.values[4] == 2.5 && row.z == -18.0)
    }
    check(axes.entries.none { it.motion.animated })
    val x = listOf(FramePoint(0, 0.0), FramePoint(24, 12.0))
    val turn = FramePoint(12, 45.0, Interpolation.BEZIER, incoming = -.5, outgoing = .5)
    val motion = Motion(channels = mapOf(0 to x, 8 to listOf(turn)))
    val animated = SceneEdit(listOf(Placement(1, motion = motion)), listOf(1L))
    val atFrame = SceneCommands(12, true) { _, _ -> error("unexpected add") }
    atFrame.execute(animated, parseCommands("set x 30; set rz 0.125; set sy 2"))
    val changed = checkNotNull(animated[1])
    check(changed.motion.channels.keys == setOf(0, 8) && changed.values[4] == 2.0)
    check(changed.motion.channels[0] == listOf(x.first(), FramePoint(12, 30.0), x.last()))
    check(changed.motion.channels[8] == listOf(turn.copy(value = .125)))
    mutedEdits()
    for (bad in listOf("range -1", "range 1000001", "sy 0", "rx NaN", "q 1", "x", "visibility 1", "x 0 1")) {
        check(runCatching { run(axes, "set $bad") }.isFailure) { bad }
    }
    val edit = SceneEdit(emptyList())
    run(edit, "add 'assets/Fox 1.glb'; rename Tower; position -3.25 2 1; group town/west; duplicate 3 2 0 0")
    check(edit.selection.toList() == listOf(2L, 3L, 4L))
    check(edit[4]?.x == 2.75 && edit[4]?.look?.model == "assets/Fox 1.glb")
    run(edit, "select @town; rotate y 90; move z 3 local; scale 2; scale z 0.25")
    check(edit.selection.size == 4)
    for ((i, item) in edit.entries.withIndex()) {
        check(kotlin.math.abs(item.x - (i * 2 - 0.25)) < 1e-10)
        check(kotlin.math.abs(item.z - 1.0) < 1e-10)
        check(item.values[3] == 2.0 && item.values[5] == 0.5)
    }
    run(edit, "select #1 #3; select invert; hide; collision off; shadow off; ungroup")
    check(edit.selection.toList() == listOf(2L, 4L))
    check(edit[1]?.enabled == true && edit[4]?.enabled == false && edit[4]?.shadows == false && edit[4]?.group == "")
    for (s in listOf("select Tower", "select #999", "move 3", "scale -1", "rotate w 12", "move x NaN",
        "position 1 2 Infinity", "scale 0", "duplicate 0", "duplicate 1025", "group a//b", "delete *", "show #2")) {
        check(runCatching { run(edit, s) }.isFailure) { s }
    }
    run(edit, "select @town/west; delete")
    check(edit.values.keys.toList() == listOf(2L, 4L))
    for (removed in listOf("animation speed 0.5", "graph reset", "key set x 0 5", "frame 0", "bone reset all", "morph clear")) {
        check(runCatching { run(edit, removed) }.exceptionOrNull() is IllegalArgumentException) { removed }
    }
    run(edit, "select all; material roughness 0.35; material metallic 0.7; physics gravity -5; texture base 'graph blue.png'")
    for (item in edit.entries) {
        val patch = item.materials.patches.getValue("")
        check(patch.roughness == .35f && patch.metallic == .7f)
        check(item.simulation.gravity == -5.0 && item.look.texture == "graph blue.png" && item.motion.channels.isEmpty())
    }
    check(!Invocation("physics", listOf("step")).objectEdit && !Invocation("body", listOf("list")).objectEdit)
    check(Invocation("physics", listOf("wind", "0", "0", "1")).objectEdit)
    val existing = Placement(1, motion = Motion(mapOf(0 to listOf(FramePoint(0, 0.0)))))
    val recorded = SceneEdit(listOf(existing), listOf(1L))
    SceneCommands(12, false) { _, _ -> error("unexpected add") }.execute(recorded, parseCommands("move x 4"))
    val key = checkNotNull(recorded[1])
    check(key.x == 0.0 && key.axisValue(0, 0) == 0.0 && key.axisValue(0, 12) == 4.0)
    val locked = key.copy(motion = key.motion.copy(locked = setOf(Track.POSITION)))
    check(runCatching { run(SceneEdit(listOf(locked), listOf(1L)), "move x 2") }.isFailure)
    for (i in 1..64) {
        val original = Placement(1)
        original.setProperty(0, -i / 3.0)
        val next = original.copyForEdit()
        next.setProperty(0, original.x + i / 4.0)
        val dragged = original.copyForEdit()
        dragged.applyGesture(original, next, Tool.MOVE, 0, false)
        val typed = SceneEdit(listOf(original), listOf(1L))
        run(typed, "move x ${i / 4.0} world")
        check(typed[1].sameAs(dragged))
        check(typed[1]?.x == next.x)
    }
}

private fun mutedEdits() {
    val root = Files.createTempDirectory("rendermesh-muted")
    try {
        val path = root.resolve("scene.json")
        val motion = Motion(
            channels = mapOf(
                0 to listOf(FramePoint(0, 100.0), FramePoint(12, 50.0)),
                1 to listOf(FramePoint(0, 200.0)),
                9 to listOf(FramePoint(12, 1.0, Interpolation.STEP)),
            ),
            muted = setOf(Track.POSITION, Track.VISIBILITY),
        )
        val scene = SceneDocument(path)
        scene.transaction("Load") {
            add(Placement(motion = motion).apply { moveTo(3.0, 8.0, 0.0) }.withPlacementOrigin())
        }
        val commands = SceneCommands(12, false) { _, _ -> error("unexpected add") }
        scene.transaction("Edit") {
            commands.execute(this, parseCommands("move x 2.5; hide"))
            snapTo(1, 1.25, 12)
        }
        fun verify(item: Placement) {
            check(item.motion == motion)
            check(item.x == 5.5 && item.y == 1.25 && !item.enabled && item.placementOrigin?.y == 1.25)
            for (frame in listOf(0, 12, 25)) {
                check(item.axisValue(0, frame) == 5.5 && item.axisValue(9, frame) == 0.0)
                val pose = item.copyForEdit()
                item.motion.apply(item, pose, frame.toDouble())
                check(pose.x == 5.5 && pose.y == 1.25 && !pose.enabled)
            }
        }
        verify(scene.entries.getValue(1L))
        scene.save(true)
        val loaded = SceneDocument(path).apply { load() }
        verify(loaded.entries.getValue(1L))
        val locked = loaded.entries.getValue(1L).copy(motion = motion.copy(locked = motion.muted))
        for (axis in listOf(0, 9)) check(runCatching { locked.writeAxis(axis, 1.0, 12) }.isFailure)
    } finally {
        root.toFile().deleteRecursively()
    }
}
