package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.render.lighting.WorldLighting
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment.NULL
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.joml.Matrix4fc

internal class SkyPlan : AutoCloseable {
    private val arena = Arena.ofConfined()
    private val history = arena.allocate(112, 16)
    private val source = arena.allocate(192, 16)
    private val scene = arena.allocate(400, 16)
    private val camera = arena.allocate(160, 16)
    private val capture = arena.allocate(192, 16)
    private val frame = source.asByteBuffer().order(LITTLE_ENDIAN)
    private val data = scene.asByteBuffer().order(LITTLE_ENDIAN)
    private val view = camera.asByteBuffer().order(LITTLE_ENDIAN)
    private val result = capture.asByteBuffer().order(LITTLE_ENDIAN)
    private val mask = capture.asSlice(16, 80).asByteBuffer().order(LITTLE_ENDIAN)
    private val effects = capture.asSlice(96, 96).asByteBuffer().order(LITTLE_ENDIAN)

    val lights get() = data.getInt(0)
    private val passes get() = data.getInt(4)
    val phase get() = data.getInt(8)
    val updateSky get() = passes and 1 != 0
    val reflections get() = passes and 2 != 0
    val direct get() = passes and DIRECT != 0
    val bounce get() = passes and BOUNCE != 0
    val lightPipeline get() = result.getInt(12)
    val storeLighting get() = result.getInt(8) and HISTORY != 0
    val previousLighting get() = result.getFloat(188) > 0f
    val width get() = result.getInt(0)
    val height get() = result.getInt(4)
    val glow get() = result.getInt(8) and GLOW != 0
    val composite get() = result.getInt(8) and (GLOW or DIRECT or BOUNCE) != 0
    val captureConstants get() = mask.clear()
    val lightConstants get() = effects.clear()

    fun begin(): ByteBuffer = frame.clear()

    fun prepare() {
        check(frame.position() == 184)
        prepare.invoke(source, NULL, history, scene)
    }

    fun writeLights(out: ByteBuffer) {
        val bytes = lights * LightPlan.STRIDE
        out.put(out.position(), data, 16, bytes)
        out.position(out.position() + bytes)
    }

    fun writeSky(out: ByteBuffer) = out.put(0, data, 160, 128)
    fun writeSettings(out: ByteBuffer) = out.put(0, data, 288, 32)
    fun writeCamera(out: ByteBuffer) = out.put(0, data, 320, 80)

    fun capture(
        lens: Matrix4fc, rotation: Matrix4fc, width: Int, height: Int, zeroToOne: Boolean,
        lighting: WorldLighting, direct: Boolean, emitters: Boolean, stable: Boolean, shared: Boolean, blocks: Boolean,
    ): Boolean {
        var flags = 0
        if (direct) flags = flags or DIRECT
        if (emitters) flags = flags or BOUNCE
        if (stable) flags = flags or STABLE
        if (blocks) flags = flags or BLOCKS
        if (shared) flags = flags or SHARED
        lens.get(0, view.clear())
        rotation.get(64, view)
        view.position(128).putInt(width).putInt(height).putInt(if (zeroToOne) 1 else 0).putInt(flags)
            .putFloat(lighting.emission).putFloat(lighting.bloom).putInt(1280).putInt(720)
        return project.invoke(camera, scene, history, capture) != 0L
    }

    override fun close() = arena.close()

    companion object {
        const val OVERWORLD = 1
        const val VISIBLE = 2
        const val CLOUDS = 4
        const val SHADOWS = 8
        const val REFLECTIONS = 16
        const val RESET = 32
        const val ILLUMINATE = 64
        const val EMITTERS = 128
        const val WIDTH = 1024
        const val HEIGHT = 512
        const val LEVELS = 8
        private const val GLOW = 8
        private const val DIRECT = 16
        private const val BOUNCE = 32
        private const val STABLE = 64
        private const val BLOCKS = 128
        private const val SHARED = 256
        private const val HISTORY = 512
        private val prepare = Kernel("plan_sky", true)
        private val project = Kernel("plan_capture", true)
    }
}
