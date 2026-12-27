package io.github.micheanl.rendermesh.preview.commands

internal class CommandSpec(val name: String, val usage: String = "", val batch: Boolean = false)

internal data class Invocation(val name: String, val args: List<String> = emptyList()) {
    val text get() = (listOf(name) + args).joinToString(" ", transform = ::quoteArgument)
}

internal fun quoteArgument(value: String): String {
    if (value.isNotEmpty() && value.none { it.isWhitespace() || it in "'\";\\" }) return value
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

internal class CommandSyntax(val offset: Int) : IllegalArgumentException()

internal fun parseCommands(text: String): List<Invocation> {
    if (text.length > 16384) throw CommandSyntax(16384)
    val output = ArrayList<Invocation>()
    var start = 0
    var quoted = -1
    var hasToken = false
    val words = ArrayList<String>()
    val value = StringBuilder()
    fun finish() {
        if (!hasToken) return
        words.add(value.toString())
        value.clear()
        hasToken = false
    }
    fun flush() {
        finish()
        if (words.isNotEmpty()) {
            if (output.size >= 256) throw CommandSyntax(start)
            output.add(Invocation(words.first().lowercase(), words.drop(1)))
        }
        words.clear()
    }
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c == '\\' && text.getOrNull(i + 1)?.let { it in "'\"\\; " } == true -> {
                hasToken = true
                value.append(text[++i])
            }
            quoted >= 0 -> if (text[quoted] == c) quoted = -1 else value.append(c)
            c == ';' || c == '\n' || c == '\r' -> {
                flush()
                start = i + 1
            }
            c.isWhitespace() -> finish()
            c == '/' && words.isEmpty() && !hasToken && text.substring(start, i).isBlank() -> Unit
            else -> {
                hasToken = true
                if (c == '"' || c == '\'') quoted = i else value.append(c)
            }
        }
        i++
    }
    if (quoted >= 0) throw CommandSyntax(quoted)
    flush()
    return output
}
