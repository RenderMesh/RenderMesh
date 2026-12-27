package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.format.collada.Formula.Expression
import io.github.micheanl.rendermesh.format.xml.*
import org.w3c.dom.Element

internal fun Element.sid() = getAttribute("sid")

internal fun Element.parameters(tag: String = "newparam"): Map<String, ParameterValue> = buildMap {
    for (parameter in children(tag)) {
        val key = if (tag == "newparam") parameter.sid() else parameter.ref("ref")
        val item = parameter.children().firstOrNull() ?: continue
        val value = item.textContent.trim()
        val parsed = when (item.localName) {
            "float" -> ParameterValue.Real(value.toDouble().also { require(it.isFinite()) })
            "int" -> ParameterValue.Integer(value.toLong())
            "bool" -> ParameterValue.Flag(when (value) {
                "1", "true" -> true
                "0", "false" -> false
                else -> error("Invalid boolean value $value")
            })
            "SIDREF", "param" -> ParameterValue.Reference(value.ifEmpty { item.ref("ref") })
            else -> error("Unsupported parameter type ${item.localName}")
        }
        require(key.isNotEmpty() && put(key, parsed) == null) { "Invalid or duplicate parameter $key" }
    }
}

internal fun Element.formulas(): Map<String, Formula> = buildMap {
    for (item in children("formula")) {
        val target = item.child("target")?.child("param")
        val expression = item.child("technique_common")?.child("math")?.children()?.singleOrNull()
        val id = item.id().ifEmpty { item.sid() }
        val formula = Formula(
            id, item.sid(), item.getAttribute("name"),
            target?.let { it.textContent.trim().ifEmpty { it.ref("ref") } }.orEmpty(), item.parameters(),
            requireNotNull(expression) { "Missing expression in formula $id" }.expression(0),
        )
        require(id.isNotEmpty() && put(id, formula) == null) { "Invalid or duplicate formula $id" }
    }
}

private fun Element.expression(depth: Int): Expression {
    require(depth < 128) { "MathML expression too deep" }
    return when (localName) {
        "cn" -> Expression.Constant(textContent.trim().toDouble().also { require(it.isFinite()) })
        "pi" -> Expression.Constant(Math.PI)
        "exponentiale" -> Expression.Constant(Math.E)
        "ci", "csymbol" -> Expression.Symbol(textContent.trim().also { require(it.isNotBlank()) })
        "apply" -> {
            val items = children().iterator()
            val operator = Formula.Operator.valueOf(items.next().localName.uppercase())
            val arguments = buildList {
                for (item in items) {
                    val operand = when (item.localName) {
                        "degree" -> item.children().single().also { require(isEmpty() && operator == Formula.Operator.ROOT) }
                        "logbase" -> item.children().single().also { require(isEmpty() && operator == Formula.Operator.LOG) }
                        else -> item
                    }
                    add(operand.expression(depth + 1))
                }
            }
            Expression.Apply(operator, arguments)
        }
        else -> error("Unsupported MathML element $localName")
    }
}
