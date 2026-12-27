package io.github.micheanl.rendermesh.io

import io.github.micheanl.rendermesh.ModelBuilder

interface ModelDecoder {
    val extensions: Set<String>
    fun decode(source: ModelInput, mesh: ModelBuilder)
}
