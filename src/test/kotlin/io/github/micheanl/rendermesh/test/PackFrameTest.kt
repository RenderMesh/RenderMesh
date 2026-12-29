package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.compat.PackFrame

internal fun packFrames() {
    val frame = PackFrame<Any, String>()
    val a = Any()
    val b = Any()
    var side = "read"
    var calls = 0
    fun opaque(owner: Any) = frame.acquire(owner) { calls++; side }
    frame.begin(a)
    check(opaque(b) == null && calls == 0)
    side = "flipped"
    check(opaque(a) == "flipped" && calls == 1)
    check(opaque(a) == null && frame.finish(b) == null && calls == 1)
    side = "other"
    check(frame.finish(a) == "flipped" && frame.finish(a) == null)
    frame.begin(b)
    check(frame.finish(b) == null && opaque(b) == null)
    frame.begin(a)
    check(opaque(a) == "other")
    frame.begin(b)
    check(frame.finish(a) == null)
    check(frame.acquire(b) { null } == null && frame.finish(b) == null)
    frame.begin(null)
    check(opaque(a) == null && opaque(b) == null)
}
