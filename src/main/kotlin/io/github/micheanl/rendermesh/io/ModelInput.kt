package io.github.micheanl.rendermesh.io

import io.github.micheanl.rendermesh.material.PbrFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

fun interface ResourceResolver {
    fun resolve(path: String): ByteBuffer?
}

class ModelInput(
    val name: String,
    val data: ByteBuffer,
    val pbrFormat: PbrFormat?,
    val materialVariant: String?,
    internal val resources: ResourceResolver,
) {
    constructor(name: String, data: ByteBuffer, pbrFormat: PbrFormat?, resources: ResourceResolver) :
        this(name, data, pbrFormat, null, resources)

    @JvmOverloads
    constructor(name: String, data: ByteBuffer, resources: ResourceResolver = ResourceResolver { null }) :
        this(name, data, null, resources)

    internal fun fork() = ModelInput(name, data.view(), pbrFormat, materialVariant, resources)

    fun resource(path: String): ByteBuffer? = resources.resolve(path.replace('\\', '/'))?.view()

    private fun ByteBuffer.view() = slice().asReadOnlyBuffer().order(LITTLE_ENDIAN)
}
