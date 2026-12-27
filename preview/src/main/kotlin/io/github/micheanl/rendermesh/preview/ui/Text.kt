package io.github.micheanl.rendermesh.preview.ui

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal object Text {
    private val defaults by lazy {
        checkNotNull(Text::class.java.getResourceAsStream("/assets/rendermesh_preview/lang/en_us.json"))
            .bufferedReader().use { input -> Json.parseToJsonElement(input.readText()).jsonObject }
    }
    var resolve: (String) -> String = { defaults[it]?.jsonPrimitive?.content ?: it }
}

internal fun tr(name: String, vararg args: Any?): String {
    val template = Text.resolve("rendermesh_preview.$name")
    return if (args.isEmpty()) template else String.format(Locale.ROOT, template, *args)
}
