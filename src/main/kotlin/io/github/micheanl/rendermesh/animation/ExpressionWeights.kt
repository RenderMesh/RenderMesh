package io.github.micheanl.rendermesh.animation

import io.github.micheanl.rendermesh.ModelDsl
import io.github.micheanl.rendermesh.ModelSlots
import io.github.micheanl.rendermesh.Slot
import io.github.micheanl.rendermesh.internal.NameIndex

@ModelDsl
class ExpressionWeights internal constructor(
    private val names: NameIndex<MorphExpression>, targets: Int, private val slots: ModelSlots?,
) {
    private val expressions = names.items
    private var values = FloatArray(expressions.size)
    private var pending = FloatArray(expressions.size)
    private val flipWeights = if (expressions.any { it.isFlip }) FloatArray(expressions.size) else null
    private var next = ExpressionFrame(targets, flipWeights != null)
    internal var current = ExpressionFrame(targets, flipWeights != null)
        private set
    private var editing = false

    private fun index(slot: Slot<MorphExpression>): Int =
        requireNotNull(slots) { "Expression slots require a model state" }.expression(slot)

    operator fun get(slot: Slot<MorphExpression>): Float = get(index(slot))
    operator fun get(name: String): Float = get(names.requireIndex(name))
    operator fun get(index: Int): Float = if (editing) pending[index] else values[index]

    operator fun set(slot: Slot<MorphExpression>, amount: Float) = set(index(slot), amount)
    operator fun set(name: String, amount: Float) = set(names.requireIndex(name), amount)

    operator fun set(index: Int, amount: Float) {
        check(editing)
        require(amount.isFinite())
        pending[index] = if (!expressions[index].isBinary) amount.coerceIn(0f, 1f) else if (amount > 0.5f) 1f else 0f
    }

    fun clear() {
        check(editing)
        pending.fill(0f)
    }

    internal fun begin() {
        check(!editing)
        values.copyInto(pending)
        editing = true
    }

    @PublishedApi
    internal fun applyTo(weights: MorphWeights) {
        if (values.contentEquals(pending)) return
        mix()
        weights.updateOffsets(current, next)
        current = next.also { next = current }
        values = pending.also { pending = values }
    }

    @PublishedApi
    internal fun finish() {
        editing = false
    }

    internal fun reset() {
        check(!editing)
        values.fill(0f)
        current.reset()
    }

    private fun mix() {
        next.reset()
        val input = flipWeights?.let { resolveFlips(pending.copyInto(it)) } ?: pending
        var blink = 0f
        var mouth = 0f
        var lookAt = 0f
        for (i in input.indices) {
            val weight = input[i]
            if (weight == 0f) continue
            val expression = expressions[i]
            blink += expression.overrideBlink.reduction(weight)
            mouth += expression.overrideMouth.reduction(weight)
            lookAt += expression.overrideLookAt.reduction(weight)
        }
        for (i in input.indices) {
            val weight = input[i]
            if (weight == 0f) continue
            val expression = expressions[i]
            val reduced = when (expression.group) {
                ExpressionGroup.BLINK -> blink
                ExpressionGroup.MOUTH -> mouth
                ExpressionGroup.LOOK_AT -> lookAt
                ExpressionGroup.OTHER -> 0f
            }
            if (reduced >= 1f || reduced > 0f && expression.isBinary) continue
            expression.accumulate(next.offsets, weight * (1f - reduced))
        }
    }

    private fun resolveFlips(input: FloatArray): FloatArray {
        fun select(flip: MorphExpression, weight: Float) {
            val index = minOf(flip.size - 1, ((flip.size + 1) * weight.coerceIn(0f, 1f)).toInt() - 1)
            if (index < 0) return
            val expression = flip.expression(index)
            val target = flip.target(index)
            if (expression >= 0) input[expression] = flip.influence(index)
            if (target >= 0) checkNotNull(next.replacements)[target] = flip.influence(index)
        }
        for (i in input.indices) {
            val weight = input[i]
            if (weight == 0f) continue
            val expression = expressions[i]
            if (expression.isFlip) select(expression, weight)
            else for (j in 0 until expression.size) {
                val link = expression.expression(j)
                if (link >= 0) select(expressions[link], weight * expression.influence(j))
            }
        }
        return input
    }
}

internal class ExpressionFrame(size: Int, flips: Boolean) {
    val offsets = FloatArray(size)
    val replacements = if (flips) FloatArray(size) { Float.NaN } else null

    fun value(target: Int, base: Float): Float {
        val replaced = replacements?.get(target) ?: Float.NaN
        return (if (replaced.isNaN()) base else replaced) + offsets[target]
    }

    fun reset() {
        offsets.fill(0f)
        replacements?.fill(Float.NaN)
    }
}
