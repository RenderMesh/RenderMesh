package io.github.micheanl.rendermesh.preview.editor

import com.mojang.blaze3d.vertex.PoseStack
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.bootstrap.ClientEntrypoint
import io.github.micheanl.rendermesh.camera.CameraView
import io.github.micheanl.rendermesh.camera.GameCamera
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.library.AssetLibrary
import io.github.micheanl.rendermesh.preview.material.SurfacePatch
import io.github.micheanl.rendermesh.preview.physics.ObjectPhysics
import io.github.micheanl.rendermesh.preview.physics.SimulationSetup
import io.github.micheanl.rendermesh.preview.physics.WorldContacts
import io.github.micheanl.rendermesh.preview.playback.*
import io.github.micheanl.rendermesh.preview.render.SceneLighting
import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.ui.tr
import io.github.micheanl.rendermesh.preview.viewport.*
import io.github.micheanl.rendermesh.render.ModelRenderer
import io.github.micheanl.rendermesh.scene.DrawMode
import io.github.micheanl.rendermesh.scene.ModelBatch
import io.github.micheanl.rendermesh.scene.ModelInstance
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.atomic.AtomicBoolean
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.util.LightCoordsUtil
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemDisplayContext
import net.minecraft.world.level.storage.LevelResource
import org.joml.Matrix4f
import org.joml.Matrix4x3d
import org.joml.Vector3d
import org.joml.Vector3dc
import org.slf4j.LoggerFactory

