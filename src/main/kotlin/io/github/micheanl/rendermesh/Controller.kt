package io.github.micheanl.rendermesh

import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind.EXACTLY_ONCE
import kotlin.contracts.contract

@OptIn(ExperimentalContracts::class)
inline fun <T> Model.controller(bind: ControllerBuilder<T>.() -> Controller<T>): Controller<T> {
    contract { callsInPlace(bind, EXACTLY_ONCE) }
    check(!isClosed) { "Model is closed" }
    return ControllerBuilder<T>(this).bind()
}

@ModelDsl
@JvmInline
value class ControllerBuilder<T> @PublishedApi internal constructor(private val model: Model) {
    fun joint(name: String) = model.joint(name)
    fun bone(role: String) = model.bone(role)
    fun morph(name: String) = model.morph(name)
    fun expression(name: String) = model.expression(name)
    fun clip(name: String) = model.clip(name)

    fun update(frame: ModelState.(T) -> Unit) = Controller(model.slots, frame)
}

class Controller<in T> internal constructor(
    private val slots: ModelSlots, private val frame: ModelState.(T) -> Unit,
) {
    operator fun invoke(state: ModelState, input: T) {
        require(state.slots === slots) { "Controller belongs to another model" }
        state.frame(input)
    }

    fun <S> mapInput(convert: (S) -> T): Controller<S> = Controller(slots) { input ->
        frame(convert(input))
    }
}
