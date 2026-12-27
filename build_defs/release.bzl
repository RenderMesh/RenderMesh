def _release(ctx):
    manifest = ctx.read(ctx.attr.manifest).split("[package]")[1].split("[")[0]
    versions = [line.partition("=")[2].strip() for line in manifest.splitlines() if line.partition("=")[0].strip() == "version"]
    if len(versions) != 1:
        fail("Cargo.toml must define one package version")
    ctx.file("release.bzl", "VERSION = " + repr(json.decode(versions[0])))
    ctx.file("BUILD.bazel", "")

release = repository_rule(
    implementation = _release,
    attrs = {"manifest": attr.label(mandatory = True)},
)
