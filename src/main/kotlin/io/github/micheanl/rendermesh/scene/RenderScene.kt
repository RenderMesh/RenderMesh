package io.github.micheanl.rendermesh.scene

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.camera.CameraView
import io.github.micheanl.rendermesh.camera.renderProjection
import io.github.micheanl.rendermesh.render.draw.ModelPass
import io.github.micheanl.rendermesh.render.draw.RefractionLayers
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.level.LevelLighting
import io.github.micheanl.rendermesh.render.lighting.EnvironmentMap
import io.github.micheanl.rendermesh.render.lighting.GpuSceneLights
import io.github.micheanl.rendermesh.render.lighting.SceneLights
import io.github.micheanl.rendermesh.render.lighting.WorldEnvironment
import io.github.micheanl.rendermesh.render.lighting.WorldLighting
import io.github.micheanl.rendermesh.render.ModelRenderer
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.resource.closeInReverse
import io.github.micheanl.rendermesh.compat.ShaderLoaders
import io.github.micheanl.rendermesh.compat.PackPipeline
import io.github.micheanl.rendermesh.compat.PackFrame
import io.github.micheanl.rendermesh.render.pipeline.SceneTarget
import io.github.micheanl.rendermesh.render.texture.SceneColor
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelSubmitContext
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.ProjectionMatrixBuffer
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.oit.OitStage
import net.minecraft.client.renderer.state.OptionsRenderState
import net.minecraft.client.renderer.state.level.LevelRenderState
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3dc

class RenderScene internal constructor(private val world: Boolean) : AutoCloseable {
    constructor() : this(false)

    private val assets = ModelAssets(world)
    private val batches = ArrayList<ModelBatch>()
    private val stream = InstanceStream()
    private val lighting = LevelLighting()
    val lights = SceneLights()
    private val sceneLights = GpuSceneLights(lights, batches, stream.plan)
    val worldLighting = WorldLighting()
    private val sky = WorldEnvironment(worldLighting, sceneLights.depth)
    private val draws = ModelPass(batches, stream, sceneLights)
    private val background = SceneColor()
    private val refraction = RefractionLayers(sceneLights.depth)
    private var capturedRefraction = false
    private val submissions = ShaderSubmissions(batches, stream.plan)
    var animationPixelError: Float
        get() = stream.plan.pixelError
        set(value) {
            require(value.isFinite() && value >= 0f)
            stream.plan.pixelError = value
        }
    private val view = Matrix4f()
    private val projection = Matrix4f()
    private val uploaded = Matrix4f()
    private var projectionBuffer: ProjectionMatrixBuffer? = null
    private var overrideProjection: GpuBufferSlice? = null
    private var submitted = false
    private val frame = PackFrame<PackPipeline, SceneTarget>()
    val indexedShaderInstances get() = if (submitted) submissions.indexed else 0
    val streamedShaderInstances get() = if (submitted) submissions.streamed else 0

    var environment: EnvironmentMap?
        get() = draws.environment
        set(value) {
            RenderSystem.assertOnRenderThread()
            require(value?.isClosed != true) { "Environment map is closed" }
            draws.environment = value
        }

    @JvmOverloads
    fun upload(model: Model, state: ModelState = model.newState(), mode: DrawMode = DrawMode.AUTO): ModelBatch {
        RenderSystem.assertOnRenderThread()
        check(!model.isClosed) { "Model is closed" }
        require(model.isRenderable) { "This model contains no drawable geometry" }
        require(state.belongsTo(model)) { "Animation state belongs to a different model" }
        val resources = GpuResources()
        return resources.allocate {
            val upload = assets.acquire(model, mode, state.surface != null, resources)
            val mesh = GpuMesh(model, state, resources, upload.geometry)
            val renderer = if (!world || ShaderLoaders.available.isEmpty()) null
                else ModelRenderer.shared(model, state, mesh, upload.images(model, mesh), upload.textures)
            ModelBatch(this, mesh, model, upload, renderer, state).also(batches::add)
        }
    }

