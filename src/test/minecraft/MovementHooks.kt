package io.github.micheanl.rendermesh.minecraft

import java.lang.classfile.Annotation as JvmAnnotation
import java.lang.classfile.AnnotationValue
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassModel
import java.lang.classfile.MethodModel
import java.lang.classfile.Instruction
import java.lang.classfile.Opcode
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.classfile.instruction.ReturnInstruction

private fun inspect(name: String): ClassModel {
    val stream = checkNotNull(WorldCollisions::class.java.getResourceAsStream("/$name.class")) { "Missing $name" }
    return stream.use { ClassFile.of().parse(it.readBytes()) }
}

private fun MethodModel.calls() = code().orElseThrow().filterIsInstance<InvokeInstruction>().map {
    "L${it.owner().asInternalName()};${it.name().stringValue()}${it.type().stringValue()}"
}

private fun JvmAnnotation.argument(name: String): AnnotationValue =
    elements().single { it.name().stringValue() == name }.value()

private fun JvmAnnotation.single(name: String) = (argument(name) as AnnotationValue.OfArray).values().single()

private fun MethodModel.injection(name: String, target: String): JvmAnnotation {
    val annotation = findAttribute(Attributes.runtimeVisibleAnnotations()).orElseThrow().annotations()
        .single { it.className().stringValue().endsWith("/$name;") }
    check((annotation.single("method") as AnnotationValue.OfString).stringValue() == target)
    return (annotation.single("at") as AnnotationValue.OfAnnotation).annotation()
}

private fun unloadedChunkCheck(level: String) {
    val getter = inspect(level).methods().single { it.methodName().stringValue() == "getChunkForCollisions" }
    val instructions = getter.code().orElseThrow().filterIsInstance<Instruction>()
    val lookup = instructions.indexOfFirst { it is InvokeInstruction && it.name().stringValue() == "getChunk" }
    check(lookup > 0 && instructions[lookup - 1].opcode() == Opcode.ICONST_0) {
        "Minecraft collision queries must pass false for chunk creation"
    }
}

internal fun movementHookChecks() {
    val entity = "net/minecraft/world/entity/Entity"
    val level = "net/minecraft/world/level/Level"
    val box = "Lnet/minecraft/world/phys/AABB;"
    val vector = "Lnet/minecraft/world/phys/Vec3;"
    val list = "Ljava/util/List;"
    val collide = "collide($vector)$vector"
    val query = "L$level;getEntityCollisions(L$entity;$box)$list"
    val methods = inspect(entity).methods().associateBy { it.methodName().stringValue() + it.methodType().stringValue() }
    val movement = methods.getValue("move(Lnet/minecraft/world/entity/MoverType;$vector)V")
    check(movement.calls().count { it == "L$entity;$collide" } == 1)
    val target = methods.getValue(collide)
    check(target.calls().count { it == query } == 1)
    check(target.code().orElseThrow().count { it is ReturnInstruction } == 2)

    val root = "io/github/micheanl/rendermesh"
    validationHookChecks(root)
    val hook = inspect("$root/hooks/collision/EntityMixin")
    val operation = "Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;"
    val wrap = hook.methods().single { it.methodType().stringValue() == "(L$level;L$entity;$box$operation)$list" }
    val intercept = wrap.injection("WrapOperation", collide)
    check((intercept.argument("target") as AnnotationValue.OfString).stringValue() == query)
    val result = hook.methods().single { it.methodType().stringValue() == "($vector$vector)$vector" }
    val contact = result.injection("ModifyReturnValue", collide)
    check((contact.argument("value") as AnnotationValue.OfString).stringValue() == "RETURN")
    unloadedChunkCheck(level)
    val bridge = "$root/minecraft/ModelCollisions"
    val api = inspect(bridge).methods().filter { it.flags().has(java.lang.reflect.AccessFlag.STATIC) }
        .map { it.methodName().stringValue() + it.methodType().stringValue() }
    val handlers = hook.methods().flatMap { it.calls() }
    for (method in listOf("append(L$entity;$box$list)$list", "contact(L$entity;$vector$vector)V")) {
        check(method in api && "L$bridge;$method" in handlers) { "Missing collision bridge $method" }
    }
}

private fun validationHookChecks(root: String) {
    val owner = "net/minecraft/server/network/ServerGamePacketListenerImpl"
    val level = "Lnet/minecraft/world/level/LevelReader;"
    val entity = "Lnet/minecraft/world/entity/Entity;"
    val box = "Lnet/minecraft/world/phys/AABB;"
    val vector = "Lnet/minecraft/world/phys/Vec3;"
    val iterable = "Ljava/lang/Iterable;"
    val validate = "isEntityCollidingWithAnythingNew($level$entity${box}DDD)Z"
    val query = "${level}getPreMoveCollisions($entity$box$vector)$iterable"
    val methods = inspect(owner).methods().associateBy { it.methodName().stringValue() + it.methodType().stringValue() }
    for (caller in listOf("handlePlayerPositionChange(DDDFFZZ)V",
        "handleMoveVehicle(Lnet/minecraft/network/protocol/game/ServerboundMoveVehiclePacket;)V")) {
        check("L$owner;$validate" in methods.getValue(caller).calls())
    }
    check(methods.getValue(validate).calls().count { it == query } == 1)
    val hook = inspect("$root/hooks/collision/ServerMovementMixin")
    val operation = "Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;"
    val handler = hook.methods().single { it.methodType().stringValue() == "($level$entity$box$vector$operation)$iterable" }
    val at = handler.injection("WrapOperation", validate)
    check((at.argument("target") as AnnotationValue.OfString).stringValue() == query)
    val calls = handler.calls()
    val original = "${operation}call([Ljava/lang/Object;)Ljava/lang/Object;"
    val addition = "L$root/minecraft/ModelCollisions;appendPreMove(Lnet/minecraft/world/level/CollisionGetter;$box$iterable)$iterable"
    check(calls.indexOf(original) in 0 until calls.indexOf(addition))
}
