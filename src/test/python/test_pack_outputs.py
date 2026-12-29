import struct
import unittest

import moderngl as gl
from test_materials import source


class PackOutputs(unittest.TestCase):
    def setUp(self):
        self.ctx = gl.create_standalone_context(require=330, backend="egl")
        self.addCleanup(self.ctx.release)

    def track(self, resource):
        self.addCleanup(resource.release)
        return resource

    def draw(self, channels, opacity, *, vertex_light=False):
        header = (
            "#version 330 core\n#extension GL_ARB_separate_shader_objects : require\n"
        )
        vertex = (
            header
            + """
void main() {
    gl_Position = vec4(vec2(gl_VertexID << 1 & 2, gl_VertexID & 2) * 2.0 - 1.0, 0, 1);
}
"""
        )
        flags = "".join(
            f"#define {channel} {slot}\n" for slot, channel in enumerate(channels, 1)
        )
        normal = (
            "#define VERTEX_LIGHT\n"
            if vertex_light
            else "const vec3 worldNormal = vec3(0.0, 0.0, 2.0);\n"
        )
        fragment = (
            header
            + flags
            + normal
            + source("include/pack_outputs.glsl")
            + """
layout(location = 0) out vec4 color;
uniform float opacity;
void main() {
    color = vec4(0.125, 0.25, 0.5, opacity);
    writePackOutputs(opacity);
}
"""
        )
        program = self.track(
            self.ctx.program(vertex_shader=vertex, fragment_shader=fragment)
        )
        program["opacity"].value = opacity
        targets = [
            self.track(self.ctx.texture((2, 1), 4, dtype="f4"))
            for _ in range(len(channels) + 1)
        ]
        fbo = self.track(self.ctx.framebuffer(targets))
        fbo.use()
        fbo.clear(0.75, 0.5, 1, 1)
        self.ctx.viewport = (0, 0, 1, 1)
        self.track(self.ctx.vertex_array(program, [])).render(vertices=3)
        self.assertEqual(self.ctx.error, "GL_NO_ERROR")
        result = []
        for target in targets:
            pixels = struct.unpack("8f", target.read())
            self.assertEqual(pixels[4:], (0.75, 0.5, 1, 1))
            result.append(pixels[:4])
        return result

    def test_clears_only_covered_samples(self):
        for family in [
            ("RM_BSL_MASK", "RM_BSL_DISTORTION"),
            ("RM_COMP_MASK", "RM_COMP_REFLECTION"),
        ]:
            for channels in [family, family[:1], family[1:]]:
                for alpha in [0, 0.125, 1]:
                    with self.subTest(channels=channels, alpha=alpha):
                        color, *metadata = self.draw(channels, alpha)
                        if alpha == 0:
                            self.assertTrue(
                                all(p == (0.75, 0.5, 1, 1) for p in [color, *metadata])
                            )
                            continue
                        self.assertEqual(color, (0.125, 0.25, 0.5, alpha))
                        for name, value in zip(channels, metadata, strict=True):
                            if name == "RM_BSL_MASK":
                                self.assertEqual(value[2], 0.25)
                            elif name == "RM_BSL_DISTORTION":
                                self.assertEqual(value[2], 0)
                            elif name == "RM_COMP_MASK":
                                self.assertEqual(int(value[1] * 255.1), 254)
                                self.assertEqual(value[0], 0)
                            else:
                                self.assertEqual(value, (0, 0, 1, 0))

    def test_vertex_lit_and_plain_paths(self):
        self.assertEqual(self.draw([], 1, vertex_light=True), [(0.125, 0.25, 0.5, 1)])
        _, reflection = self.draw(["RM_COMP_REFLECTION"], 1, vertex_light=True)
        self.assertEqual(reflection[3], 0)


if __name__ == "__main__":
    unittest.main()
