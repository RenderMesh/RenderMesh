package io.github.micheanl.rendermesh.format.block

import io.github.micheanl.rendermesh.io.ResourceResolver
import org.joml.Matrix4fc

interface BlockResources : ResourceResolver {
    fun specialRenderers(model: String): List<SpecialRenderer>
}

class ItemCondition(
    val property: String, parameters: Map<String, String>, values: Set<String>, val inverted: Boolean,
) {
    val parameters: Map<String, String> = java.util.Map.copyOf(parameters)
    val values: Set<String> = java.util.Set.copyOf(values)

    fun accepts(value: String?) = (value != null && value in values) != inverted
}

class SpecialRenderer(
    val item: String,
    val type: String,
    parameters: Map<String, String>,
    conditions: List<ItemCondition>,
    val transformation: Matrix4fc,
) {
    val parameters: Map<String, String> = java.util.Map.copyOf(parameters)
    val conditions: List<ItemCondition> = java.util.List.copyOf(conditions)

    inline fun matches(resolve: (ItemCondition) -> String?) = conditions.all { it.accepts(resolve(it)) }
}
