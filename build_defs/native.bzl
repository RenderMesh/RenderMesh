_LIBRARIES = {"linux": "librendermesh.so", "macos": "librendermesh.dylib", "windows": "librendermesh.dll"}
_ARCHES = ["x86_64", "aarch64"]

def _prebuilt(ctx):
    root = ctx.getenv("NATIVE_LIBRARY_DIR")
    files = {}
    if root:
        directory = ctx.path(root)
        ctx.watch_tree(directory)
        for platform in sorted(directory.readdir(), key = str):
            system, _, arch = platform.basename.partition("-")
            if system not in _LIBRARIES or arch not in _ARCHES:
                fail("Unexpected native platform: " + platform.basename)
            name = _LIBRARIES[system]
            path = platform.basename + "/" + name
            library = platform.get_child(name)
            if not library.exists or library.is_dir:
                fail("Missing platform library: " + path)
            ctx.symlink(library, path)
            files["@natives//:" + path] = path
        if not files:
            fail("Empty native library directory: " + root)
    ctx.file("BUILD.bazel", 'exports_files(glob(["*/*"], allow_empty = True))')
    ctx.file("files.bzl", "PREBUILT = " + repr(files))

prebuilt_natives = repository_rule(implementation = _prebuilt)

def _resources(ctx):
    args = ctx.actions.args()
    jar = ctx.actions.declare_file(ctx.label.name + ".jar")
    args.add(jar)
    inputs = []
    for target, path in ctx.attr.libraries.items():
        (library,) = [f for f in target.files.to_list() if f.extension in ["so", "dll", "dylib"]]
        inputs.append(library)
        args.add(path)
        args.add(library)
    ctx.actions.run(
        executable = ctx.executable._packer,
        inputs = inputs,
        outputs = [jar],
        arguments = [args],
        mnemonic = "PackNativeLibraries",
    )
    return [DefaultInfo(files = depset([jar]))]

_native_jar = rule(
    implementation = _resources,
    attrs = {
        "libraries": attr.label_keyed_string_dict(allow_files = True),
        "_packer": attr.label(default = "//tools:native_jar", executable = True, cfg = "exec"),
    },
)

def native_jar(name, library, prebuilt):
    if prebuilt:
        _native_jar(name = name, libraries = prebuilt)
        return
    platforms = {}
    for system, filename in _LIBRARIES.items():
        for arch in _ARCHES:
            platform = system + "-" + arch
            native.config_setting(
                name = platform,
                constraint_values = ["@platforms//os:" + system, "@platforms//cpu:" + arch],
            )
            platforms[":" + platform] = {library: platform + "/" + filename}
    _native_jar(name = name, libraries = select(platforms))
