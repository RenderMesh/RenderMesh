package io.github.micheanl.rendermesh.preview.commands

import io.github.micheanl.rendermesh.preview.material.MaterialGraphs
import io.github.micheanl.rendermesh.preview.physics.SimulationSettings
import io.github.micheanl.rendermesh.preview.playback.*
import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.ui.tr
import io.github.micheanl.rendermesh.preview.viewport.SelectionOffsets
import org.joml.Quaterniond
import org.joml.Vector3d

internal val keyAxes = listOf("x", "y", "z", "sx", "sy", "sz", "rx", "ry", "rz")

internal val editSpecs = listOf(
    CommandSpec("add", "[cube | model] [world | block | item]", batch = true),
    CommandSpec("replace", "model", batch = true),
    CommandSpec("select", "all | none | invert | #id | @group | name …", batch = true),
    CommandSpec("move", "[x | y | z] Δ  [local | world]", batch = true),
    CommandSpec("set", "x|y|z|rx|ry|rz|sx|sy|sz|range value", batch = true),
    CommandSpec("position", "x y z", batch = true),
    CommandSpec("rotate", "x | y | z  degrees  [local | world]", batch = true),
    CommandSpec("scale", "[x | y | z] factor", batch = true),
    CommandSpec("reset", "[move | rotate | scale]", batch = true),
    CommandSpec("duplicate", "[count] [dx dy dz]", batch = true),
    CommandSpec("delete", "", batch = true),
    CommandSpec("rename", "name", batch = true),
    CommandSpec("group", "path", batch = true),
    CommandSpec("ungroup", "", batch = true),
    CommandSpec("hide", "", batch = true),
    CommandSpec("show", "", batch = true),
    CommandSpec("shadow", "on | off", batch = true),
    CommandSpec("collision", "on | off", batch = true),
)

internal fun Placement.axisValue(axis: Int, frame: Int): Double =
    motion.channels[axis]?.takeUnless { Track.of(axis) in motion.muted }?.evaluate(frame.toDouble(), axis) ?: property(axis)

internal fun Placement.writeAxis(axis: Int, value: Double, frame: Int): Boolean {
    require(value.isFinite() && channelValue(axis, value) == value) { tr("console.range") }
    val track = Track.of(axis)
    require(track !in motion.locked) { tr("console.locked") }
    val keyed = axis in motion.channels && track !in motion.muted
    if (keyed) motion = motion.insert(axis, frame, value) else setProperty(axis, value)
    return keyed
}

internal fun SceneEdit.setField(
    field: String, value: Double, frame: Int, relative: Boolean = false, offsets: SelectionOffsets? = null,
) {
    if (field == "range") {
        require(value in 0.0..1_000_000.0) { tr("console.range") }
        updateSelected { set(9, value) }
    } else {
        val index = keyAxes.indexOf(field)
        require(index >= 0) { tr("console.arguments", "set") }
        updateSelected {
            val origin = if (relative) offsets?.base(this, index) ?: offsetBase(index) else 0.0
            writeAxis(index, value + origin, frame)
        }
    }
}

internal fun SceneEdit.scaleProportionally(percent: Double, frame: Int) {
    require(percent in .1..100_000_000.0) { tr("console.range") }
    val reference = requireNotNull(primary?.let(::get))
    val largest = (3..5).maxOf { reference.axisValue(it, frame) }
    val factor = (percent / 100.0) / largest
    updateSelected {
        for (axis in 3..5) writeAxis(axis, axisValue(axis, frame) * factor, frame)
    }
}

internal fun SceneEdit.snapTo(id: Long, height: Double, frame: Int) {
    val item = requireNotNull(get(id))
    require(item.category != Category.ITEM)
    if (item.writeAxis(1, height, frame)) put(id, item)
    else {
        val origin = item.placementOrigin ?: PlacementOrigin(item.origin[0], height, item.origin[2])
        put(id, item.copy(placementOrigin = origin.copy(y = height)))
    }
}

internal fun SceneEdit.resetPose(frame: Int, offsets: SelectionOffsets? = null) {
    updateSelected {
        for (axis in 0..8) {
            val value = when {
                axis < 3 && category != Category.ITEM -> offsets?.base(this, axis) ?: placementOrigin?.get(axis) ?: origin[axis]
                axis in 3..5 -> 1.0
                else -> 0.0
            }
            writeAxis(axis, value, frame)
        }
        set(9, 0.0)
    }
}