    fun extract(level: ClientLevel) {
        if (batches.isNotEmpty()) lighting.extract(level, batches)
    }

    internal fun extract(context: LevelExtractionContext) {
        if (batches.isEmpty()) return
        extract(context.level())
        if (worldLighting.enabled && environment == null && ShaderLoaders.supportsWorldLighting) sky.extract(context)
    }

    internal fun collect(context: LevelSubmitContext) {
        submitted = false
        frame.begin(null)
        if (batches.isEmpty()) return
        val loader = ShaderLoaders.active ?: return
        if (loader.shadowPass) return
        val pipeline = ShaderLoaders.worldPass(loader)
        if (pipeline != null) {
            frame.begin(pipeline)
            submitted = true
            return
        }
        val camera = context.levelState().cameraRenderState
        val position = camera.pos
        submissions.submit(context.submitNodeCollector(), context.poseStack(), camera.viewRotationMatrix,
            camera.renderProjection, position.x, position.y, position.z, false,
            loader.id == "iris" && ShaderLoaders.irisPbr, loader.shadowDistance)
        submitted = true
    }

    fun submitShadows(
        collector: SubmitNodeCollector, poses: PoseStack, view: Matrix4fc, projection: Matrix4fc, camera: Vector3dc,
    ) {
        if (batches.isEmpty() || !view.isFinite || !projection.isFinite || !camera.isFinite) return
        submissions.submit(collector, poses, view, projection, camera.x(), camera.y(), camera.z(), true, ShaderLoaders.irisPbr)
    }

    internal fun prepare(level: LevelRenderState, options: OptionsRenderState, sort: Boolean) {
        if (frame.owner != null) return
        prepareWorld(level, options, sort, submitted)
    }

    private fun prepareWorld(level: LevelRenderState, options: OptionsRenderState, sort: Boolean, submitted: Boolean) {
        overrideProjection = null
        if (submitted || !worldLighting.enabled || environment != null) {
            if (sky.active) sky.close()
            draws.world = null
        }
        if (submitted && sceneLights.active) sceneLights.close()
        if (!submitted && batches.isNotEmpty()) {
            val camera = level.cameraRenderState
            stream.prepare(batches, camera, sort)
            releaseUnusedRefraction()
            if (stream.visibleCount > 0) environment?.prepare()
            val eye = camera.pos
            val live = worldLighting.enabled && environment == null
            if (live) {
                sky.prepare(level, options, stream.visibleCount > 0, frame.owner?.getSunPathRotation() ?: 0f)
                draws.world = sky.map
            }
            sceneLights.prepare(eye.x, eye.y, eye.z, if (live) sky.plan else null)
        }
    }

    internal fun awaiting(pipeline: PackPipeline) = frame.owner === pipeline && batches.isNotEmpty()

    internal fun drawPackSolid(
        pipeline: PackPipeline, level: LevelRenderState, options: OptionsRenderState, lightmap: GpuTextureView,
    ): Boolean {
        if (!awaiting(pipeline)) return false
        val target = frame.acquire(pipeline) { pipeline.meshTarget() } ?: return false
        prepareWorld(level, options, true, false)
        if (stream.visibleCount == 0) return false
        target.pass(RenderSystem.getDevice().createCommandEncoder(), "RenderMesh opaque materials").use {
            draws.draw(it, false, null, lightmap, null, target = target)
        }
        return true
    }

    internal fun finishPack(pipeline: PackPipeline, level: LevelRenderState, lightmap: GpuTextureView) {
        if (!awaiting(pipeline)) return
        val target = frame.finish(pipeline) ?: return
        if (stream.visibleCount > 0) {
            target.pass(RenderSystem.getDevice().createCommandEncoder(), "RenderMesh transparent materials").use {
                draws.draw(it, true, null, lightmap, null, target = target)
            }
            if (stream.refractionLod >= 0f) refract(target, lightmap)
        }
        if (worldLighting.enabled && environment == null) sky.capture(level, target, sceneLights)
    }