internal class EditorSession(
    val client: Minecraft, val level: ClientLevel, val library: AssetLibrary,
) : AutoCloseable, ScenePreview {
    private val logger = LoggerFactory.getLogger("rendermesh-preview")
    private val file = sceneFile()
    private val projects = EditorProjects(file)
    private val document get() = projects.document
    val recordingName get() = projects.recordingName
    private val previousError = ClientEntrypoint.scene.animationPixelError
    private val settingsFile = SnapshotFile(
        file.resolveSibling(file.fileName.toString().removeSuffix(".json") + ".editor.json"), EditorSettings.serializer(),
    )
    private var settingsWritable = true
    private var nextSettingsWrite = 0L
    var settings = EditorSettings()
        private set
    val lighting = SceneLighting(this)
    private val resources = HashMap<ResourceKey, SharedModel>()
    private val editorScene = LiveScene()
    private var activeScene = editorScene
    private val groups get() = activeScene.groups
    private val objects get() = activeScene.objects
    private val players get() = activeScene.players
    private val hands get() = activeScene.hands
    private val handPose = Matrix4f()
    private val picking = SurfaceQuery()
    private val eye = Vector3d()
    private val lens = CameraView(1, 1)
    val modelLens get() = lens.takeIf { cameraIndex >= 0 && review == null }
    private val completed = AtomicBoolean()
    private var viewControl: AutoCloseable? = null
    var cameraIndex = -1
        private set
    var revision = 0L
        private set
    private var writable = true
    private var dirty = true
    private var closed = false
    private var physicsDirty = true
    private var editing: Placement? = null
    private var pendingEdit = false
    private var nextSave = 0L
    private var retryAt = 0L
    val mode get() = settings.mode
    val bright get() = settings.bright
    val format get() = settings.format
    val review get() = activeScene.review
    private val visibleScene get() = review?.scene ?: document
    val entries get() = visibleScene.entries.values
    val selection get() = visibleScene.selection
    val primary get() = visibleScene.primary
    val previewing get() = document.previewing || review != null
    val history get() = document.history
    val saveFailed get() = !writable || !settingsWritable || retryAt != 0L || nextSettingsWrite != 0L
    val canEdit get() = writable && !closed && review == null
    val playback: Playback? get() = (if (review == null) editing else primary?.let(::get))?.let {
        val now = System.nanoTime()
        player(it, now).also { clock -> clock.advance(now) }
    }

    private fun player(item: Placement, now: Long): Playback {
        val duration = model(item.id)?.animations?.getOrNull(item.animation)?.duration ?: 0f
        return players.getOrPut(item.id) { Playback() }.also { it.bind(item, duration, now) }
    }

    fun seek(seconds: Double) {
        if (review != null) return
        val item = editing ?: return
        val now = System.nanoTime()
        player(item, now).seek(seconds, now)
        val live = objects[item.id] ?: return
        live.group.animate(now, true)
        update(live, item, now)
        live.physics?.reset()
    }

    val currentProject get() = projects.name
    val projectName get() = currentProject.ifEmpty { file.fileName.toString().removeSuffix(".json") }

    fun projectNames() = projects.names()
    fun replayNames() = projects.replayNames()
    fun replaySize(name: String) = projects.recording(name).steps.size

    fun replay(args: List<String>): String {
        check(!closed && !previewing)
        if (args.firstOrNull() == "start") require(canEdit) { tr("console.readOnly") }
        if (args.firstOrNull() == "watch") {
            require(args.size == 2 && recordingName.isEmpty()) { tr("console.usage", "replay", "watch <name>") }
            activeScene = LiveScene(projects.recording(args[1]).watch())
            for (live in editorScene.objects.values) live.instance.visible = false
            WorldContacts.clear()
            refreshEdit(false)
            return tr("replay.watching", args[1])
        }
        val previous = document
        val result = projects.replay(args)
        if (document !== previous) projectOpened()
        return result
    }

    fun recordView(view: ReplayView) = document.recordView(view)

    fun seekReview(target: Int) {
        val player = review ?: return
        val next = player.index + 1
        try {
            if (!player.seek(target)) return
            if (target != next) activeScene.clear()
            refreshEdit(false)
        } catch (failure: Exception) {
            closeReview()
            throw failure
        }
    }

    fun closeReview() {
        val player = review ?: return
        val previous = activeScene
        activeScene = editorScene
        refreshEdit(false)
        player.use { previous.clear() }
    }

    fun reopen() {
        check(!closed && !previewing)
        autosave()
        projects.reopen()
        projectOpened()
    }

    fun recoverProject(name: String, source: String? = null): Boolean {
        if (closed || name.isBlank()) return false
        return try {
            projects.recover(name, source)
            openProject(name)
        } catch (ex: Exception) {
            problem(tr("previewworld.cannot_open_project"), ex)
            false
        }
    }

    fun openProject(name: String, create: Boolean = false, copy: Boolean = false): Boolean {
        if (closed) return false
        return try {
            finishPreview(false)
            flush()
            if (retryAt != 0L && !(create && copy && canEdit)) return false
            projects.open(name, create, copy)
            projectOpened()
            true
        } catch (ex: Exception) {
            problem(tr("previewworld.cannot_open_project"), ex)
            false
        }
    }

    private fun projectOpened() {
        clear()
        retryAt = 0L
        editing = null
        pendingEdit = false
        writable = true
        ++revision
    }

    fun history(redo: Boolean, index: Int? = null): Long? {
        if (closed) return null
        finishPreview(false)
        autosave()
        val target = index ?: (history.cursor + if (redo) 1 else -1)
        if (document.seek(target) { applySettings(it.applyTo(settings)) }) refreshEdit(true)
        return primary
    }

    fun select(ids: Iterable<Long>) {
        if (closed) return
        finishPreview(false)
        autosave()
        document.select(ids)
        if (editing?.id != primary) {
            resetCamera()
            editing = null
        }
        dirty = true
        physicsDirty = true
    }

    fun transaction(label: String, action: SceneEdit.() -> Unit): Boolean {
        if (!canEdit) return false
        autosave()
        if (!document.transaction(label, action)) return false
        refreshEdit(true)
        return true
    }

    override fun previewEdit(action: SceneEdit.() -> Unit): Boolean {
        if (!canEdit) return false
        autosave()
        document.previewEdit(action)
        refreshEdit(false)
        return true
    }

    fun resolveImport(title: String): ModelStatus {
        if (!canEdit || !previewing) {
            finishPreview(false)
            return ModelStatus.FAILED
        }
        val status = document.resolveImport(title) { item ->
            val group = groups[BatchKey(item, format)]
            when {
                group == null -> ModelStatus.LOADING
                group.failed || group.documentOnly -> ModelStatus.FAILED
                group.loaded != null -> ModelStatus.READY
                else -> ModelStatus.LOADING
            }
        }
        if (status != ModelStatus.LOADING) refreshEdit(status == ModelStatus.READY)
        return status
    }

    override fun finishPreview(commit: Boolean, label: String): Boolean {
        if (!previewing) return false
        val changed = document.finishPreview(commit && canEdit, label)
        refreshEdit(changed)
        return changed
    }

    private fun refreshEdit(save: Boolean) {
        if (save) {
            if (editing?.id != primary) resetCamera()
            editing = null
        }
        ++revision
        dirty = true
        physicsDirty = true
        if (save) saveDocument(false)
    }

    init {
        try {
            document.load()
        } catch (ex: Exception) {
            writable = false
            problem(tr("previewworld.cannot_load_scene_original_protected"), ex)
        }
        try {
            settings = settingsFile.read(EditorSettings::validate) ?: settings
        } catch (ex: Exception) {
            settingsWritable = false
            problem(tr("previewworld.cannot_load_editor_settings_original_protected"), ex)
        }
        ClientEntrypoint.scene.animationPixelError = settings.pixelError
    }

    private fun sceneFile(): Path {
        val server = client.singleplayerServer
        val dir = if (server != null) server.getWorldPath(LevelResource.ROOT).resolve("rendermesh-preview") else {
            val key = UUID.nameUUIDFromBytes((client.currentServer?.ip ?: "local").toByteArray())
            client.gameDirectory.toPath().resolve("rendermesh-preview/servers/$key")
        }
        val dimension = level.dimension().identifier()
        val target = dir.resolve(dimension.namespace).resolve(dimension.path + ".json").normalize()
        require(target.startsWith(dir.normalize()))
        return target
    }

    fun info(text: String) {
        client.player?.sendSystemMessage(Component.literal(text))
    }

    fun problem(label: String, ex: Throwable) {
        val detail = generateSequence(ex) { it.cause }.last()
        val text = detail.message?.lineSequence()?.firstOrNull().orEmpty().ifEmpty { detail.toString() }
        logger.error(label, ex)
        info("§c$label §7${text.take(120)}")
    }

    fun get(id: Long): Placement? = visibleScene.entries[id]
    fun item(id: Long): Placement? = if (!previewing && editing?.id == id) editing else get(id)

    fun edit(value: Placement?, preserveSelection: Boolean = false) {
        if (closed) return
        finishPreview(false)
        autosave()
        if (!preserveSelection) document.select(listOfNotNull(value?.id))
        if (editing?.id != value?.id || value == null) resetCamera()
        editing = value
        dirty = true
        physicsDirty = true
    }

    fun changed() {
        if (closed || previewing) return
        val value = editing ?: return
        if (!writable) return
        if (!pendingEdit) nextSave = System.nanoTime() + 350_000_000L
        pendingEdit = true
        val live = objects[value.id]
        if (live != null && live.group.key.matches(value, format)) {
            update(live, value)
        } else dirty = true
        if (value.category == Category.ITEM && value.enabled != get(value.id)?.enabled) dirty = true
    }

    fun autosave() {
        if (!pendingEdit || closed) return
        val value = editing ?: return
        document.put(value, value.id)
        pendingEdit = false
        ++revision
        saveDocument(false)
    }

    fun flush(explicit: Boolean = false) {
        if (closed) return
        autosave()
        saveDocument(true, explicit)
        saveSettings(true)
    }

    fun configure(next: EditorSettings) {
        if (closed || settings == next) return
        history.configure(settings, next, ::autosave)
        applySettings(next)
    }

    fun resetEnvironment() {
        applySettings(settings.copy(lighting = settings.lighting.copy(environment = LightingOptions.WORLD)))
    }

    private fun applySettings(next: EditorSettings) {
        val previous = settings
        settings = next
        settingsFile.changed()
        if (previous.pixelError != next.pixelError) ClientEntrypoint.scene.animationPixelError = next.pixelError
        if (previous.mode != next.mode || previous.format != next.format) clear()
        else if (previous.bright != next.bright) dirty = true
    }

    private fun saveSettings(wait: Boolean) {
        if (!settingsWritable || !wait && System.nanoTime() < nextSettingsWrite) return
        try {
            settingsFile.save(wait) { settings }
            nextSettingsWrite = 0L
        } catch (ex: Exception) {
            nextSettingsWrite = System.nanoTime() + 5_000_000_000L
            problem(tr("previewworld.cannot_save_editor_settings"), ex)
        }
    }

    private fun saveDocument(wait: Boolean, explicit: Boolean = false): Boolean {
        if (!writable || !wait && System.nanoTime() < retryAt) return false
        return try {
            document.save(wait, explicit)
            retryAt = 0
            true
        } catch (ex: Exception) {
            retryAt = System.nanoTime() + 5_000_000_000L
            problem(tr("previewworld.save_failed_changes_kept_in_memory"), ex)
            false
        }
    }

    fun store(value: Placement?, id: Long): Boolean {
        if (closed || !writable) {
            info(tr("previewworld.cread_only"))
            return false
        }
        finishPreview(false)
        if (editing?.id != id) autosave()
        try {
            document.put(value, id)
        } catch (ex: IllegalArgumentException) {
            problem(tr("previewworld.invalid_model_parameters"), ex)
            return false
        }
        ++revision
        dirty = true
        physicsDirty = true
        val saved = saveDocument(false)
        if (editing?.id == id) {
            pendingEdit = false
            if (saved || value == null) {
                resetCamera()
                editing = null
            }
        }
        return saved || value == null
    }

    fun switchMode() {
        configure(settings.copy(mode = DrawMode.entries[(mode.ordinal + 1) % DrawMode.entries.size]))
    }

    fun labPbr() {
        configure(settings.copy(format = PbrFormat.LAB_PBR))
    }

    fun switchFormat() {
        val next = when (format) {
            PbrFormat.LAB_PBR -> PbrFormat.OLD_PBR
            PbrFormat.OLD_PBR -> null
            null -> PbrFormat.LAB_PBR
        }
        configure(settings.copy(format = next))
    }

    fun switchLight() {
        configure(settings.copy(bright = !bright))
    }

    fun actualMode(id: Long) = objects[id]?.let { it.physics?.batch?.mode ?: it.group.actualMode }

    fun physics(id: Long) = objects[id]?.physics

    fun physicsFailed(id: Long) = objects[id]?.let { it.broken || it.physics?.failed == true } == true

    fun resetPhysics(id: Long) {
        val live = objects[id] ?: return
        if (live.broken) {
            live.broken = false
            live.retry = true
            dirty = true
        } else live.physics?.reset()
    }

    fun reload() {
        library.refresh(reload = true)
        clear()
    }

    fun tick() {
        if (closed) return
        if (pendingEdit && System.nanoTime() >= nextSave) autosave() else saveDocument(false)
        saveSettings(false)
        val current = editing
        if (!previewing && current != null && !history.dragging && objects[current.id]?.matches(current) == false) dirty = true
        if (completed.getAndSet(false) || dirty) reconcile()
        lighting.update(objects.isNotEmpty())
        for (live in objects.values) {
            val physics = live.physics
            if (physics != null && live.present && live.instance.visible && !physics.failed) {
                val value = item(live.id)
                val surface = live.surface
                if (value != null && surface != null && (!value.simulation.paused || value.id in selection)) {
                    physics.collide(level, surface, value.simulation)
                }
            }
            val anchor = live.anchor ?: continue
            val present = level.isLoaded(anchor) && level.getBlockState(anchor).block === live.block
            if (live.present != present) {
                live.present = present
                physicsDirty = true
            }
        }
        if (physicsDirty && review == null) {
            val bodies = objects.values.mapNotNull { live ->
                val value = get(live.id)
                live.surface.takeIf { live.present && live.shown && value?.collision == true &&
                    value.category != Category.ITEM && live.id !in selection }
            }
            WorldContacts.publish(level, client.singleplayerServer, client.player?.uuid, bodies)
            physicsDirty = false
        }
    }

    fun frame() {
        if (closed || objects.isEmpty()) return
        camera(eye)
        val now = System.nanoTime()
        for (group in groups.values) group.animate(now)
        for (live in objects.values) {
            val value = item(live.id) ?: continue
            val moving = value.motion.animated
            val actor = if (moving || dirty) update(live, value, now) else value
            val limit = value.values[9]
            live.instance.visible = actor.enabled && (live.id in selection || (live.present &&
                value.category != Category.ITEM && (limit == 0.0 || limit * limit >= actor.distance2(eye))))
            val physics = live.physics ?: continue
            if (!live.instance.visible) {
                physics.suspend()
                continue
            }
            try {
                physics.update(live.group.state, live.instance.transform, value.simulation, (moving || value.animation >= 0) && players[value.id]?.paused == true || client.isPaused, now)
            } catch (ex: Exception) {
                physics.disable()
                live.retry = true
                live.broken = true
                dirty = true
                problem(tr("physics.failed"), ex)
            }
        }
    }

    fun submitHeld(
        item: Item, context: ItemDisplayContext, poses: PoseStack, collector: SubmitNodeCollector, light: Int, overlay: Int,
    ): Boolean {
        val live = hands[item] ?: return false
        val stored = item(live.id) ?: return false
        val value = if (stored.motion.animated) live.sample(stored, player(stored, System.nanoTime()).time() * FPS) else stored
        if (!value.enabled || closed) return false
        val renderer = live.group.hand ?: return false
        val v = value.values
        handPose.translation(v[0].toFloat(), v[1].toFloat(), v[2].toFloat())
            .rotateYXZ(Math.toRadians(v[7]).toFloat(), Math.toRadians(v[6]).toFloat(), Math.toRadians(v[8]).toFloat())
            .scale(v[3].toFloat(), v[4].toFloat(), v[5].toFloat())
        poses.pushPose()
        try {
            val brightness = if (bright) LightCoordsUtil.FULL_BRIGHT else light
            if (renderer.display(context) != null) {
                poses.mulPose(handPose)
                renderer.submitItem(collector, poses, context, brightness, overlay, stored.tintArgb)
            } else {
                val bounds = renderer.geometry.mesh.bounds
                handPose.scale(0.55f / bounds.radius.coerceAtLeast(1e-6f)).translate(-bounds.x, -bounds.y, -bounds.z)
                poses.mulPose(handPose)
                renderer.submit(collector, poses, brightness, overlay, stored.tintArgb)
            }
        } finally {
            poses.popPose()
        }
        return true
    }

    fun camera(out: Vector3d): Vector3d {
        val view = GameCamera.current
        if (view != null) return out.set(view.position)
        val pos = client.player?.eyePosition ?: return out.zero()
        return out.set(pos.x, pos.y, pos.z)
    }

    fun resetCamera() {
        viewControl?.close()
        viewControl = null
        cameraIndex = -1
    }

    fun cycleCamera() = useCamera(cameraIndex + 1)

    fun useCamera(next: Int) {
        if (review != null) return
        val item = editing ?: return
        val count = model(item.id)?.cameras?.size ?: return
        resetCamera()
        if (next >= count) return
        cameraIndex = next
        viewControl = GameCamera.modify {
            if (review != null || client.level !== level || camera !== client.gameRenderer.mainCamera() ||
                (client.gui.screen() as? EditorScreen)?.scene !== this@EditorSession) return@modify
            val live = objects[item.id] ?: return@modify
            val modelCamera = live.group.loaded?.model?.cameras?.getOrNull(cameraIndex) ?: return@modify
            try {
                val window = client.window
                lens.resize(window.width.coerceAtLeast(1), window.height.coerceAtLeast(1))
                follow(lens.follow(modelCamera, live.group.pose, live.instance.transform))
            } catch (ex: IllegalArgumentException) {
                resetCamera()
                problem(tr("previewworld.camera_unavailable"), ex)
            }
        }
    }

    private fun groupFor(key: BatchKey, old: LiveObject?): Group {
        groups[key]?.let { return it }
        val group = old?.group
        if (group != null && group.loaded != null && group.key.look == key.look &&
            group.key.patches == key.patches && group.key.format == key.format &&
            objects.values.none { it !== old && it.group === group }
        ) {
            groups.remove(group.key)
            group.configure(key)
            groups[key] = group
            return group
        }
        return Group(key).also { groups[key] = it }
    }

    private fun reconcile() {
        dirty = false
        hands.clear()
        val used = HashSet<BatchKey>()
        val removed = objects.keys.toMutableSet()
        for (stored in entries) {
            val value = item(stored.id) ?: continue
            removed.remove(value.id)
            val key = BatchKey(value, format)
            used.add(key)
            val old = objects[value.id]
            val group = groupFor(key, old)
            val batch = group.ready()
            if (batch == null) {
                if (old != null) {
                    used.add(old.group.key)
                    update(old, value)
                }
                continue
            }
            val live = if (old != null && old.group === group && old.matches(value) && !old.retry) old else {
                val data = checkNotNull(group.loaded).model
                val plan = value.simulation.setup
                val scale = value.physicsScale
                val simulate = value.category != Category.ITEM && plan.available(data)
                var broken = old?.let { it.broken && it.matches(value) && it.group === group } == true
                val simulation = if (simulate && !broken) {
                    try {
                        ObjectPhysics(data, plan, scale, mode)
                    } catch (ex: Exception) {
                        broken = true
                        problem(tr("physics.failed"), ex)
                        null
                    }
                } else null
                val instance = try {
                    (simulation?.batch ?: batch).instance(value.x, value.y, value.z)
                } catch (failure: Throwable) {
                    simulation?.close()
                    throw failure
                }
                old?.close()
                LiveObject(value.id, group, instance, simulation, plan, scale, broken).also {
                    objects[value.id] = it
                }
            }
            update(live, value)
            if (review == null && value.category == Category.ITEM && (value.enabled || 9 in value.motion.channels)) {
                val name = Identifier.tryParse(value.target) ?: continue
                val item = BuiltInRegistries.ITEM.getOptional(name).orElse(null) ?: continue
                group.prepareHand()
                if (group.hand != null) hands[item] = live
            }
            if (value.category == Category.BLOCK) {
                live.anchor = value.anchor?.let(BlockPos::of)
                live.block = Identifier.tryParse(value.target)?.let { BuiltInRegistries.BLOCK.getOptional(it).orElse(null) }
            }
        }
        for (id in removed) {
            objects.remove(id)?.close()
            players.remove(id)
        }
        val it = groups.iterator()
        while (it.hasNext()) {
            val (key, group) = it.next()
            if (key !in used) {
                group.close()
                it.remove()
            }
        }
    }

    private fun update(live: LiveObject, value: Placement, now: Long = System.nanoTime()): Placement {
        val actor = if (value.motion.animated) {
            val clock = player(value, now)
            clock.advance(now)
            live.sample(value, clock.time(now) * FPS)
        } else value
        val transform = actor.pose(live.instance.transform)
        if (live.shown != actor.enabled) {
            live.shown = actor.enabled
            physicsDirty = true
        }
        value.writeTint(live.instance.tint)
        live.instance.castsShadow = value.shadows
        if (bright) live.instance.fixedLight() else live.instance.useLevelLighting = true
        if (live.surface?.pose != transform) {
            live.surface = SurfaceInstance(value.id, checkNotNull(live.group.loaded?.tree), Matrix4x3d(transform))
            if (live.id !in selection) physicsDirty = true
        }
        return actor
    }

    fun pick(origin: Vector3dc, direction: Vector3dc, category: Category?): Placement? {
        var nearest = 32_768.0
        var selected: Placement? = null
        for (live in objects.values) {
            val value = item(live.id) ?: continue
            if (!live.instance.visible || category != null && value.category != category) continue
            val t = live.surface?.ray(origin, direction, nearest, picking, pick = true) ?: continue
            if (t < nearest) {
                nearest = t
                selected = value
            }
        }
        return selected
    }

    private fun currentGroup(id: Long) = objects[id]?.group?.takeIf { it.key.look.sameModel(item(id)?.look) }

    fun model(id: Long) = currentGroup(id)?.loaded?.model
    fun debugPose(id: Long) = currentGroup(id)?.pose

    fun preview(id: Long): ModelRenderer? {
        val group = currentGroup(id) ?: return null
        group.prepareHand()
        return group.hand
    }

    fun failed(value: Placement): Boolean {
        val group = groups[BatchKey(value, format)]
        return group?.failed == true
    }

    fun documentOnly(value: Placement) = groups[BatchKey(value, format)]?.documentOnly == true

    fun ready(value: Placement) = objects[value.id]?.group?.key?.matches(value, format) == true

    fun surface(id: Long) = objects[id]?.surface

    private fun clear() {
        resetCamera()
        WorldContacts.clear()
        activeScene.clear()
        dirty = true
        physicsDirty = true
    }

    override fun close() {
        closeReview()
        finishPreview(false)
        flush()
        if (recordingName.isNotEmpty()) {
            try {
                document.stopRecording()
            } catch (ex: Exception) {
                problem(tr("replay.saveFailed", recordingName), ex)
            }
        }
        closed = true
        ClientEntrypoint.scene.animationPixelError = previousError
        clear()
        lighting.close()
    }

    private class LiveScene(val review: SceneReplay.Player? = null) {
        val groups = HashMap<BatchKey, Group>()
        val objects = LinkedHashMap<Long, LiveObject>()
        val players = HashMap<Long, Playback>()
        val hands = IdentityHashMap<Item, LiveObject>()

        fun clear() {
            hands.clear()
            objects.values.forEach(LiveObject::close)
            objects.clear()
            players.clear()
            groups.values.forEach(Group::close)
            groups.clear()
        }
    }

    private data class BatchKey(
        val look: Appearance, val patches: Map<String, SurfacePatch>, val format: PbrFormat?, val clip: Int, val speed: Double,
        val expression: Int, val morph: Int, val weight: Float, val bones: Map<Int, BonePose>, val actor: Long,
    ) {
        constructor(item: Placement, format: PbrFormat?) :
            this(item.look, item.materials.patches, format, item.animation, item.speed, item.expression, item.morph, item.weight,
                item.bones, if (item.animation >= 0 || item.morph >= 0 || item.expression >= 0 || item.bones.isNotEmpty()) item.id else 0L)

        fun matches(item: Placement, pbr: PbrFormat?) =
            item.look == look && item.materials.patches == patches && item.animation == clip && item.speed == speed && pbr == format &&
                item.expression == expression && item.morph == morph && item.weight == weight && item.bones == bones
    }

    private class LiveObject(
        val id: Long, val group: Group, val instance: ModelInstance, val physics: ObjectPhysics?,
        val plan: SimulationSetup, val scale: Double, var broken: Boolean,
    ) : AutoCloseable {
        var retry = false
        var shown = true
        private var sampled: Placement? = null

        fun sample(value: Placement, frame: Double): Placement {
            val out = sampled ?: value.copyForEdit().also { sampled = it }
            value.motion.apply(value, out, frame)
            return out
        }

        fun matches(item: Placement) = plan == item.simulation.setup &&
            (physics == null && !broken || scale == item.physicsScale)

        override fun close() {
            try { instance.close() } finally { physics?.close() }
        }

        var surface: SurfaceInstance? = null
        var anchor: BlockPos? = null
        var block: net.minecraft.world.level.block.Block? = null
        var present = true
    }

    private class Prepared(val model: Model, val tree: SurfaceTree?)

    private data class ResourceKey(val look: Appearance, val patches: Map<String, SurfacePatch>, val format: PbrFormat?)

    private inner class SharedModel(val key: ResourceKey) {
        var users = 0
        val load = library.background {
            val model = library.load(key.look, key.format, key.patches)
            try {
                Prepared(model, if (model.isRenderable) SurfaceTree(model) else null)
            } catch (problem: Throwable) {
                model.close()
                throw problem
            }
        }
        fun release() {
            if (--users == 0) {
                resources.remove(key)
                load.thenAccept { it.model.close() }
            }
        }
    }

    private inner class Group(initial: BatchKey) : AutoCloseable {
        var key = initial
            private set
        private val resource = ResourceKey(initial.look, initial.patches, initial.format).let { id ->
            resources.getOrPut(id) { SharedModel(id) }.also { it.users++ }
        }
        private var task: CompletableFuture<Prepared>? = resource.load
        private var batch: ModelBatch? = null
        private var unavailable = false
        var hand: ModelRenderer? = null
            private set
        val state: ModelState get() = checkNotNull(batch).state
        val pose get() = batch?.state?.pose
        val actualMode get() = batch?.mode
        var loaded: Prepared? = null
            private set
        var failed = false
            private set
        var documentOnly = false
            private set
        private var lastSample = Double.NaN
        private var lastMotion: Motion? = null
        private var animateClip = false

        init {
            task?.whenComplete { _, _ -> completed.set(true) }
        }

        fun ready(): ModelBatch? {
            val pending = task ?: return batch
            if (!pending.isDone) return null
            task = null
            try {
                val prepared = pending.join()
                if (prepared.tree == null) {
                    documentOnly = true
                    info(tr("previewworld.e_7no_drawable_geometry", key.look.model.substringAfterLast('/')))
                    return null
                }
                loaded = prepared
                val newBatch = ClientEntrypoint.scene.upload(prepared.model, mode = mode)
                batch = newBatch
                configure(key)
                return newBatch
            } catch (ex: Exception) {
                batch?.close()
                batch = null
                loaded = null
                failed = true
                problem(tr("previewworld.failed_to_load", key.look.model.substringAfterLast('/')), if (ex is CompletionException) ex.cause ?: ex else ex)
                return null
            }
        }

        fun prepareHand() {
            if (hand != null || unavailable) return
            try {
                hand = ModelRenderer.upload(checkNotNull(loaded).model, checkNotNull(batch).state)
            } catch (ex: Exception) {
                unavailable = true
                problem(tr("previewworld.held_model_failed"), ex)
            }
        }

        fun configure(next: BatchKey) {
            val state = checkNotNull(batch).state
            if (key.clip != next.clip) {
                for (live in objects.values) if (live.group === this) live.physics?.reset()
            }
            val now = System.nanoTime()
            val clip = state.animations.getOrNull(next.clip)
            lastSample = Double.NaN
            lastMotion = null
            key = next
            animateClip = clip != null
            state.reset()
            val weights = state.morphs
            if (weights != null) {
                if (key.expression in weights.expressions.indices) state.expressions { this[key.expression] = key.weight }
                if (key.morph in weights.targets.indices) weights[key.morph] = key.weight
            }
            animate(now, true)
        }

        fun animate(now: Long, force: Boolean = false) {
            if (key.actor == 0L) return
            val state = batch?.state ?: return
            val value = item(key.actor) ?: return
            val motion = value.motion
            val clock = players.getOrPut(value.id) { Playback() }
            clock.bind(value, state.animations.getOrNull(key.clip)?.duration ?: 0f, now)
            clock.advance(now)
            val frame = clock.time(now) * FPS
            if (!force && frame == lastSample && motion === lastMotion) return
            lastSample = frame
            lastMotion = motion
            try {
                if (animateClip) state.animate(key.clip, (motion.value(11, frame, frame) / FPS).toFloat(), false)
                state.pose?.applyBones(value.bones)
                val weights = state.morphs
                if (weights != null) {
                    val amount = motion.value(10, frame, key.weight.toDouble()).toFloat()
                    if (key.expression in weights.expressions.indices) state.expressions { this[key.expression] = amount }
                    if (key.morph in weights.targets.indices) weights[key.morph] = amount
                }
            } catch (ex: Exception) {
                animateClip = false
                batch?.state?.reset()
                problem(tr("previewworld.animation_failed"), ex)
            }
        }

        override fun close() {
            task = null
            hand?.close()
            hand = null
            batch?.close()
            batch = null
            loaded = null
            resource.release()
        }
    }
}
