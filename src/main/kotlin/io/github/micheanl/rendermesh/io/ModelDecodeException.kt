package io.github.micheanl.rendermesh.io

class ModelDecodeException internal constructor(
    val sourceName: String,
    val extension: String,
    val byteOffset: Int,
    cause: Exception,
) : IllegalArgumentException("Invalid $sourceName at byte $byteOffset: ${cause.message ?: cause}", cause)
