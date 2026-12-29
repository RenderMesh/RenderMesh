import ctypes
import re
import struct
import unittest
from array import array
from pathlib import Path

import moderngl as gl

SHADERS = (
    Path(__file__).resolve().parents[2] / "main/resources/assets/rendermesh/shaders"
)
GL = ctypes.CDLL("libGL.so.1")
IDENTITY = [float(i % 5 == 0) for i in range(16)]
VERTEX = """#version 430
void main() {
    gl_Position = vec4(vec2(gl_VertexID << 1 & 2, gl_VertexID & 2) * 2.0 - 1.0, 0.0, 1.0);
}
"""


def shader(name):
    return re.sub(
        r"#include <rendermesh:(.*?)>",
        lambda m: shader("include/" + m[1]),
        (SHADERS / name).read_text(),
    )


VOLUME_BASIS = [1, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0]


class Transmission(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.ctx = gl.create_standalone_context(require=430, backend="egl")

    def setUp(self):
        self.target = self.ctx.simple_framebuffer((1, 1), dtype="f4")
        self.target.use()
        self.ctx.disable(gl.BLEND | gl.DEPTH_TEST)
        self.target.clear(1, 1, 1, 0)

    def texture_buffer(self, name, unit, data, fmt):
        buffer = self.ctx.buffer(data)
        texture = ctypes.c_uint()
        GL.glGenTextures(1, ctypes.byref(texture))
        GL.glActiveTexture(0x84C0 + unit)
        GL.glBindTexture(0x8C2A, texture)
        GL.glTexBuffer(0x8C2A, fmt, buffer.glo)
        GL.glUniform1i(self.program[name].location, unit)
        self.addCleanup(GL.glDeleteTextures, 1, ctypes.byref(texture))
        self.addCleanup(buffer.release)

    def draw(self):
        self.ctx.vertex_array(self.program, []).render(vertices=3)
        self.assertEqual(self.ctx.error, "GL_NO_ERROR")
        return struct.unpack("4f", self.target.read(components=4, dtype="f4"))

    def lighting(self, block=False, tint=None, opaque=1.0):
        source = (
            """#version 430
#define PBR
#define WORLD_BLOCKS
const float skyExposure = 1.0;
uniform float orientation;
out vec4 result;
"""
            + shader("include/world_blocks.glsl")
            + shader("include/scene_lights.glsl")
            + """
void main() {
    LightSample light;
    vec3 n = vec3(orientation, 0.0, 0.0);
    bool lit = sampleSceneLight(1, texelFetch(SceneLights, 0), vec3(0.0), n, light);
    result = vec4(lit ? light.radiance * light.visibility : vec3(0.0), 1.0);
}
"""
        )
        self.program = self.ctx.program(vertex_shader=VERTEX, fragment_shader=source)
        GL.glUseProgram(self.program.glo)
        settings = [1, 64, -1 if tint else 1, 0.5]
        light = [0, 0, 0, -1, 1, 0, 0, -1, 1, 1, 1, 0, 0, 0, 0, 0]
        records = array("f", settings + light + IDENTITY)
        self.texture_buffer("SceneLights", 1, records, 0x8814)
        grid = array("I", [0]) * ((8 + 27 * 1024 + 8) * 4)
        grid[0] = 8
        grid[29] = 16
        grid[8 * 4 + 1] = int(block)
        self.texture_buffer("BlockField", 2, grid, 0x8D70)
        self.ctx.buffer(struct.pack("3fi", 0.5, 0.5, 0.5, 1)).bind_to_uniform_block(
            self.program["BlockGrid"].binding
        )
        self.ctx.texture((64, 64), 1, struct.pack("f", opaque) * 4096, dtype="f4").use(
            0
        )
        if "ShadowFilter" in self.program:
            self.ctx.texture(
                (64, 64),
                4,
                struct.pack("4f", *(tint or (1, 1, 1, 0))) * 4096,
                dtype="f4",
            ).use(3)
            self.program["ShadowFilter"] = 3

    def pane(self, strength, tint, depth, thickness=0.0, absorption=(0, 0, 0)):
        vertex = VERTEX.replace(
            "void main() {",
            """
uniform vec3 color;
uniform float depth;
layout(location = 0) out vec4 mask;
layout(location = 1) out vec4 filterColor;
void main() {
    mask = vec4(0.0, 0.0, 1.0, 0.0);
    filterColor = vec4(color, 1.0);
""",
        ).replace("1.0, 0.0, 1.0);", "1.0, depth * 2.0 - 1.0, 1.0);")
        source = shader("core/shadow.fsh").replace(
            "#version 330",
            """#version 430
#define FILTER_SHADOW
#define TRANSMISSION
#define VOLUME""",
        )
        self.program = self.ctx.program(vertex_shader=vertex, fragment_shader=source)
        if "Surface" in self.program:
            data = array(
                "f", [0] * 12 + [strength, 1, 0, thickness, *absorption, *VOLUME_BASIS]
            )
            self.ctx.buffer(data).bind_to_uniform_block(self.program["Surface"].binding)
            self.program["color"] = tint
            self.program["depth"] = depth
        self.ctx.enable(gl.BLEND)
        self.ctx.blend_func = gl.DST_COLOR, gl.ZERO, gl.ONE, gl.ONE
        self.ctx.blend_equation = gl.FUNC_ADD, gl.MAX
        return self.draw()

    def test_single_and_instanced_shadow_vertices_apply_color_and_scale(self):
        instance = [0.5, 1, 0.25, 2]
        material = [1, 0, 0, 1, 0, 1, 0, 0, 1, 0.5, 1, 0]
        surface = [0] * 12 + [1, 1, 0, 2, 0, -1, -0.5, *VOLUME_BASIS]
        for instanced in (False, True):
            for compact in (False, True):
                flags = ["FILTER_SHADOW", "TRANSMISSION", "VOLUME"]
                if instanced:
                    flags.append("INSTANCED")
                if compact:
                    flags.append("POSITION_NORMAL")
                header = "#version 430" + "".join(f"\n#define {flag}" for flag in flags)
                vertex = shader("core/shadow.vsh").replace("#version 330", header)
                vertex = vertex.replace(
                    "layout(push_constant)", "layout(std140)"
                ).replace("gl_VertexIndex", "gl_VertexID")
                program = self.ctx.program(
                    vertex_shader=vertex,
                    fragment_shader=shader("core/shadow.fsh").replace(
                        "#version 330", header
                    ),
                )
                self.addCleanup(program.release)
                constants = material if instanced else IDENTITY + material + instance
                for index, (name, data) in enumerate(
                    [("Surface", surface), ("LightTransform", constants)]
                ):
                    self.assertEqual(program[name].size, 4 * len(data))
                    program[name].binding = index
                    buffer = self.ctx.buffer(array("f", data))
                    self.addCleanup(buffer.release)
                    buffer.bind_to_uniform_block(index)
                positions = self.ctx.buffer(array("f", [-1, -1, 0, 3, -1, 0, -1, 3, 0]))
                self.addCleanup(positions.release)
                inputs = [(positions, "3f", "Position")]
                if not compact:
                    colors = self.ctx.buffer(array("f", [1, 1, 0.5, 1] * 3))
                    self.addCleanup(colors.release)
                    inputs.append((colors, "4f", "Color"))
                if instanced:
                    rows = self.ctx.buffer(array("f", IDENTITY + instance))
                    self.addCleanup(rows.release)
                    inputs.append(
                        (
                            rows,
                            "4f 4f 4f 4f 4f /i",
                            "ClipX",
                            "ClipY",
                            "ClipZ",
                            "ClipW",
                            "InstanceOptics",
                        )
                    )
                vao = self.ctx.vertex_array(program, inputs)
                self.addCleanup(vao.release)
                self.target.clear(1, 1, 1, 0)
                vao.render(vertices=3)
                pixel = struct.unpack("4f", self.target.read(components=4, dtype="f4"))
                self.assertEqual(
                    pixel, (0.5, 0.03125, 0.0625 if compact else 0.03125, 0.5)
                )
                self.assertEqual(self.ctx.error, "GL_NO_ERROR")

    def test_weak_transmission_does_not_remove_opaque_shadows(self):
        for strength in (0.0, 0.0001, 0.5, 1.0):
            self.target.clear(1, 1, 1, 0)
            for channel in self.pane(strength, (1, 1, 1), 0.5)[:3]:
                self.assertAlmostEqual(channel, strength, places=5)

    def test_panes_accumulate_tint_and_absorption_in_either_order(self):
        panes = [(0.5, (1, 1, 0.5), 0.25), (1.0, (0.5, 1, 1), 0.75, 2, (0, -1, -0.5))]
        for sequence in (panes, reversed(panes)):
            self.target.clear(1, 1, 1, 0)
            for pane in sequence:
                result = self.pane(*pane)
            self.assertEqual(result, (0.25, 0.125, 0.125, 0.75))

    def test_glass_filters_only_receivers_behind_it(self):
        for depth, opaque, expected in [
            (0.25, 1.0, (0.125, 0.5, 0.25)),
            (0.75, 1.0, (1.0, 1.0, 1.0)),
            (0.25, 0.4, (0.0, 0.0, 0.0)),
            (0.75, 0.2, (0.0, 0.0, 0.0)),
        ]:
            self.lighting(tint=(0.125, 0.5, 0.25, 1 - depth), opaque=opaque)
            self.program["orientation"] = 1
            self.assertEqual(self.draw()[:3], expected)

    def test_refraction_peel_selects_next_covered_surface(self):
        vertex = VERTEX.replace(
            "void main() {",
            """
uniform float depth;
uniform float alpha;
layout(location = 0) out vec4 mask;
void main() {
    mask = vec4(0.0, 0.0, alpha, 0.5);
""",
        ).replace("1.0, 0.0, 1.0);", "1.0, depth * 2.0 - 1.0, 1.0);")
        source = shader("core/shadow.fsh").replace(
            "#version 330",
            """#version 430
#define PEEL_DEPTH
#define MASKED""",
        )
        program = self.ctx.program(vertex_shader=vertex, fragment_shader=source)
        self.addCleanup(program.release)
        first = self.ctx.texture((1, 1), 1, struct.pack("f", 0.25), dtype="f4")
        self.addCleanup(first.release)
        first.use(0)
        vao = self.ctx.vertex_array(program, [])
        self.addCleanup(vao.release)
        self.ctx.enable(gl.DEPTH_TEST)
        surfaces = [(0.25, 1), (0.2500005, 1), (0.375, 0.25), (0.5, 0.5), (0.75, 1)]
        for sequence in (surfaces, reversed(surfaces)):
            self.target.clear(depth=1)
            for depth, alpha in sequence:
                program["depth"] = depth
                program["alpha"] = alpha
                vao.render(vertices=3)
            result = self.target.read(attachment=-1, components=1, dtype="f4")
            self.assertAlmostEqual(
                struct.unpack("f", result)[0], 0.5, delta=1 / (2**24 - 1)
            )
            self.assertEqual(self.ctx.error, "GL_NO_ERROR")

    def test_refraction_passes_assign_each_fragment_to_exactly_one_layer(self):
        for mode, expected in [("FRONT", 0.125), ("MIDDLE", 0.375), ("BACK", 0.625)]:
            vertex = VERTEX.replace(
                "void main()", "uniform float depth; void main()"
            ).replace("1.0, 0.0, 1.0);", "1.0, 1.0 - 2.0 * depth, 1.0);")
            source = (
                f"""#version 430
#define REFRACTION_{mode}
#define SCENE_COLOR
const vec4 Factors = vec4(0.0);
const vec4 Optical = vec4(1.0);
out vec4 result;
"""
                + shader("include/color_space.glsl")
                + shader("include/transmission.glsl")
                + """
void main() {
    vec3 light = sceneTransmission(vec3(0,0,1), vec3(0,0,1), 0.0, 0.0);
    result = vec4(light, 1.0);
}
"""
            )
            self.program = self.ctx.program(
                vertex_shader=vertex, fragment_shader=source
            )
            self.ctx.texture((1, 1), 3, struct.pack("3f", 0, 0, 0), dtype="f4").use(0)
            for unit, (name, z) in enumerate(
                [
                    ("LayerDepth", 0.125 if mode == "FRONT" else 0.375),
                    ("CloserDepth", 0.125),
                ],
                1,
            ):
                if name in self.program:
                    self.ctx.texture((1, 1), 1, struct.pack("f", z), dtype="f4").use(
                        unit
                    )
                    self.program[name] = unit
            for depth in (0.125, 0.375, 0.625):
                self.target.clear(1, 1, 1, 0)
                self.program["depth"] = depth
                self.assertEqual(
                    self.draw()[3], float(depth == expected), (mode, depth)
                )

    def test_offscreen_refraction_falls_back_to_environment_instead_of_repeating_border(
        self,
    ):
        vertex = VERTEX.replace(
            "void main() {",
            """
layout(location = 10) flat out mat3 objectFromWorld;
void main() {
    objectFromWorld = mat3(1.0);
""",
        )
        source = (
            """#version 430
#define SCENE_COLOR
#define VOLUME
#define IMAGE_BASED_LIGHTING
const mat4 ProjMat = mat4(1.0);
const mat3 VolumeInverse = mat3(1.0);
const mat4 ModelViewMat = mat4(1.0);
const vec4 Factors = vec4(0.0);
const vec4 Optical = vec4(1.0);
const vec3 relativePosition = vec3(0,0,1);
vec3 attenuation(float distanceTraveled) { return vec3(1.0); }
vec3 transmissionEnvironment(vec3 ray, float roughness) { return vec3(2.0, 0.0, 0.0); }
uniform float thickness;
out vec4 result;
"""
            + shader("include/color_space.glsl")
            + shader("include/transmission.glsl")
            + """
void main() {
    vec3 light = traceVolume(vec3(0,0,1), vec3(-0.8, 0.0, 0.6), 1.5, thickness, 0.0,
        vec2(0.5), vec4(0.0, 0.0, 0.0, 1.0), vec2(0.5));
    result = vec4(light, 1.0);
}
"""
        )
        self.program = self.ctx.program(vertex_shader=vertex, fragment_shader=source)
        self.ctx.texture((1, 1), 3, struct.pack("3f", 0, 1, 0), dtype="f4").use(0)
        self.program["thickness"] = 0
        self.assertEqual(self.draw()[:3], (0, 1, 0))
        self.program["thickness"] = 4
        self.assertEqual(self.draw()[:3], (2, 0, 0))

    def test_backlit_surface_is_blocked_by_voxels(self):
        for blocked in (False, True):
            self.lighting(block=blocked)
            for normal in (1, -1):
                self.program["orientation"] = normal
                self.assertEqual(
                    self.draw()[:3], (0.0 if blocked else 1.0,) * 3, (normal, blocked)
                )


if __name__ == "__main__":
    unittest.main()
