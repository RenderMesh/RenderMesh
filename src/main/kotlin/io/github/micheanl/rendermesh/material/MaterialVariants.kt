package io.github.micheanl.rendermesh.material

class MaterialVariants(names: List<String>, val selected: String? = null) {
    val names: List<String> = java.util.List.copyOf(names)
    val index = selected?.let { this.names.indexOf(it) } ?: -1

    init {
        require(selected == null || index >= 0) { "Unknown material variant: $selected" }
    }

    companion object {
        val EMPTY = MaterialVariants(emptyList())
    }
}
