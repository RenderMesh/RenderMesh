package io.github.micheanl.rendermesh

import io.github.micheanl.rendermesh.format.builtInFormats
import io.github.micheanl.rendermesh.io.ModelDecoder
import io.github.micheanl.rendermesh.io.ModelInput

@ModelDsl
class DecoderRegistry @PublishedApi internal constructor(includeBuiltIns: Boolean) {
    private val decoders = if (includeBuiltIns) builtInFormats.toMutableList() else mutableListOf()

    fun register(decoder: ModelDecoder) {
        decoders.add(decoder)
    }

    fun format(extension: String, vararg aliases: String, decode: ModelBuilder.(ModelInput) -> Unit) {
        val names = buildSet {
            add(extension)
            for (alias in aliases) require(add(alias)) { "Duplicate model extension: $alias" }
        }
        register(object : ModelDecoder {
            override val extensions = names
            override fun decode(source: ModelInput, mesh: ModelBuilder) = mesh.decode(source)
        })
    }

    inline fun <T> format(
        extension: String, vararg aliases: String, crossinline read: (ModelInput) -> T, crossinline emit: ModelBuilder.(T) -> Unit,
    ) = format(extension, *aliases) { input -> emit(read(input)) }

    @PublishedApi
    internal fun build() = RenderAPI(decoders)
}
