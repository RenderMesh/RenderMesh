package io.github.micheanl.rendermesh.tools.clean

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

fun main(args: Array<String>) {
    require(args.isEmpty()) { "Run bazel run //:clean without arguments" }
    val workspace = checkNotNull(System.getenv("BUILD_WORKSPACE_DIRECTORY")) { "Run with bazel run //:clean" }
    cleanOutput(Path.of(workspace))
    println("Cleaned out/ and preserved out/run/")
}

@OptIn(ExperimentalPathApi::class)
fun cleanOutput(workspace: Path) {
    require(workspace.isAbsolute) { "Expected an absolute workspace path" }
    val out = workspace.resolve("out")
    if (Files.notExists(out, NOFOLLOW_LINKS)) return
    check(Files.isDirectory(out, NOFOLLOW_LINKS)) { "Refusing to clean a symlink or non-directory at $out" }
    val run = out.resolve("run")
    Files.newDirectoryStream(out).use { entries ->
        for (entry in entries) {
            if (entry != run) entry.deleteRecursively()
        }
    }
}
