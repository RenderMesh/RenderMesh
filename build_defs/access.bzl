def _compile_api(ctx):
    output = ctx.actions.declare_file(ctx.label.name + ".jar")
    ctx.actions.run(
        executable = ctx.executable._compiler,
        inputs = [ctx.file.archive, ctx.file.wideners],
        outputs = [output],
        arguments = [ctx.file.archive.path, ctx.file.wideners.path, output.path],
        mnemonic = "CompileFabricApi",
    )
    return [DefaultInfo(files = depset([output]))]

compile_api = rule(
    implementation = _compile_api,
    attrs = {
        "archive": attr.label(allow_single_file = [".jar"], mandatory = True),
        "wideners": attr.label(allow_single_file = [".jar"], mandatory = True),
        "_compiler": attr.label(default = "//tools:access", cfg = "exec", executable = True),
    },
)
