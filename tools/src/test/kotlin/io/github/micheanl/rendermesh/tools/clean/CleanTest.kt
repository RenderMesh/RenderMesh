package io.github.micheanl.rendermesh.tools.clean

import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
fun main() {
    val workspace = Files.createTempDirectory("rendermesh-clean")
    try {
        val out = workspace.resolve("out")
        cleanOutput(workspace)
        check(Files.notExists(out))

        val run = out.resolve("run")
        val saves = Files.createDirectories(run.resolve("client/saves/mesh"))
        val level = Files.writeString(saves.resolve("level.dat"), "world")
        val external = Files.createDirectories(workspace.resolve("external"))
        val sentinel = Files.writeString(external.resolve("keep"), "untouched")
        val nested = Files.createDirectories(out.resolve("target/run"))
        Files.createSymbolicLink(nested.resolve("link"), run)
        Files.createSymbolicLink(out.resolve("bazel-bin"), external)
        Files.createSymbolicLink(out.resolve("broken"), workspace.resolve("missing"))
        Files.createFile(out.resolve(".cache"))
        Files.createFile(out.resolve("runner.jar"))

        repeat(2) { cleanOutput(workspace) }
        Files.newDirectoryStream(out).use { check(it.single() == run) }
        check(Files.readString(level) == "world")
        check(Files.readString(sentinel) == "untouched")

        Files.move(out, workspace.resolve("saved"))
        Files.createSymbolicLink(out, external)
        check(runCatching { cleanOutput(workspace) }.isFailure)
        check(Files.readString(sentinel) == "untouched")
    } finally {
        workspace.deleteRecursively()
    }
}
