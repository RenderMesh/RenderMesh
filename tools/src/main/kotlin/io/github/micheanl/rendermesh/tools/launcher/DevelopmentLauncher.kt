package io.github.micheanl.rendermesh.tools.launcher

import java.io.File
import kotlin.system.exitProcess

internal fun displayDefaults(side: String, os: String, env: Map<String, String>): Map<String, String> {
    val hint = "SDL_VIDEO_WAYLAND_SCALE_TO_DISPLAY"
    if (side != "client" || os != "Linux" || hint in env) return emptyMap()
    val driver = env["SDL_VIDEO_DRIVER"] ?: env["SDL_VIDEODRIVER"]
    if (!driver.isNullOrBlank() && "wayland" !in driver.split(',')) return emptyMap()
    val wayland = env["XDG_SESSION_TYPE"] == "wayland" || !env["WAYLAND_DISPLAY"].isNullOrBlank() ||
        !env["WAYLAND_SOCKET"].isNullOrBlank()
    return if (wayland) mapOf(hint to "1") else emptyMap()
}

fun main(args: Array<String>) {
    val run = File(System.getenv("BUILD_WORKSPACE_DIRECTORY"), "out/run")
    val side = args.first()
    val os = System.getProperty("os.name")
    val flags = mutableListOf(
        "--enable-native-access=ALL-UNNAMED",
        "--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
        "-Dfabric.development=true",
        "-Dfabric.defaultModDistributionNamespace=official",
        "-Dfabric.defaultMixinRemapType=static",
    )
    val gameArgs = if (side == "server") {
        args.drop(1)
    } else {
        val index = File(args[1])
        val assets = run.resolve("assets")
        prepareAssets(index, assets)
        if (side == "assets") return
        if (os.startsWith("Mac")) flags += "-XstartOnFirstThread"
        listOf("--assetsDir", assets.absolutePath, "--assetIndex", index.nameWithoutExtension) + args.drop(2)
    }

    val jars = System.getenv("GAME_CLASSPATH").split(' ')
    val classpath = jars.joinToString(File.pathSeparator) { File(it).absolutePath }
    val mainClass = "net.fabricmc.loader.impl.launch.knot.Knot" + side.replaceFirstChar { it.uppercase() }
    val command = buildList {
        add(ProcessHandle.current().info().command().get())
        addAll(flags)
        add("-cp")
        add(classpath)
        add(mainClass)
        addAll(gameArgs)
        if (side == "client" && gameArgs.none { it == "--offlineDeveloperMode" || it.substringBefore('=') == "--accessToken" }) {
            add("--offlineDeveloperMode")
        }
    }
    val directory = run.resolve(side)
    directory.mkdirs()
    val process = ProcessBuilder(command).directory(directory).inheritIO()
    val env = process.environment()
    env.putAll(displayDefaults(side, os, env))
    exitProcess(process.start().waitFor())
}
