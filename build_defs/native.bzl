_SYSTEMS = {"linux": "linux", "mac os x": "macos", "windows": "windows"}
_ARCHES = {"amd64": "x86_64", "x86_64": "x86_64", "aarch64": "aarch64", "arm64": "aarch64"}
_LIBRARIES = {"linux": "librendermesh.so", "macos": "librendermesh.dylib", "windows": "librendermesh.dll"}

def _cargo(ctx, root, args):
    tool = ctx.which("cargo")
    if not tool:
        fail("Install Cargo or specify NATIVE_LIBRARY_DIR")
    result = ctx.execute([tool] + args, working_directory = str(root), timeout = 1200)
    if result.return_code:
        fail(result.stderr)
    return result.stdout

def _stage(ctx, platform, library):
    os, _, arch = platform.partition("-")
    if os not in _LIBRARIES or arch not in _ARCHES.values():
        fail("Unexpected native platform " + platform)
    if not library.exists:
        fail("Missing platform library " + str(library))
    path = "src/main/resources/META-INF/natives/{}/{}".format(platform, _LIBRARIES[os])
    uri = str(library).replace("\\", "/").replace("%", "%25").replace(" ", "%20").replace("#", "%23")
    url = ("file://" if uri.startswith("/") else "file:///") + uri
    digest = ctx.download(url, path).sha256
    ctx.file(path + ".sha256", digest + "\n", executable = False)

def _compile(ctx, root):
    os = _SYSTEMS[ctx.os.name]
    platform = os + "-" + _ARCHES[ctx.os.arch]
    ctx.report_progress("Compiling RenderMesh library for " + platform)
    messages = _cargo(ctx, root, ["build", "--locked", "--release", "--message-format=json-render-diagnostics"])
    libraries = []
    for line in messages.splitlines():
        message = json.decode(line)
        if message["reason"] == "compiler-artifact" and "cdylib" in message["target"]["crate_types"]:
            libraries.extend([file for file in message["filenames"] if file.endswith((".so", ".dylib", ".dll"))])
    if len(libraries) != 1:
        fail("Expected one RenderMesh library, received " + str(libraries))
    _stage(ctx, platform, ctx.path(libraries[0]))

def _native(ctx):
    manifest = ctx.path(ctx.attr.manifest)
    root = manifest.dirname
    packaged = ctx.getenv("NATIVE_LIBRARY_DIR")
    if packaged:
        directory = ctx.path(packaged)
        ctx.watch_tree(directory)
        platforms = directory.readdir()
        if not platforms:
            fail("Empty native library directory " + packaged)
        for platform in platforms:
            os = platform.basename.partition("-")[0]
            if os not in _LIBRARIES or not platform.is_dir:
                fail("Unexpected native platform " + platform.basename)
            _stage(ctx, platform.basename, platform.get_child(_LIBRARIES[os]))
    else:
        ctx.watch(manifest)
        ctx.watch(root.get_child("rust-toolchain.toml"))
        ctx.watch(root.get_child("Cargo.lock"))
        ctx.watch(root.get_child(".cargo/config.toml"))
        ctx.watch(root.get_child("build.rs"))
        ctx.watch_tree(root.get_child("src/main/rust"))
        _compile(ctx, root)
    ctx.file("BUILD.bazel", 'filegroup(name = "resources", srcs = glob(["src/main/resources/**"]), visibility = ["//visibility:public"])')

native_library = repository_rule(
    implementation = _native,
    attrs = {"manifest": attr.label(mandatory = True)},
    environ = ["CARGO_HOME", "CARGO_TARGET_DIR", "RUSTFLAGS", "CC", "CXX"],
)
