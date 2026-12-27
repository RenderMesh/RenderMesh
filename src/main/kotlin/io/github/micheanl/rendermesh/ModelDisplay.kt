package io.github.micheanl.rendermesh

enum class ModelDisplay(val key: String, internal val mirrorOf: ModelDisplay? = null) {
    THIRD_PERSON_RIGHT_HAND("thirdperson_righthand"),
    THIRD_PERSON_LEFT_HAND("thirdperson_lefthand", THIRD_PERSON_RIGHT_HAND),
    FIRST_PERSON_RIGHT_HAND("firstperson_righthand"),
    FIRST_PERSON_LEFT_HAND("firstperson_lefthand", FIRST_PERSON_RIGHT_HAND),
    HEAD("head"),
    GUI("gui"),
    GROUND("ground"),
    FIXED("fixed"),
    ON_SHELF("on_shelf"),
}
