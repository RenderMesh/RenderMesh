package io.github.micheanl.rendermesh.format.xml

import io.github.micheanl.rendermesh.io.ByteBufferInputStream
import java.nio.ByteBuffer
import java.util.StringTokenizer
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

internal fun xmlDocument(data: ByteBuffer): Element {
    val factory = DocumentBuilderFactory.newDefaultInstance()
    factory.isNamespaceAware = true
    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
    factory.setAttribute("jdk.xml.dtd.support", "deny")
    factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
    factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
    val builder = factory.newDocumentBuilder()
    builder.setErrorHandler(object : DefaultHandler() {
        override fun error(e: SAXParseException) = throw e
        override fun fatalError(e: SAXParseException) = throw e
    })
    return builder.parse(ByteBufferInputStream(data)).documentElement
}

internal fun Element.children(name: String? = null): Sequence<Element> = sequence {
    var node = firstChild
    while (node != null) {
        if (node is Element && (name == null || node.localName == name)) yield(node)
        node = node.nextSibling
    }
}

internal fun Element.child(name: String) = children(name).firstOrNull()
internal fun Element.id(): String = getAttribute("id")
internal fun Element.ref(key: String = "url") = getAttribute(key).removePrefix("#")
internal fun Element.int(key: String, fallback: Int = -1) = if (hasAttribute(key)) getAttribute(key).toInt() else fallback
internal fun Element.float(key: String, fallback: Float = 0f) = if (hasAttribute(key)) getAttribute(key).toFloat() else fallback

internal fun String.floats(): FloatArray {
    val tokens = StringTokenizer(this, " ,\t\n\r")
    return FloatArray(tokens.countTokens()) { tokens.nextToken().toFloat() }
}

internal fun String.ints(): IntArray {
    val tokens = StringTokenizer(this, " ,\t\n\r")
    return IntArray(tokens.countTokens()) { tokens.nextToken().toInt() }
}