private fun Placement.orientation(frame: Int) = Quaterniond().rotationYXZ(
    Math.toRadians(axisValue(7, frame)), Math.toRadians(axisValue(6, frame)), Math.toRadians(axisValue(8, frame)),
)

private fun Placement.turn(delta: Quaterniond, local: Boolean, frame: Int) {
    val rotation = orientation(frame)
    if (local) rotation.mul(delta) else rotation.premul(delta)
    val angles = rotation.normalize().getEulerAnglesYXZ(Vector3d())
    for (i in 0..2) writeAxis(6 + i, Math.toDegrees(angles.get(i)), frame)
}

private fun Placement.replaceModel(path: String) {
    if (name == "object" || name == look.model.substringAfterLast('/')) {
        name = path.substringAfterLast('/').ifBlank { "object" }.take(512)
    }
    if (look.model != path) {
        bones = emptyMap()
        materials = MaterialGraphs()
        simulation = SimulationSettings()
        motion = motion.copy(channels = motion.channels - 10 - 11)
    }
    animation = -1
    expression = -1
    morph = -1
    weight = 1f
    speed = 1.0
    look = look.copy(model = path, texture = "", glow = "", variant = null)
}

internal class SceneCommands(
    private val frame: Int, private val local: Boolean,
    private val image: (String) -> String = { throw IllegalArgumentException(it) },
    private val model: (Long) -> io.github.micheanl.rendermesh.Model? = { null },
    private val modelPath: (String) -> String = { it },
    private val create: (String, Category?) -> Placement,
) {
    fun execute(edit: SceneEdit, calls: List<Invocation>) = with(edit) {
        var work = 0L
        for (call in calls) {
            val (name, args) = call
            fun valid(ok: Boolean) = require(ok) { tr("console.usage", name, commands[name]?.usage.orEmpty()) }
            fun number(s: String) = requireNotNull(s.toDoubleOrNull()?.takeIf(Double::isFinite)) { tr("console.number", s) }
            fun axis(s: String) = listOf("x", "y", "z").indexOf(s.lowercase()).also { valid(it >= 0) }
            if (name != "select" && name != "add") require(selection.isNotEmpty()) { tr("console.select") }
            work += selection.size + 1
            require(work <= 1_000_000) { tr("console.limit") }
            when (name) {
                "add" -> {
                    valid(args.size <= 2)
                    val kind = args.getOrNull(1)?.let { word ->
                        Category.entries.firstOrNull { it != Category.DEBUG && it.name.equals(word, true) }.also { valid(it != null) }
                    }
                    val path = args.firstOrNull()?.takeUnless { it == "cube" }?.let(modelPath).orEmpty()
                    add(create(path, kind))
                }
                "replace" -> {
                    valid(args.size == 1)
                    val path = if (args.single() == "cube") "" else modelPath(args.single())
                    update(requireNotNull(primary)) { replaceModel(path) }
                }
                "select" -> {
                    valid(args.isNotEmpty())
                    val ids = linkedSetOf<Long>()
                    for (word in args) when (word.lowercase()) {
                        "all" -> ids.addAll(values.keys)
                        "none" -> ids.clear()
                        "invert" -> ids.addAll(values.keys - selection)
                        else -> {
                            val matches = when {
                                word.startsWith('@') -> values.values.filter {
                                    it.group == word.drop(1) || it.group.startsWith(word.drop(1) + "/")
                                }.map { it.id }
                                word.startsWith('#') -> listOfNotNull(word.drop(1).toLongOrNull()?.takeIf(values::containsKey))
                                else -> values.values.filter { it.name.equals(word, true) }.map { it.id }
                            }
                            require(matches.isNotEmpty()) { tr("console.missing", word) }
                            require(matches.size == 1 || word.startsWith('@')) { tr("console.ambiguous", word) }
                            ids.addAll(matches)
                        }
                    }
                    select(ids)
                }
                "set" -> {
                    valid(args.size == 2)
                    setField(args[0].lowercase(), number(args[1]), frame)
                }
                "move", "position", "scale", "rotate" -> {
                    val space = args.lastOrNull()?.lowercase()?.takeIf { it == "world" || it == "local" }
                    valid(space == null || name in listOf("move", "rotate"))
                    val useLocal = if (space == null) local else space == "local"
                    val fields = if (space == null) args else args.dropLast(1)
                    val vector = when {
                        fields.size == 3 && name != "rotate" -> Vector3d(number(fields[0]), number(fields[1]), number(fields[2]))
                        fields.size == 2 && name != "position" -> Vector3d(if (name == "scale") 1.0 else 0.0)
                            .setComponent(axis(fields[0]), number(fields[1]))
                        fields.size == 1 && name == "scale" -> Vector3d(number(fields.single()))
                        else -> throw IllegalArgumentException(tr("console.arguments", name))
                    }
                    updateSelected {
                        when (name) {
                            "rotate" -> turn(Quaterniond().rotationYXZ(Math.toRadians(vector.y), Math.toRadians(vector.x),
                                Math.toRadians(vector.z)), useLocal, frame)
                            "scale" -> for (i in 0..2) if (vector.get(i) != 1.0) {
                                writeAxis(i + 3, axisValue(i + 3, frame) * vector.get(i), frame)
                            }
                            "position" -> for (i in 0..2) writeAxis(i, vector.get(i), frame)
                            else -> {
                                val offset = if (useLocal) orientation(frame).transform(Vector3d(vector)) else vector
                                for (i in 0..2) if (offset.get(i) != 0.0) writeAxis(i, axisValue(i, frame) + offset.get(i), frame)
                            }
                        }
                    }
                }
                "duplicate" -> {
                    valid(args.size in listOf(0, 1, 4))
                    val count = args.firstOrNull()?.toIntOrNull() ?: if (args.isEmpty()) 1 else 0
                    val size = selection.size.toLong() * count
                    require(count in 1..1024 && size in 1..10000 && work + size <= 100_000) { tr("console.limit") }
                    work += size
                    if (count == 1 && args.size <= 1) {
                        duplicate()
                        continue
                    }
                    val offsets = args.drop(1).map(::number)
                    val originals = selection.map { values.getValue(it) }
                    val copies = buildList {
                        for (k in 1..count) for (item in originals) {
                            val copy = item.copyForEdit()
                            for (i in offsets.indices) copy.writeAxis(i, copy.axisValue(i, frame) + offsets[i] * k, frame)
                            add(edit.add(copy))
                        }
                    }
                    select(copies)
                }
                "rename", "group", "ungroup" -> {
                    valid(if (name == "ungroup") args.isEmpty() else args.size == 1 && args.single().isNotBlank())
                    if (name == "rename") valid(selection.size == 1)
                    val value = args.firstOrNull()?.trim().orEmpty()
                    updateSelected { if (name == "rename") this.name = value else group = value }
                }
                "reset" -> {
                    valid(args.size <= 1)
                    val axes = when (args.firstOrNull()) {
                        null -> 0..8
                        "move" -> 0..2
                        "scale" -> 3..5
                        "rotate" -> 6..8
                        else -> throw IllegalArgumentException(tr("console.arguments", name))
                    }
                    updateSelected {
                        for (i in axes) writeAxis(i, if (i in 3..5) 1.0 else 0.0, frame)
                    }
                }
                "delete", "show", "hide" -> {
                    valid(args.isEmpty())
                    if (name == "delete") delete() else updateSelected { writeAxis(9, if (name == "show") 1.0 else 0.0, frame) }
                }
                "shadow", "collision" -> {
                    valid(args.singleOrNull() in listOf("on", "off"))
                    val enabled = args.single() == "on"
                    updateSelected { if (name == "shadow") shadows = enabled else collision = enabled }
                }
                else -> {
                    require(call.objectEdit) { tr("console.unknown", name) }
                    updateSelected {
                        applyObjectEdit(call, image) {
                            requireNotNull(model(id)?.takeUnless { it.isClosed }) { tr("inspector.loading") }
                        }
                    }
                }
            }
        }
    }
}

internal fun Placement.applyGesture(base: Placement, next: Placement, tool: Tool, frame: Int, local: Boolean) {
    val track = when (tool) {
        Tool.MOVE -> Track.POSITION
        Tool.ROTATE -> Track.ROTATION
        Tool.SCALE -> Track.SCALE
    }
    if (tool == Tool.ROTATE && id != base.id) {
        val before = base.orientation(frame).invert()
        val after = Quaterniond().rotationYXZ(Math.toRadians(next.values[7]), Math.toRadians(next.values[6]), Math.toRadians(next.values[8]))
        turn(if (local) before.mul(after) else after.mul(before), local, frame)
        return
    }
    for (axis in track.axes) {
        val src = base.axisValue(axis, frame)
        val dst = next.property(axis)
        if (src == dst) continue
        val value = when {
            id == base.id -> dst
            tool == Tool.SCALE -> axisValue(axis, frame) * (dst / src)
            else -> axisValue(axis, frame) + (dst - src)
        }
        writeAxis(axis, value, frame)
    }
}
