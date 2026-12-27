package io.github.micheanl.rendermesh.animation

import io.github.micheanl.rendermesh.ModelDsl
import it.unimi.dsi.fastutil.longs.LongArrayList

enum class ExpressionGroup { OTHER, BLINK, MOUTH, LOOK_AT }

enum class ExpressionOverride {
    NONE, BLOCK, BLEND;

    internal fun reduction(weight: Float) = when (this) {
        NONE -> 0f
        BLOCK -> if (weight > 0f) 1f else 0f
        BLEND -> weight
    }
}

class MorphExpression internal constructor(
    val name: String, val isBinary: Boolean, val isFlip: Boolean, val group: ExpressionGroup,
    val overrideBlink: ExpressionOverride, val overrideMouth: ExpressionOverride, val overrideLookAt: ExpressionOverride,
    private val bindings: LongArray,
) {
    val size get() = bindings.size
    private fun slot(index: Int) = (bindings[index] ushr 32).toInt()
    fun target(index: Int) = slot(index).coerceAtLeast(-1)
    fun expression(index: Int) = slot(index).let { if (it < 0 && it != Int.MIN_VALUE) it.inv() else -1 }
    fun influence(index: Int) = Float.fromBits(bindings[index].toInt())

    internal fun validate(count: Int, expressions: List<MorphExpression>) {
        for (i in bindings.indices) {
            val slot = slot(i)
            if (slot == Int.MIN_VALUE) continue
            if (slot >= 0) require(slot < count) { "Expression target out of range: $name" }
            else require(slot.inv() in expressions.indices && (isFlip || expressions[slot.inv()].isFlip)) {
                "Invalid expression link: $name"
            }
        }
    }

    internal fun accumulate(output: FloatArray, weight: Float) {
        if (isFlip || weight == 0f) return
        for (i in bindings.indices) {
            val index = slot(i)
            if (index >= 0) output[index] += weight * influence(i)
        }
    }
}

@ModelDsl
class ExpressionBuilder internal constructor() {
    private val bindings = LongArrayList()
    var isBinary = false
    var isFlip = false
    var group = ExpressionGroup.OTHER
    var overrideBlink = ExpressionOverride.NONE
    var overrideMouth = ExpressionOverride.NONE
    var overrideLookAt = ExpressionOverride.NONE

    fun bind(target: Int, influence: Float = 1f) {
        require(target >= 0)
        add(target, influence)
    }

    fun link(expression: Int, influence: Float = 1f) {
        require(expression in 0 until Int.MAX_VALUE)
        add(expression.inv(), influence)
    }

    internal fun add(slot: Int, influence: Float) {
        require(influence.isFinite())
        bindings.add((slot.toLong() shl 32) or (influence.toRawBits().toLong() and 0xffffffffL))
    }

    internal fun build(name: String) = MorphExpression(
        name, isBinary, isFlip, group, overrideBlink, overrideMouth, overrideLookAt, bindings.toLongArray(),
    )
}
