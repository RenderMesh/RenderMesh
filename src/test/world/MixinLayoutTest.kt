package io.github.micheanl.rendermesh.world

import com.google.gson.JsonParser
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile

internal fun mixinLayoutChecks() {
    val loader = WorldCollisions::class.java.classLoader
    fun json(name: String) = checkNotNull(loader.getResourceAsStream(name)) { name }.bufferedReader().use {
        JsonParser.parseReader(it).asJsonObject
    }
    fun verify(name: String) {
        val path = name.replace('.', '/') + ".class"
        check(loader.getResource(path) != null) { "Missing mixin or entrypoint: $name" }
    }
    fun verifyMixin(name: String) {
        verify(name)
        val path = name.replace('.', '/') + ".class"
        val type = loader.getResourceAsStream(path)!!.use { ClassFile.of().parse(it.readBytes()) }
        val source = type.findAttribute(Attributes.sourceFile()).orElseThrow().sourceFile().stringValue()
        check(source.endsWith(".java")) { "Expected a Java mixin: $source" }
    }
    val metadata = json("fabric.mod.json")
    val declared = hashSetOf<String>()
    for ((_, entries) in metadata.getAsJsonObject("entrypoints").entrySet()) {
        for (entry in entries.asJsonArray) verify(entry.asJsonObject["value"].asString)
    }
    for (config in metadata.getAsJsonArray("mixins")) {
        val client = config.isJsonObject
        val manifest = json(if (client) config.asJsonObject["config"].asString else config.asString)
        val prefix = manifest["package"].asString
        check(prefix == "io.github.micheanl.rendermesh.mixins")
        manifest["plugin"]?.let { verifyMixin(it.asString) }
        for (entry in manifest.getAsJsonArray(if (client) "client" else "mixins")) {
            val name = "$prefix.${entry.asString}"
            check(declared.add(name))
            verifyMixin(name)
        }
    }
    check(declared.isNotEmpty())
}
