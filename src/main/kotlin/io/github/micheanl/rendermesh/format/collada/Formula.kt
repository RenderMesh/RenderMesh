package io.github.micheanl.rendermesh.format.collada

import kotlin.math.*

sealed interface ParameterValue {
    @JvmInline value class Real(val value: Double) : ParameterValue
    @JvmInline value class Integer(val value: Long) : ParameterValue
    @JvmInline value class Flag(val value: Boolean) : ParameterValue
    @JvmInline value class Reference(val path: String) : ParameterValue
}

class Formula internal constructor(
    val id: String,
    val sid: String,
    val name: String,
    val target: String,
    val parameters: Map<String, ParameterValue>,
    val expression: Expression,
) {
    sealed interface Expression {
        data class Constant(val number: Double) : Expression
        data class Symbol(val name: String) : Expression
        class Apply internal constructor(val operator: Operator, val arguments: List<Expression>) : Expression {
            init {
                require(arguments.size in operator.arity) { "Invalid operand count for $operator" }
            }
        }
    }

    enum class Operator(internal val arity: IntRange = 1..1) {
        PLUS(1..Int.MAX_VALUE), TIMES(1..Int.MAX_VALUE), MINUS(1..2), DIVIDE(2..2), POWER(2..2), ROOT(1..2),
        MIN(1..Int.MAX_VALUE), MAX(1..Int.MAX_VALUE), ABS, FLOOR, CEILING, LN, LOG(1..2), EXP, SIN, COS, TAN,
        ARCSIN, ARCCOS, ARCTAN, SINH, COSH, TANH, REM(2..2),
    }

    @JvmOverloads
    fun evaluate(values: Map<String, Number> = emptyMap()): Double = evaluate(values, emptyMap())

    internal fun evaluate(values: Map<String, Number>, overrides: Map<String, ParameterValue>): Double {
        fun read(name: String): Double {
            values[name]?.let { return it.toDouble() }
            return when (val value = overrides[name] ?: parameters[name]) {
                is ParameterValue.Real -> value.value
                is ParameterValue.Integer -> value.value.toDouble()
                is ParameterValue.Flag -> if (value.value) 1.0 else 0.0
                is ParameterValue.Reference -> requireNotNull(values[value.path]) { "Unbound parameter ${value.path}" }.toDouble()
                null -> error("Unknown formula symbol $name")
            }
        }
        return expression.evaluate(::read).also { require(it.isFinite()) { "Non-finite result in $id" } }
    }

    private fun Expression.evaluate(read: (String) -> Double): Double = when (this) {
        is Expression.Constant -> number
        is Expression.Symbol -> read(name)
        is Expression.Apply -> {
            val a = arguments[0].evaluate(read)
            fun second() = arguments[1].evaluate(read)
            when (operator) {
                Operator.PLUS, Operator.TIMES, Operator.MIN, Operator.MAX -> {
                    var result = a
                    for (i in 1 until arguments.size) {
                        val next = arguments[i].evaluate(read)
                        result = when (operator) {
                            Operator.PLUS -> result + next
                            Operator.TIMES -> result * next
                            Operator.MIN -> min(result, next)
                            else -> max(result, next)
                        }
                    }
                    result
                }
                Operator.MINUS -> if (arguments.size == 1) -a else a - second()
                Operator.DIVIDE -> a / second()
                Operator.REM -> a % second()
                Operator.POWER -> a.pow(second())
                Operator.ROOT -> if (arguments.size == 1) sqrt(a) else {
                    val value = second()
                    require(a != 0.0)
                    if (value < 0 && abs(a % 2) == 1.0) -(-value).pow(1 / a) else value.pow(1 / a)
                }
                Operator.ABS -> abs(a)
                Operator.FLOOR -> floor(a)
                Operator.CEILING -> ceil(a)
                Operator.LN -> ln(a)
                Operator.LOG -> if (arguments.size == 1) log10(a) else log(second(), a)
                Operator.EXP -> exp(a)
                Operator.SIN -> sin(a)
                Operator.COS -> cos(a)
                Operator.TAN -> tan(a)
                Operator.ARCSIN -> asin(a)
                Operator.ARCCOS -> acos(a)
                Operator.ARCTAN -> atan(a)
                Operator.SINH -> sinh(a)
                Operator.COSH -> cosh(a)
                Operator.TANH -> tanh(a)
            }
        }
    }
}

class FormulaInstance internal constructor(
    val sid: String, val name: String, val formula: Formula, val arguments: Map<String, ParameterValue>,
) {
    @JvmOverloads
    fun evaluate(values: Map<String, Number> = emptyMap()): Double = formula.evaluate(values, arguments)
}
