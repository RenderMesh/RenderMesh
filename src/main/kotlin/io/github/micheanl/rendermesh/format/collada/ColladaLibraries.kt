package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.io.ImportIssue
import io.github.micheanl.rendermesh.io.ModelInput
import io.github.micheanl.rendermesh.io.relativeResource
import java.net.URI
import java.nio.file.Path
import org.w3c.dom.Element

internal class ColladaLibraries(private val source: ModelInput, private val mesh: ModelBuilder) {
    private val paths = linkedMapOf(source.name.substringAfterLast('/').substringAfter(':') to "")
    private val pending = ArrayDeque<String>()

    fun link(root: Element) {
        qualify(root, "", "")
        var budget = 256L * 1024 * 1024
        while (pending.isNotEmpty()) {
            val path = pending.removeFirst()
            val bytes = source.resource(path)
            if (bytes == null) {
                mesh.report(ImportIssue.Kind.MISSING_RESOURCE, "Missing COLLADA library $path")
                continue
            }
            budget -= bytes.remaining()
            require(budget >= 0) { "COLLADA dependency limit exceeded" }
            val external = mesh.colladaDocument(bytes)
            require(external.localName == "COLLADA") { "Invalid COLLADA library $path" }
            qualify(external, path, paths.getValue(path))
            for (library in external.children().filter { it.localName.startsWith("library_") }.toList()) {
                root.appendChild(root.ownerDocument.adoptNode(library))
            }
        }
    }

    private fun qualify(root: Element, owner: String, prefix: String) {
        val nodes = root.getElementsByTagNameNS("*", "*")
        val ids = mutableSetOf<String>()
        if (prefix.isNotEmpty()) {
            for (i in 0 until nodes.length) {
                val element = nodes.item(i) as Element
                if (element.hasAttribute("id")) ids += element.id()
            }
        }
        fun qualifyId(id: String) = if (id in ids) prefix + id else id
        fun resolve(ref: String): String {
            if (ref.startsWith('#')) return if (prefix.isEmpty()) ref else "#" + qualifyId(ref.substring(1))
            val split = ref.indexOf('#')
            if (split <= 0 || !ref.substring(0, split).endsWith(".dae", true)) return ref
            val path = relative(owner, ref.substring(0, split))
            val scope = paths.getOrPut(path) {
                require(paths.size < 256) { "Too many COLLADA documents" }
                pending.addLast(path)
                "@${paths.size}:"
            }
            return "#$scope${ref.substring(split + 1)}"
        }
        val rewrite = mutableListOf<Pair<Element, String>>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as Element
            val kind = element.localName
            if (prefix.isNotEmpty() && element.hasAttribute("id")) element.setAttribute("id", prefix + element.id())
            for (key in references) {
                if (!element.hasAttribute(key)) continue
                val old = element.getAttribute(key)
                val updated = when {
                    kind == "channel" && key == "target" && prefix.isNotEmpty() ->
                        qualifyId(old.substringBefore('/')) + old.substringAfter('/', "").let { if (it.isEmpty()) "" else "/$it" }
                    else -> resolve(old)
                }
                if (old != updated) element.setAttribute(key, updated)
            }
            if (kind == "skeleton") {
                val ref = element.textContent.trim()
                val updated = resolve(ref)
                if (ref != updated) rewrite.add(element to updated)
            }
            if (prefix.isEmpty()) continue
            when (kind) {
                "IDREF_array" -> rewrite.add(element to element.textContent.trim().split(whitespace).joinToString(" ", transform = ::qualifyId))
                "texture" -> {
                    val texture = element.getAttribute("texture")
                    if (texture in ids) element.setAttribute("texture", prefix + texture)
                }
                "init_from" -> {
                    val text = element.textContent.trim()
                    if (text in ids) rewrite.add(element to (prefix + text))
                    else if ((element.parentNode as? Element)?.localName == "image" && '/' in owner &&
                        !text.startsWith('/') && ':' !in text) {
                        rewrite.add(element to relative(owner, text))
                    }
                }
            }
        }
        for ((item, value) in rewrite) item.textContent = value
    }

    private fun relative(owner: String, reference: String): String {
        val uri = URI(reference.replace('\\', '/').replace(" ", "%20"))
        require(!uri.isAbsolute && uri.authority == null && uri.query == null && !uri.path.startsWith('/'))
        return source.relativeResource(Path.of(owner.substringBeforeLast('/', "")).resolve(uri.path))
    }

    private companion object {
        val references = arrayOf("url", "source", "target", "convex_hull_of")
        val whitespace = Regex("\\s+")
    }
}
