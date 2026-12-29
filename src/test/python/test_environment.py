import math
import struct
import unittest

import moderngl as gl
from test_materials import floats, source

VERTEX = """#version 330
void main() {
    vec2 st = vec2(gl_VertexID << 1 & 2, gl_VertexID & 2);
    gl_Position = vec4(st * 2.0 - 1.0, 0, 1);
}
"""


class Environment(unittest.TestCase):
    def setUp(self):
        self.ctx = gl.create_standalone_context(require=330, backend="egl")
        self.addCleanup(self.ctx.release)

    def draw(self, code, size, block, params, maps):
        program = self.ctx.program(vertex_shader=VERTEX, fragment_shader=code)
        self.addCleanup(program.release)
        uniform = self.ctx.buffer(floats(params))
        self.addCleanup(uniform.release)
        self.assertEqual(program[block].size, uniform.size)
        program[block].binding = 0
        uniform.bind_to_uniform_block(0)
        for unit, (name, (dims, data)) in enumerate(maps.items()):
            if name not in program:
                continue
            tex = self.ctx.texture(dims, 4, floats(data), dtype="f4")
            self.addCleanup(tex.release)
            tex.build_mipmaps()
            tex.repeat_y = False
            tex.use(unit)
            program[name].value = unit
        frame = self.ctx.simple_framebuffer(size, components=4, dtype="f4")
        self.addCleanup(frame.release)
        frame.use()
        vao = self.ctx.vertex_array(program, [])
        self.addCleanup(vao.release)
        vao.render(vertices=3)
        self.assertEqual(self.ctx.error, "GL_NO_ERROR")
        return list(struct.iter_unpack("4f", frame.read(components=4, dtype="f4")))

    def sky(self, sun, sky=(0.5, 0.6, 0.8), cloud=0, moon=0):
        size = (64, 32)
        params = (
            *sky,
            1,
            *sky,
            0,
            0,
            1,
            0,
            sun,
            0,
            1,
            0,
            moon,
            0,
            0,
            0,
            0,
            0.25,
            0.25,
            0.25,
            cloud,
            0,
            0,
            5,
            128,
            1 / 64,
            1 / 32,
            0,
            0,
        )
        maps = {
            name: ((1, 1), (1, 1, 1, 1))
            for name in ["SunSprite", "MoonSprite", "Clouds"]
        }
        return self.draw(
            source("core/world_environment.fsh"), size, "WorldSky", params, maps
        )

    def test_indirect_sky_does_not_duplicate_direct_solar_or_lunar_discs(self):
        clear = self.sky(3.45)
        dark = self.sky(0)
        night = self.sky(0, (0.05, 0.08, 0.19), moon=0.21)
        cloudy = self.sky(3.45, cloud=1)
        self.assertGreater(clear[0][0], dark[0][0])
        self.assertLess(clear[0][0], 1)
        self.assertLess(night[0][2], 0.2)
        self.assertLess(cloudy[0][0], clear[0][0])
        self.assertLess(clear[-1][0], clear[0][0])

    def filter(self, kind, dims, values, roughness, size=(32, 16), samples=128):
        code = (
            source("core/environment.fsh")
            .replace("layout(push_constant)", "layout(std140)")
            .replace(
                "#version 330",
                f"#version 330\n#define {kind}\n#define SAMPLES {samples}",
            )
        )
        return self.draw(
            code,
            size,
            "FilterSettings",
            (1 / size[0], 1 / size[1], roughness, 2 * math.pi**2 / math.prod(dims)),
            {"Sampler0": (dims, values)},
        )

    def test_mirror_downsampling_preserves_subpixel_hdr_emission(self):
        field = [0.0, 0.0, 0.0, 1.0] * (32 * 16)
        for i in range(0, len(field), 16):
            field[i] = 8
        result = self.filter("SPECULAR", (32, 16), field, 0, (8, 4))
        for pixel in result:
            self.assertAlmostEqual(pixel[0], 2, places=4)

    def test_constant_radiance_is_invariant_across_distributions_and_poles(self):
        color = (0.25, 1, 4, 1)
        for kind in ["SPECULAR", "IRRADIANCE", "CHARLIE"]:
            for roughness in [0, 0.3, 0.6, 1]:
                for pixel in self.filter(kind, (64, 32), color * (64 * 32), roughness):
                    for a, b in zip(pixel, color, strict=True):
                        self.assertAlmostEqual(a, b, places=4)

    def test_sky_mip_ladder_matches_ggx_directional_moment(self):
        w, h = 128, 64
        field = [
            x
            for j in range(h)
            for _ in range(w)
            for x in ((1 + math.cos((j + 0.5) * math.pi / h)) / 2, 0, 0, 1)
        ]
        previous = 1.0
        for level in range(1, 8):
            rough = level / 7
            total = moment = 0.0
            for i in range(32768):
                cos = (i + 0.5) / 32768
                half_squared = (1 + cos) / 2
                weight = cos / (1 + (rough**4 - 1) * half_squared) ** 2
                total += weight
                moment += cos * weight
            values = self.filter(
                "SPECULAR", (w, h), field, rough, samples=16 if level < 3 else 64
            )
            self.assertLess(values[0][0], previous)
            previous = values[0][0]
            for i, pixel in enumerate(values):
                y = math.cos((i // 32 + 0.5) * math.pi / 16)
                target = 0.5 * (1 + y * moment / total)
                self.assertLess(abs(pixel[0] - target), 0.016)

    def test_rough_specular_converges_to_cosine_weighted_light(self):
        w, h = 128, 64
        field = [
            x
            for j in range(h)
            for _ in range(w)
            for x in ((1 + math.cos((j + 0.5) * math.pi / h)) / 2, 0, 0, 1)
        ]
        pole = []
        for roughness in [0, 0.4, 0.7, 1]:
            pole.append(self.filter("SPECULAR", (w, h), field, roughness)[0][0])
        self.assertEqual(pole, sorted(pole, reverse=True))
        for kind in ["SPECULAR", "IRRADIANCE"]:
            pixels = self.filter(kind, (w, h), field, 1)
            error = max(
                abs(px[0] - (0.5 + math.cos((i // 32 + 0.5) * math.pi / 16) / 3))
                for i, px in enumerate(pixels)
            )
            self.assertLess(error, 0.015)


if __name__ == "__main__":
    unittest.main()
