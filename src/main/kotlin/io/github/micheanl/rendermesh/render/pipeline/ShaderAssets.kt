package io.github.micheanl.rendermesh.render.pipeline

import net.minecraft.resources.Identifier

internal object ShaderAssets {
    private const val NAMESPACE = "rendermesh"
    private val directive = Regex("""(?m)^[ \t]*#include[ \t]+<([a-z0-9_.-]+):([a-z0-9_./-]+)>[ \t]*$""")

    fun id(path: String): Identifier = Identifier.fromNamespaceAndPath(NAMESPACE, path)

    fun source(path: String): String {
        val stack = mutableSetOf<String>()
        fun expand(namespace: String, name: String): String {
            val file = "/assets/$namespace/shaders/$name"
            check(stack.add(file)) { "Cyclic shader include: $file" }
            val source = checkNotNull(javaClass.getResourceAsStream(file)) { "Missing shader: $file" }
                .bufferedReader().use { it.readText() }
            val result = directive.replace(source) { match ->
                expand(match.groupValues[1], "include/" + match.groupValues[2])
            }
            stack.remove(file)
            return result
        }
        return expand(NAMESPACE, path)
    }
}
