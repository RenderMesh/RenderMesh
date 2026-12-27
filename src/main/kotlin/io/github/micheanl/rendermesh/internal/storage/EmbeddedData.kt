package io.github.micheanl.rendermesh.internal.storage

import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.util.Base64

internal fun Arena.decodeBase64(data: String): ByteBuffer {
    var start = 0
    if (data.startsWith("data:")) {
        val comma = data.indexOf(',')
        require(comma >= 12 && data.regionMatches(comma - 7, ";base64", 0, 7, ignoreCase = true)) { "Invalid data URI" }
        start = comma + 1
    }
    val out = allocate(decodedSize(data, start), 16).asByteBuffer()
    out.appendBase64(data, start)
    return out.flip()
}

internal fun Arena.decodeFragments(fragments: List<String>): ByteBuffer {
    val chunks = buildList {
        var carry: StringBuilder? = null
        for (item in fragments) {
            if (item.isEmpty()) continue
            if (carry == null && item.length % 4 == 0) add(item)
            else {
                val pending = (carry ?: StringBuilder()).append(item)
                if (pending.length % 4 == 0) {
                    add(pending.toString())
                    carry = null
                } else carry = pending
            }
        }
        carry?.let { add(it.toString()) }
    }
    val size = chunks.sumOf { decodedSize(it, 0) }
    require(size in 1..Int.MAX_VALUE.toLong())
    val out = allocate(size, 16).asByteBuffer()
    for (chunk in chunks) out.appendBase64(chunk, 0)
    return out.flip()
}

private fun decodedSize(data: String, start: Int): Long {
    val length = data.length - start
    require(length >= 2 && length % 4 != 1) { "Invalid Base64 length" }
    val padding = when {
        data.endsWith("==") -> 2
        data.endsWith('=') -> 1
        else -> 0
    }
    require(padding == 0 || length % 4 == 0)
    return length * 3L / 4 - padding
}

private fun ByteBuffer.appendBase64(data: String, from: Int) {
    var start = from
    val decoder = Base64.getDecoder()
    var input = ByteArray(minOf(data.length - start, 16384))
    val output = ByteArray(input.size * 3 / 4)
    while (start < data.length) {
        if (data.length - start < input.size) input = ByteArray(data.length - start)
        for (i in input.indices) {
            val code = data[start + i].code
            require(code < 128)
            input[i] = code.toByte()
        }
        val count = decoder.decode(input, output)
        start += input.size
        require(start == data.length || count == output.size) { "Unexpected Base64 padding" }
        put(output, 0, count)
    }
}
