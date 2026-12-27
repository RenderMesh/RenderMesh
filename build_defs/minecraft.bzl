load("@bazel_lib//lib:base64.bzl", "base64")
load("@bazel_lib//lib:strings.bzl", "chr")

def _integrity(artifact):
    digest = artifact["sha1"]
    return "sha1-" + base64.encode("".join([chr(int(digest[i:i + 2], 16)) for i in range(0, len(digest), 2)]))

def _maven_url(repository, coordinate):
    group, name, version = coordinate.split(":")
    return "{}{}/{}/{}/{}-{}.jar".format(repository, group.replace(".", "/"), name, version, name, version)

def _minecraft(ctx):
    ctx.download(ctx.attr.manifest, "version.json", sha256 = ctx.attr.sha256)
    version = json.decode(ctx.read("version.json"))
    platform = {"mac os x": "osx", "windows": "windows", "linux": "linux"}[ctx.os.name]
    client = version["downloads"]["client"]
    index = version["assetIndex"]
    downloads = [
        ctx.download(client["url"], "client.jar", integrity = _integrity(client), block = False),
        ctx.download(index["url"], "indexes/" + index["id"] + ".json", integrity = _integrity(index), block = False),
    ]
    for lib in version["libraries"]:
        if "rules" in lib and not any([rule["os"]["name"] == platform for rule in lib["rules"]]):
            continue
        jar = lib["downloads"]["artifact"]
        downloads.append(ctx.download(jar["url"], "libraries/" + jar["path"], integrity = _integrity(jar), block = False))

    for coordinate, sha256 in ctx.attr.fabric.items():
        name = coordinate.split(":")[1]
        path = "fabric/" + name + ".jar"
        ctx.download(_maven_url("https://maven.fabricmc.net/", coordinate), path, sha256 = sha256)
        ctx.extract(path, name)

    installer = json.decode(ctx.read("fabric-loader/fabric-installer.json"))
    for lib in installer["libraries"]["common"]:
        url = _maven_url(lib["url"], lib["name"])
        downloads.append(ctx.download(url, "fabric/" + url.split("/")[-1], sha256 = lib["sha256"], block = False))
    for download in downloads:
        download.wait()
    ctx.file("release.bzl", "GAME_VERSION = " + repr(version["id"]))
    ctx.symlink(ctx.attr.build_file, "BUILD.bazel")

minecraft = repository_rule(
    implementation = _minecraft,
    attrs = {
        "manifest": attr.string(mandatory = True),
        "sha256": attr.string(mandatory = True),
        "fabric": attr.string_dict(mandatory = True),
        "build_file": attr.label(default = "//build_defs:minecraft.BUILD.bazel"),
    },
)

def _server(ctx):
    artifact = json.decode(ctx.read(ctx.attr.metadata))["downloads"]["server"]
    ctx.download(artifact["url"], "server.jar", integrity = _integrity(artifact))
    ctx.extract("server.jar")
    ctx.file("BUILD.bazel", 'filegroup(name = "server", srcs = glob(["META-INF/versions/**/*.jar", "META-INF/libraries/**/*.jar"]), visibility = ["//visibility:public"])')

server = repository_rule(
    implementation = _server,
    attrs = {"metadata": attr.label(mandatory = True)},
)