    internal fun capture(level: LevelRenderState, target: RenderTarget) {
        if (!submitted && worldLighting.enabled && environment == null && sky.active) sky.capture(level, SceneTarget(target), sceneLights)
    }

    @JvmOverloads
    fun prepare(camera: CameraView, sortTranslucent: Boolean = true): Int {
        RenderSystem.assertOnRenderThread()
        check(!world) { "Use a separate RenderScene for custom cameras" }
        if (batches.isEmpty()) return 0
        val eye = camera.position
        view.set(camera.viewRotation)
        camera.projectionMatrix(projection, RenderSystem.getDevice().deviceInfo.isZZeroToOne, true)
        stream.prepare(batches, view, projection, eye.x(), eye.y(), eye.z(), sortTranslucent)
        releaseUnusedRefraction()
        if (stream.visibleCount > 0) environment?.prepare()
        sceneLights.prepare(eye.x(), eye.y(), eye.z())
        if (stream.visibleCount > 0 && (overrideProjection == null || projection != uploaded)) {
            val buffer = projectionBuffer ?: ProjectionMatrixBuffer("rendermesh").also { projectionBuffer = it }
            overrideProjection = buffer.getBuffer(projection)
            uploaded.set(projection)
        }
        return stream.visibleCount
    }

    fun drawSolid(pass: RenderPass, lightmap: GpuTextureView) {
        if (!submitted) draws.draw(pass, false, null, lightmap, overrideProjection)
    }

    fun drawTranslucent(pass: RenderPass, stage: OitStage?, lightmap: GpuTextureView) {
        if (!submitted) draws.draw(pass, true, stage, lightmap, overrideProjection)
    }

    val hasTransmission get() = !submitted && stream.refractionLod >= 0f

    @JvmOverloads
    fun drawTransmission(pass: RenderPass, lightmap: GpuTextureView, sceneColor: GpuTextureView? = null) {
        if (!hasTransmission) return
        draws.draw(pass, false, null, lightmap, overrideProjection, true, sceneColor)
        draws.draw(pass, true, null, lightmap, overrideProjection, true, sceneColor)
    }

    fun drawTransmission(target: RenderTarget, lightmap: GpuTextureView) {
        if (!hasTransmission) return
        RenderSystem.assertOnRenderThread()
        refract(SceneTarget(target), lightmap)
    }

    private fun refract(target: SceneTarget, lightmap: GpuTextureView) {
        val encoder = RenderSystem.getDevice().createCommandEncoder()
        capturedRefraction = true
        val layers = refraction.prepare(encoder, target.color)
        for (i in layers.indices) {
            val snapshot = background.capture(encoder, target, stream.refractionLod)
            target.pass(encoder, "Model refraction").use { pass ->
                draws.draw(pass, false, null, lightmap, overrideProjection, true, snapshot, layers[i], target)
                draws.draw(pass, true, null, lightmap, overrideProjection, true, snapshot, layers[i], target)
            }
        }
    }

    @JvmOverloads
    fun draw(pass: RenderPass, lightmap: GpuTextureView, sceneColor: GpuTextureView? = null) {
        drawSolid(pass, lightmap)
        drawTransmission(pass, lightmap, sceneColor)
        drawTranslucent(pass, null, lightmap)
    }

    private fun releaseUnusedRefraction() {
        if (capturedRefraction && batches.none { it.draws.refractionLod >= 0f }) {
            capturedRefraction = false
            refraction.use { background.close() }
        }
    }

    internal fun remove(batch: ModelBatch) {
        batches.remove(batch)
        if (batch.draws.emits || batch.state.materials != null) sky.release(batch)
        releaseUnusedRefraction()
        if (batches.isEmpty()) {
            frame.begin(null)
            overrideProjection = null
            projectionBuffer?.close()
            projectionBuffer = null
            draws.world = null
            sky.close()
            sceneLights.close()
            stream.close()
        } else stream.remove(batch, batches)
    }

    override fun close() {
        lights.clear()
        if (batches.isEmpty()) return
        RenderSystem.assertOnRenderThread()
        closeInReverse(batches)
    }
}
