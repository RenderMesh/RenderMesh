package example

import java.nio.file.Files
import java.nio.file.Path

fun main() {
    val dir = Path.of(System.getenv("TEST_TMPDIR"))
    val file = Files.writeString(dir.resolve("triangle.off"), "OFF\n3 1 0\n0 0 0\n1 0 0\n0 1 0\n3 0 1 2\n")
    check(RenderMeshExample.triangleCount(file) == 1)
    check(RenderMeshJavaExample.triangleCount(file) == 1)
    check(runCatching { RenderMeshExample.triangleCount(dir.resolve("missing.glb")) }.isFailure)
    Files.delete(file)
}
