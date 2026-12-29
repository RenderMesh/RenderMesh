package io.github.micheanl.rendermesh.test

import java.lang.classfile.Annotation
import java.lang.classfile.AnnotationValue
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.lang.classfile.instruction.InvokeInstruction

private fun shaderClass(name: String) = checkNotNull(ClassLoader.getSystemResourceAsStream("$name.class")) { name }.use {
    ClassFile.of().parse(it.readBytes())
}

private fun Annotation.element(name: String) = elements().single { it.name().stringValue() == name }.value()
private fun AnnotationValue.single() = (this as AnnotationValue.OfArray).values().single()
private fun AnnotationValue.text() = (this as AnnotationValue.OfString).stringValue()

internal fun shaderHooks() {
    aetheriumSceneHooks()
    for ((loader, root) in listOf("Iris" to "net/irisshaders/iris", "Aetherium" to "dev/spacebod/aetherium/shaders")) {
        val mixin = shaderClass("io/github/micheanl/rendermesh/mixins/shader/${loader}ProgramSetMixin")
        val hook = mixin.methods().flatMap {
            it.findAttribute(Attributes.runtimeVisibleAnnotations()).orElse(null)?.annotations().orEmpty()
        }.single { it.className().stringValue() == "Lorg/spongepowered/asm/mixin/injection/ModifyArgs;" }
        val selector = hook.element("method").single().text()
        val at = (hook.element("at").single() as AnnotationValue.OfAnnotation).annotation()
        val constructor = at.element("target").text()
        val programs = shaderClass("$root/shaderpack/programs/ProgramSet")
        val targets = programs.methods().filter { it.methodName().stringValue() == selector.removeSuffix("*") }
            .take(if (selector.endsWith('*')) Int.MAX_VALUE else 1)
        val calls = targets.flatMap { it.code().orElseThrow().elementList() }.filterIsInstance<InvokeInstruction>()
        val matches = calls.count {
            "L${it.owner().asInternalName()};${it.name().stringValue()}${it.type().stringValue()}" == constructor
        }
        check(matches == 1) { "$loader $selector matched $matches calls to $constructor" }
    }
}

private fun aetheriumSceneHooks() {
    val config = checkNotNull(ClassLoader.getSystemResourceAsStream("rendermesh.client.mixins.json")).bufferedReader().use {
        it.readText()
    }
    fun hook(mixin: String, target: String, phase: String = "RETURN") {
        check("\"shader.$mixin\"" in config) { "$mixin missing from the client mixins" }
        val hooks = shaderClass("io/github/micheanl/rendermesh/mixins/shader/$mixin").methods().flatMap {
            it.findAttribute(Attributes.runtimeVisibleAnnotations()).orElse(null)?.annotations().orEmpty()
        }.filter { it.className().stringValue() == "Lorg/spongepowered/asm/mixin/injection/Inject;" }
        val injector = hooks.single { it.element("method").single().text() == target }
        val at = (injector.element("at").single() as AnnotationValue.OfAnnotation).annotation()
        check(at.element("value").text() == phase) { "$mixin must run at $phase of $target" }
    }
    hook("AetheriumSceneMixin", "finishLoad")
    hook("AetheriumSceneMixin", "afterOpaque")
    hook("AetheriumSceneMixin", "drawSolidHand", "HEAD")
    hook("AetheriumLevelMixin", "render")
    val root = "dev/spacebod/aetherium"
    val engine = shaderClass("$root/shaders/engine/ShaderPackEngine")
    val opaque = engine.methods().single { it.methodName().stringValue() == "afterOpaque" }
    val calls = opaque.code().orElseThrow().elementList().filterIsInstance<InvokeInstruction>()
    check(calls.single { it.name().stringValue() == "runStage" }.owner() == engine.thisClass())
    val earlyHand = calls.single { it.name().stringValue() == "drawSolidHand" }
    check(calls.indexOf(earlyHand) < calls.indexOfFirst { it.name().stringValue() == "runStage" })
    val hand = engine.methods().single { it.methodName().stringValue() == "beforeHand" }
    check(hand.code().orElseThrow().elementList().filterIsInstance<InvokeInstruction>().any {
        it.name().stringValue() == "capture" && it.owner().asInternalName().endsWith("/DepthTargets")
    })
    val level = shaderClass("$root/client/mixin/shaders/LevelRendererMixin")
    val stages = level.methods().filter { it.code().isPresent }.map { method ->
        method.code().orElseThrow().elementList().filterIsInstance<InvokeInstruction>().map { it.name().stringValue() }
    }.single { "afterOpaque" in it }
    check(stages.indexOf("afterOpaque") < stages.indexOf("executeClassicTransparency"))
    check("shader.AetheriumShadowMixin" in config)
    val shadows = shaderClass("$root/shaders/engine/ShadowFrame")
    val mixin = shaderClass("io/github/micheanl/rendermesh/mixins/shader/AetheriumShadowMixin")
    val shadowHook = mixin.methods().flatMap {
        it.findAttribute(Attributes.runtimeVisibleAnnotations()).orElse(null)?.annotations().orEmpty()
    }.single { it.className().stringValue() == "Lorg/spongepowered/asm/mixin/injection/ModifyArg;" }
    val paths = (shadowHook.element("method") as AnnotationValue.OfArray).values().map { it.text() }
    check(paths.toSet() == setOf("drawTerrain", "drawEntities"))
    val at = (shadowHook.element("at").single() as AnnotationValue.OfAnnotation).annotation()
    for (path in paths) {
        val method = shadows.methods().single { it.methodName().stringValue() == path }
        val invocations = method.code().orElseThrow().elementList().filterIsInstance<InvokeInstruction>()
        val callback = invocations.single {
            "L${it.owner().asInternalName()};${it.name().stringValue()}${it.type().stringValue()}" == at.element("target").text()
        }
        val solid = invocations.single { it.name().stringValue() == "executeSolid" }
        check(invocations.indexOf(solid) < invocations.indexOf(callback))
    }
}
