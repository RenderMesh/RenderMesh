package io.github.micheanl.rendermesh.minecraft

import java.lang.classfile.Annotation
import java.lang.classfile.AnnotationValue
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassModel
import java.lang.classfile.Instruction
import java.lang.classfile.MethodModel
import java.lang.classfile.Opcode
import java.lang.classfile.instruction.FieldInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.reflect.AccessFlag

private const val HOOKS = "io/github/micheanl/rendermesh/hooks/collision"
private const val API = "io/github/micheanl/rendermesh/minecraft"
private const val PROJECTILES = "net/minecraft/world/entity/projectile"
private const val HIT = "Lnet/minecraft/world/phys/HitResult;"
private const val BLOCK = "Lnet/minecraft/world/phys/BlockHitResult;"

private fun bytecode(path: String) = checkNotNull(ClassLoader.getSystemResourceAsStream("$path.class")) { path }.use {
    ClassFile.of().parse(it.readBytes())
}

private fun Annotation.field(name: String) = elements().single { it.name().stringValue() == name }.value()
private fun Annotation.entries(name: String) = (field(name) as AnnotationValue.OfArray).values()
private fun AnnotationValue.string() = (this as AnnotationValue.OfString).stringValue()
private fun MethodModel.signature() = methodName().stringValue() + methodType().stringValue()
private fun MethodModel.invocations() = code().orElseThrow().filterIsInstance<InvokeInstruction>().map {
    "L${it.owner().asInternalName()};${it.name().stringValue()}${it.type().stringValue()}"
}

private fun hook(mixin: String, kind: String, targets: Set<String>, phase: String, apiMethod: String): Annotation {
    val (method, annotation) = bytecode("$HOOKS/$mixin").methods().mapNotNull { method ->
        method.findAttribute(Attributes.runtimeVisibleAnnotations()).orElse(null)?.annotations()?.singleOrNull {
            it.className().stringValue().endsWith("/$kind;") &&
                it.entries("method").map { selector -> selector.string() }.toSet() == targets
        }?.let { method to it }
    }.single()
    if (mixin == "ProjectileMixin") check((annotation.field("cancellable") as AnnotationValue.OfBoolean).booleanValue())
    val at = (annotation.entries("at").single() as AnnotationValue.OfAnnotation).annotation()
    check(at.field("value").string() == phase)
    check(apiMethod in method.invocations())
    return at
}

fun projectileHookChecks() {
    val config = checkNotNull(ClassLoader.getSystemResourceAsStream("rendermesh.mixins.json")).bufferedReader().use { it.readText() }
    for (name in listOf("ProjectileUtilMixin", "ProjectileMixin", "AbstractArrowMixin")) {
        check("\"collision.$name\"" in config) { "Missing projectile mixin: $name" }
    }
    val trace = "L$API/ModelCollisions;trace(L$PROJECTILES/Projectile;$HIT)$HIT"
    val deflect = "L$PROJECTILES/ProjectileDeflection;"
    val impact = "L$API/ModelCollisions;impact(L$PROJECTILES/Projectile;$HIT)$deflect"
    val entity = "Lnet/minecraft/world/entity/Entity;"
    val predicate = "Ljava/util/function/Predicate;"
    val context = "Lnet/minecraft/world/level/ClipContext"
    val moves = setOf(
        "getHitResultOnMoveVector($entity$predicate)$HIT",
        "getHitResultOnMoveVector($entity$predicate$context\$Block;)$HIT",
    )
    val util = bytecode("$PROJECTILES/ProjectileUtil")
    check(util.methods().filter { it.signature() in moves }.all { it.flags().has(AccessFlag.STATIC) })
    check(util.methods().map { it.signature() }.containsAll(moves))
    hook("ProjectileUtilMixin", "ModifyReturnValue", moves, "RETURN", trace)

    val arrow = bytecode("$PROJECTILES/arrow/AbstractArrow")
    val tick = arrow.methods().single { it.signature() == "tick()V" }
    val at = hook("AbstractArrowMixin", "ModifyExpressionValue", setOf("tick()V"), "INVOKE", trace)
    val clip = at.field("target").string()
    check(clip == "Lnet/minecraft/world/level/Level;clipIncludingBorder($context;)$BLOCK")
    val calls = tick.invocations()
    check(calls.count { it == clip } == 1)
    check(calls.indexOf(clip) < calls.indexOf("L$PROJECTILES/arrow/AbstractArrow;stepMoveAndHit($BLOCK)V"))

    val target = "hitTargetOrDeflectSelf($HIT)$deflect"
    check(bytecode("$PROJECTILES/Projectile").methods().any { it.signature() == target })
    hook("ProjectileMixin", "Inject", setOf(target), "HEAD", impact)
    val mixin = bytecode("$HOOKS/AbstractArrowMixin")
    check(mixin.interfaces().any { it.asInternalName() == "$API/ArrowAccess" })
    val land = mixin.methods().single { it.signature() == "rendermeshLand()V" }.invocations()
    check(land.none { "onHitBlock" in it || "discard(" in it || "setBlock(" in it })
    for (name in listOf("setInGround(Z)V", "setPierceLevel(B)V", "resetPiercedEntities()V")) {
        check(arrow.methods().any { it.signature() == name } && land.any { it.endsWith(";$name") })
    }
    check(arrow.fields().any { it.fieldName().stringValue() == "lastState" })
    checkArrowSupport(arrow, mixin, calls)
}

private fun checkArrowSupport(arrow: ClassModel, mixin: ClassModel, tick: List<String>) {
    val state = mixin.fields().single { it.fieldType().stringValue() == "Z" }
    check(!state.flags().has(AccessFlag.STATIC))
    val checkSupport = mixin.methods().single { method ->
        method.code().isPresent && method.invocations().any { it.startsWith("L$API/ModelCollisions;shapes(") }
    }
    val instructions = checkSupport.code().orElseThrow().filterIsInstance<Instruction>()
    val guard = instructions.indexOfFirst { it is FieldInstruction && it.name() == state.fieldName() }
    val exit = instructions.indexOfFirst { it.opcode() == Opcode.RETURN }
    val probe = instructions.indexOfFirst { it is InvokeInstruction && it.name().stringValue() == "shapes" }
    check(guard >= 0 && exit in (guard + 1) until probe) { "Ordinary arrows must skip model checks" }
    val release = instructions.indexOfFirst {
        it is FieldInstruction && it.opcode() == Opcode.PUTFIELD && it.name().stringValue() == "lastState"
    }
    check(release > probe && instructions[release - 1].opcode() == Opcode.ACONST_NULL)
    val shouldFall = tick.indexOfFirst { it.endsWith(";shouldFall()Z") }
    check(shouldFall >= 0 && shouldFall < tick.indexOfFirst { it.endsWith(";startFalling()V") })
    val storage = "Lnet/minecraft/world/level/storage/"
    val methods = mapOf(
        "addAdditionalSaveData(${storage}ValueOutput;)V" to "${storage}ValueOutput;putBoolean(Ljava/lang/String;Z)V",
        "readAdditionalSaveData(${storage}ValueInput;)V" to "${storage}ValueInput;getBooleanOr(Ljava/lang/String;Z)Z",
    )
    for ((target, call) in methods) {
        check(arrow.methods().any { it.signature() == target })
        hook("AbstractArrowMixin", "Inject", setOf(target), "TAIL", call)
    }
}
