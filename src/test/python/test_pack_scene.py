import math
import struct
import unittest
from itertools import product

import moderngl as gl
import test_materials as base

ENCODINGS = {"SQUARE": 2.0, "LINEAR": 1.0, "GAMMA": 2.2}


class PackScene(unittest.TestCase):
    render = base.Materials.render

    @classmethod
    def setUpClass(cls):
        cls.ctx = gl.create_standalone_context(require=460, backend="egl")
        cls.frame = cls.ctx.simple_framebuffer((1, 1), components=4, dtype="f4")
        cls.frame.use()

    @classmethod
    def tearDownClass(cls):
        cls.frame.release()
        cls.ctx.release()

    def test_volume_distance_preserves_baked_scale(self):
        source = (
            """#version 460
#define VOLUME
const mat3 VolumeInverse = mat3(4.0,0,0,0,0.5,0,0,0,1);
layout(location=0) out vec4 pixel;
"""
            + base.source("include/transmission.glsl")
            + """
void main(){
    pixel = vec4(volumeDistance(vec3(1,0,0), 2.0), volumeDistance(vec3(0,1,0), 2.0),
        volumeDistance(normalize(vec3(1,1,0)), 2.0), volumeDistance(vec3(0,0,1), 2.0));
}
"""
        )
        program = self.ctx.program(vertex_shader=base.VERTEX, fragment_shader=source)
        self.addCleanup(program.release)
        vao = self.ctx.vertex_array(program, [])
        self.addCleanup(vao.release)
        vao.render(vertices=3)
        values = struct.unpack("4f", self.frame.read(components=4, dtype="f4"))
        for actual, expected in zip(
            values, (0.5, 4.0, 2.0 / math.sqrt((16 + 0.25) / 2), 2.0), strict=True
        ):
            self.assertAlmostEqual(actual, expected, places=5)

    def test_bsl_exposure_and_refraction_units(self):
        for curve, power in (("SQUARE", 2), ("LINEAR", 1)):
            hdr = (0.08, 1.0, 3.0)
            color = self.render(
                f"PBR PACK_{curve} BSL_SCENE",
                (*base.SURFACE[:4], *hdr, 0, 0, 0, 0, 0),
                light=(0, 0, 0),
            )
            for measured, expected in zip(color[:3], hdr, strict=True):
                self.assertAlmostEqual(measured**power * 4, expected, places=5)
            shader = base.source("core/scene_color.fsh").replace(
                "#version 330", f"#version 330\n#define PACK_{curve}\n#define BSL_SCENE"
            )
            program = self.ctx.program(
                vertex_shader=base.VERTEX, fragment_shader=shader
            )
            self.addCleanup(program.release)
            tex = self.ctx.texture((1, 1), 4, base.floats(color), dtype="f4")
            self.addCleanup(tex.release)
            tex.use(0)
            vao = self.ctx.vertex_array(program, [])
            self.addCleanup(vao.release)
            vao.render(vertices=3)
            for measured, expected in zip(
                struct.unpack("3f", self.frame.read(components=3, dtype="f4")),
                hdr,
                strict=True,
            ):
                self.assertAlmostEqual(measured, expected, places=5)

    def test_chromatic_fresnel_matches_cauchy(self):
        for eta, dispersion in [(1, 1), (1.33, 0), (1.5, 1), (1.75, 2.04), (2.5, 5)]:
            f0 = ((eta - 1) / (eta + 1)) ** 2
            half = (eta - 1) * dispersion / 40
            surface = (
                0,
                0.2,
                1,
                0,
                0,
                0,
                0,
                0,
                f0,
                f0,
                f0,
                1,
                1,
                eta,
                half,
                1,
                0,
                0,
                0,
                1,
                *base.IDENTITY[:12],
            )
            transmitted = self.render(
                "PBR TRANSMISSION VOLUME SCENE_COLOR DISPERSION PACK_LINEAR",
                surface,
                light=(0, 0, 0),
                maps={"SceneColor": base.WHITE},
            )
            for value, wavelength in zip(
                transmitted[:3], (700, 546.1, 435.8), strict=True
            ):
                shift = (1 / wavelength**2 - 1 / 587.56**2) / (
                    1 / 486.13**2 - 1 / 656.27**2
                )
                index = max(1, eta + 2 * half * shift)
                self.assertAlmostEqual(
                    value, 1 - ((index - 1) / (index + 1)) ** 2, places=5
                )

    def test_pack_owns_tonemapping(self):
        for name, power in ENCODINGS.items():
            for energy in (0.02, 0.5, 1.0, 4.5, 16.0):
                with self.subTest(name=name, energy=energy):
                    result = self.render(
                        f"PBR IMAGE_BASED_LIGHTING PACK_{name}",
                        (0, 0.5, 1, 0, energy, 0, 0, 0, 0, 0, 0, 0),
                        maps={
                            "IrradianceMap": base.WHITE,
                            "RadianceMap": base.WHITE,
                            "BrdfLookup": base.WHITE,
                        },
                        env=(1, 0, 0, 0, 0, 0, 0, 0),
                    )
                    self.assertAlmostEqual(result[0] ** power, energy, delta=0.00003)
                    self.assertEqual(result[1:], (0, 0, 1))

    def test_glass_transmits_unclipped_background(self):
        for name, power in ENCODINGS.items():
            values = (0.04, 0.5, 6.0)
            result = self.render(
                f"PBR TRANSMISSION SCENE_COLOR PACK_{name}",
                (0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0, 0),
                maps={"SceneColor": (*values, 1)},
            )
            for actual, expected in zip(result[:3], values, strict=True):
                self.assertAlmostEqual(actual**power, expected, delta=0.00003)

    def test_primary_reconstruction(self):
        def sumprod(a, b):
            return sum(x * y for x, y in zip(a, b, strict=True))

        xyz_to_rgb = (
            (3.2404542, -1.5371385, -0.4985314),
            (-0.969266, 1.8760108, 0.041556),
            (0.0556434, -0.2040259, 1.0572252),
        )
        primaries_xyz = (
            (0.49, 0.17697, 0),
            (0.31, 0.81240, 0.01),
            (0.20, 0.01063, 0.99),
        )
        primaries = [
            tuple(sumprod(row, xyz) for row in xyz_to_rgb) for xyz in primaries_xyz
        ]

        def band(index, color):
            x, y, z = primaries[index - 1]
            a, b, c = primaries[index - 2]
            normal = (y * c - z * b, z * a - x * c, x * b - y * a)
            return sumprod(normal, color) / sumprod(normal, primaries[index])

        fragment = (
            """#version 460
#define DISPERSION
#define VOLUME
uniform vec4 Optical;
const mat3 VolumeInverse = mat3(1);
uniform vec3 red, green, blue;
out vec4 pixel;
"""
            + base.source("include/transmission.glsl")
            + """
void main() {
    pixel = vec4(dispersedRadiance(red, green, blue), 1.0);
}
"""
        )
        program = self.ctx.program(vertex_shader=base.VERTEX, fragment_shader=fragment)
        self.addCleanup(program.release)
        vao = self.ctx.vertex_array(program, [])
        self.addCleanup(vao.release)
        colors = [
            (0, 0, 0),
            (1, 1, 1),
            (1, 0, 0),
            (0, 1, 0),
            (0, 0, 1),
            (3, 1, 0.01),
            (0.1, 0.2, 2.1),
        ]
        for samples in product(colors, repeat=3):
            for name, color in zip(("red", "green", "blue"), samples, strict=True):
                program[name].value = color
            vao.render(vertices=3)
            rgb = struct.unpack("3f", self.frame.read(components=3, dtype="f4"))
            amplitudes = [band(i, color) for i, color in enumerate(samples)]
            for value, channel in zip(rgb, zip(*primaries), strict=True):
                expected = max(0, sumprod(amplitudes, channel))
                self.assertAlmostEqual(value, expected, places=5, msg=str(samples))


if __name__ == "__main__":
    unittest.main()
