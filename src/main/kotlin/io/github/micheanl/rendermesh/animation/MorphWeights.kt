package io.github.micheanl.rendermesh.animation

import io.github.micheanl.rendermesh.ModelSlots
import io.github.micheanl.rendermesh.internal.NameIndex

class MorphWeights internal constructor(
    private val names: NameIndex<MorphTarget>, private val expressionNames: NameIndex<MorphExpression>,
    private val slots: ModelSlots? = null,
) {
    @JvmOverloads
    constructor(targets: List<MorphTarget>, expressions: List<MorphExpression> = emptyList()) :
        this(NameIndex.of(targets, MorphTarget::name), NameIndex.of(expressions, MorphExpression::name))

    val targets = names.items
    val expressions = expressionNames.items
    private var mixer: ExpressionWeights? = null
    private val values = FloatArray(targets.size) { targets[it].defaultWeight }
    private val influences = if (targets.any { it.reducedBy != null }) FloatArray(targets.size) else null
    private var composed = -1L
    private val defaultCount = values.count { it != 0f }
    var activeCount = defaultCount
        private set
    var revision = 0L
        private set

    fun indexOf(name: String) = names[name]

    operator fun get(target: Int) = mixer?.current?.value(target, values[target]) ?: values[target]

    fun influence(target: Int): Float {
        val result = influences ?: return get(target)
        if (composed != revision) {
            var previous: IntRange? = null
            var factor = 1f
            for (i in targets.indices.reversed()) {
                val layer = targets[i].reducedBy
                if (previous != layer) {
                    if (layer == null) factor = 1f else {
                        var base = 1f
                        for (j in layer) base -= get(j)
                        factor *= base
                    }
                    previous = layer
                }
                result[i] = get(i) * factor
                require(result[i].isFinite()) { "Morph layer overflow" }
            }
            composed = revision
        }
        return result[target]
    }

    @PublishedApi
    internal fun beginExpressions(): ExpressionWeights {
        val active = mixer ?: ExpressionWeights(expressionNames, targets.size, slots).also { mixer = it }
        active.begin()
        return active
    }

    inline fun expressions(configure: ExpressionWeights.() -> Unit) {
        val active = beginExpressions()
        try {
            active.configure()
            active.applyTo(this)
        } finally {
            active.finish()
        }
    }

    internal fun updateOffsets(previous: ExpressionFrame, next: ExpressionFrame) {
        for (i in values.indices) require(next.value(i, values[i]).isFinite())
        for (i in values.indices) changed(previous.value(i, values[i]), next.value(i, values[i]))
    }

    operator fun set(target: Int, weight: Float) {
        require(weight.isFinite())
        if (values[target] == weight) return
        val result = mixer?.current?.value(target, weight) ?: weight
        require(result.isFinite())
        changed(get(target), result)
        values[target] = weight
    }

    private fun changed(previous: Float, weight: Float) {
        if (previous == weight) return
        if (previous == 0f) ++activeCount
        if (weight == 0f) --activeCount
        ++revision
    }

    fun reset() {
        if (defaultCount == 0) return clear()
        var dirty = false
        for (i in values.indices) {
            val default = targets[i].defaultWeight
            if (get(i) != default) dirty = true
        }
        mixer?.reset()
        for (i in values.indices) values[i] = targets[i].defaultWeight
        activeCount = defaultCount
        if (dirty) ++revision
    }

    fun clear() {
        if (activeCount == 0 && mixer == null) return
        mixer?.reset()
        values.fill(0f)
        if (activeCount == 0) return
        activeCount = 0
        ++revision
    }
}
