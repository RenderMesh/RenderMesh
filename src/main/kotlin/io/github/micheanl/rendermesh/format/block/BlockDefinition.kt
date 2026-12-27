package io.github.micheanl.rendermesh.format.block

import io.github.micheanl.rendermesh.ModelDocument
import io.github.micheanl.rendermesh.ModelDsl
import io.github.micheanl.rendermesh.material.Material

data class SpriteReference(val sprite: String, val forceTranslucent: Boolean = false) {
    init {
        require(sprite.isNotBlank() && sprite != "#")
    }
}

@ModelDsl
class TextureBindings internal constructor() {
    internal val values = linkedMapOf<String, SpriteReference>()

    operator fun set(slot: String, sprite: String) = bind(slot, sprite)

    fun bind(slot: String, sprite: String, translucent: Boolean = false) {
        val key = slot.removePrefix("#")
        require(key.isNotBlank())
        values[key] = SpriteReference(sprite, translucent)
    }

    fun layer(index: Int, sprite: String, translucent: Boolean = false) {
        require(index >= 0)
        bind("layer$index", sprite, translucent)
    }
}

class BlockDefinition internal constructor(
    val kind: Kind,
    val parents: List<String>,
    val textures: Map<String, SpriteReference>,
    val resolved: Map<String, SpriteReference>,
    val openSlots: Set<String>,
    val particle: Material?,
    val ambientOcclusion: Boolean,
    val guiLight: GuiLight,
    val builtIn: String?,
    val specialRenderers: List<SpecialRenderer>,
) : ModelDocument {
    enum class Kind { ELEMENTS, GENERATED, PARTICLE, DISPLAY, BUILTIN }
    enum class GuiLight { FRONT, SIDE }
}
