package io.github.micheanl.rendermesh.format

import io.github.micheanl.rendermesh.format.bedrock.BedrockDecoder
import io.github.micheanl.rendermesh.format.block.BlockModelDecoder
import io.github.micheanl.rendermesh.format.collada.ColladaDecoder
import io.github.micheanl.rendermesh.io.ModelDecoder

internal val builtInFormats: List<ModelDecoder> = listOf(
    BedrockDecoder, BlockModelDecoder(),
    ColladaDecoder(),
) + SceneDecoder.entries
