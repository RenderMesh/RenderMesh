package io.github.micheanl.rendermesh.minecraft

import java.lang.classfile.Annotation
import java.lang.classfile.AnnotationValue
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.lang.classfile.MethodModel
import java.lang.classfile.instruction.InvokeInstruction

private fun Annotation.argument(name: String) = elements().single { it.name().stringValue() == name }.value()

private fun Annotation.only(name: String) = (argument(name) as AnnotationValue.OfArray).values().single()

private fun MethodModel.calls() = code().orElseThrow().filterIsInstance<InvokeInstruction>().map {
    "L${it.owner().asInternalName()};${it.name().stringValue()}${it.type().stringValue()}"
}

fun llamaSpitHookChecks() {
    fun inspect(name: String) = checkNotNull(ClassLoader.getSystemResourceAsStream("$name.class")) { name }
        .use { ClassFile.of().parse(it.readBytes()) }
    val projectile = "net/minecraft/world/entity/projectile"
    val spit = "$projectile/LlamaSpit"
    val hit = "Lnet/minecraft/world/phys/HitResult;"
    val deflection = "L$projectile/ProjectileDeflection;"
    val velocity = "Lnet/minecraft/world/phys/Vec3;"
    val impact = "L$spit;hitTargetOrDeflectSelf($hit)$deflection"
    val tick = inspect(spit).methods().single { it.methodName().stringValue() == "tick" && it.methodType().stringValue() == "()V" }
    val calls = tick.calls()
    val collision = calls.indexOf(impact)
    check(calls.count { it == impact } == 1)
    check(calls.indexOf("L$spit;getDeltaMovement()$velocity") in 0 until collision)
    check(calls.indexOf("L$spit;setDeltaMovement(${velocity})V") > collision)
    check(calls.indexOf("L$spit;setPos(DDD)V") > collision)

    val root = "io/github/micheanl/rendermesh"
    val callback = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;"
    val handler = inspect("$root/hooks/collision/LlamaSpitMixin").methods().single {
        it.methodType().stringValue() == "($callback$hit)V"
    }
    val inject = handler.findAttribute(Attributes.runtimeVisibleAnnotations()).orElseThrow().annotations()
        .single { it.className().stringValue().endsWith("/Inject;") }
    check((inject.only("method") as AnnotationValue.OfString).stringValue() == "tick()V")
    check((inject.argument("cancellable") as AnnotationValue.OfBoolean).booleanValue())
    val at = (inject.only("at") as AnnotationValue.OfAnnotation).annotation()
    check((at.argument("value") as AnnotationValue.OfString).stringValue() == "INVOKE")
    check((at.argument("target") as AnnotationValue.OfString).stringValue() == impact)
    val annotations = handler.findAttribute(Attributes.runtimeInvisibleParameterAnnotations()).orElseThrow()
    check(annotations.parameterAnnotations().last().any { it.className().stringValue().endsWith("/Local;") })
    val handling = handler.calls()
    val resolve = "L$root/minecraft/ModelCollisions;impact(L$projectile/Projectile;$hit)$deflection"
    check(handling.indexOf(resolve) in 0 until handling.indexOf("${callback}cancel()V"))
}
