package io.github.micheanl.rendermesh.tools.launcher

fun main() {
    val hint = "SDL_VIDEO_WAYLAND_SCALE_TO_DISPLAY"
    val defaults = mapOf(hint to "1")
    val wayland = mapOf("WAYLAND_DISPLAY" to "wayland-0", "DISPLAY" to ":0", "SDL_VIDEO_DRIVER" to "wayland,x11")
    check(displayDefaults("client", "Linux", wayland) == defaults)
    check(displayDefaults("client", "Linux", mapOf("XDG_SESSION_TYPE" to "wayland")) == defaults)
    check(displayDefaults("client", "Linux", mapOf("WAYLAND_SOCKET" to "5")) == defaults)
    check(displayDefaults("server", "Linux", wayland).isEmpty())
    check(displayDefaults("assets", "Linux", wayland).isEmpty())
    check(displayDefaults("client", "Mac OS X", wayland).isEmpty())
    check(displayDefaults("client", "Linux", mapOf("DISPLAY" to ":0", "XDG_SESSION_TYPE" to "x11")).isEmpty())
    check(displayDefaults("client", "Linux", emptyMap()).isEmpty())
    for (driver in listOf("SDL_VIDEO_DRIVER", "SDL_VIDEODRIVER")) {
        val x11 = mapOf("WAYLAND_DISPLAY" to "wayland-0", driver to "x11")
        check(displayDefaults("client", "Linux", x11).isEmpty())
    }
    for (value in listOf("0", "1", "")) {
        check(displayDefaults("client", "Linux", wayland + (hint to value)).isEmpty())
    }
}
