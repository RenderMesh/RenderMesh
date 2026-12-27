package io.github.micheanl.rendermesh.ffm

internal class Platform private constructor(val system: String, val architecture: String) {
    val library: String
        get() = when (system) {
            "windows" -> "librendermesh.dll"
            "macos" -> "librendermesh.dylib"
            else -> "librendermesh.so"
        }

    val resource: String get() = "/META-INF/natives/$system-$architecture/$library"

    companion object {
        @JvmStatic
        fun host(): Platform = resolve(System.getProperty("os.name"), System.getProperty("os.arch"))

        @JvmStatic
        fun resolve(system: String, architecture: String): Platform {
            val os = when {
                system.startsWith("Windows", ignoreCase = true) -> "windows"
                system.startsWith("Mac", ignoreCase = true) || system.equals("Darwin", ignoreCase = true) -> "macos"
                system.equals("Linux", ignoreCase = true) -> "linux"
                else -> throw UnsupportedOperationException("Unsupported operating system: $system")
            }
            val cpu = when (architecture.lowercase()) {
                "x86_64", "amd64" -> "x86_64"
                "aarch64", "arm64" -> "aarch64"
                else -> throw UnsupportedOperationException("Unsupported architecture: $architecture")
            }
            return Platform(os, cpu)
        }
    }
}
