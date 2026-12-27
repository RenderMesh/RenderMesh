package io.github.micheanl.rendermesh.tools.inspector

import io.github.micheanl.rendermesh.RenderAPI
import java.nio.file.Path
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val loader = RenderAPI()
    if (args.isEmpty()) {
        println(loader.extensions.sorted().joinToString(" "))
        return
    }

    val cwd = Path.of(System.getenv("BUILD_WORKING_DIRECTORY") ?: "")
    var failed = false
    for (name in args) {
        try {
            loader.load(cwd.resolve(name)).use { model ->
                val mesh = model.mesh
                println("$name  vertices=${mesh.vertexCount}  triangles=${mesh.triangleCount}  " +
                    "parts=${model.parts.size}  joints=${model.skeleton?.size ?: 0}  morphs=${model.morphs.size}  " +
                    "bodies=${model.dynamics.bodies.size}  cloth=${model.dynamics.cloth.size}  " +
                    "meshBytes=${mesh.byteSize}  ${mesh.bounds}")
            }
        } catch (error: Exception) {
            failed = true
            System.err.println("$name  $error")
        }
    }
    if (failed) exitProcess(1)
}
