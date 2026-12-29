package example

import io.github.micheanl.rendermesh.PlacedModel
import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.RenderDSL
import java.nio.file.Path
import org.joml.Vector3dc

class RenderMeshExample private constructor(private val placed: PlacedModel) : AutoCloseable {
    constructor(path: Path, x: Double, y: Double, z: Double) : this(RenderAPI().place(path, x, y, z))

    fun play(clip: String) {
        placed.play(clip, loop = true)
    }

    fun advance(seconds: Float) {
        placed.advance(seconds)
    }

    fun moveBy(delta: Vector3dc) {
        placed.moveBy(delta)
    }

    override fun close() = placed.close()

    companion object {
        @JvmStatic
        fun triangleCount(path: Path): Int = RenderAPI().load(path).use { it.mesh.triangleCount }

        @JvmStatic
        fun triangle(x: Double, y: Double, z: Double): RenderMeshExample {
            val white = RenderDSL.material { unlit = true }
            return RenderMeshExample(RenderDSL.place(x, y, z) {
                part(white) {
                    triangle(vertex(0f, 0f, 0f), vertex(1f, 0f, 0f), vertex(0f, 1f, 0f))
                }
            })
        }

        @JvmStatic
        fun main(args: Array<String>) {
            require(args.size == 1) { "Expected a model path" }
            println(triangleCount(Path.of(args[0])))
        }
    }
}
