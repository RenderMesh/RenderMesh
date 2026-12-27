package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.xml.xmlDocument
import io.github.micheanl.rendermesh.io.ImportIssue
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.StandardCharsets.UTF_8
import org.w3c.dom.Element
import org.xml.sax.SAXParseException

internal fun ModelBuilder.colladaDocument(data: ByteBuffer): Element {
    try {
        return xmlDocument(data.slice())
    } catch (failure: SAXParseException) {
        if (data.remaining() > 16 * 1024 * 1024) throw failure
        val text = try {
            UTF_8.newDecoder().decode(data.slice()).toString()
        } catch (_: CharacterCodingException) {
            throw failure
        }
        val tag = text.repeatedOpening() ?: throw failure
        val repaired = StringBuilder(text).insert(tag.start + 1, '/')
        val root = xmlDocument(UTF_8.encode(repaired.toString()))
        report(ImportIssue.Kind.REPAIRED, "Restored closing tag for " + tag.name)
        return root
    }
}

private class Opening(val name: String, val start: Int, val end: Int, val attributed: Boolean)

private fun String.repeatedOpening(): Opening? {
    val stack = ArrayList<Opening>()
    var cursor = 0
    var match: Opening? = null
    while (cursor < length) {
        val start = indexOf('<', cursor)
        if (start == -1) break
        val delimiter = when {
            startsWith("<!--", start) -> "-->"
            startsWith("<![CDATA[", start) -> "]]>"
            startsWith("<?", start) -> "?>"
            startsWith("<!", start) -> return null
            else -> null
        }
        if (delimiter != null) {
            val end = indexOf(delimiter, start + 2)
            if (end == -1) return null
            cursor = end + delimiter.length
            continue
        }
        val end = tagEnd(start) ?: return null
        cursor = end + 1
        val content = substring(start + 1, end).trimEnd()
        if (content.endsWith('/')) continue
        if (!content.startsWith('/')) {
            if (stack.size >= 256) return null
            val name = content.takeWhile { !it.isWhitespace() }
            stack.add(Opening(name, start, end, content.length > name.length))
            continue
        }
        val name = content.substring(1)
        val top = stack.removeLastOrNull() ?: return null
        if (name == top.name) continue
        if (match != null || stack.size < 2 || top.attributed) return null
        val opening = stack.removeLast()
        if (opening.name != top.name || !opening.attributed || stack.removeLast().name != name) return null
        if (substring(top.end + 1, start).isNotBlank() || substring(opening.end + 1, top.start).isBlank()) return null
        match = top
    }
    return match.takeIf { stack.isEmpty() }
}

private fun String.tagEnd(start: Int): Int? {
    var quote: Char? = null
    for (i in start + 1 until length) {
        val c = get(i)
        when {
            c == quote -> quote = null
            quote != null -> continue
            c == '"' || c == '\'' -> quote = c
            c == '>' -> return i
            c == '<' -> return null
        }
    }
    return null
}
