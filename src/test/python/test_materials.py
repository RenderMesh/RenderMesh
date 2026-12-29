import math
import re
import struct
import unittest
from pathlib import Path

import moderngl as gl

SHADERS = (
    Path(__file__).resolve().parents[2] / "main/resources/assets/rendermesh/shaders"
)
MC = {
    "dynamictransforms.glsl": "uniform mat4 ModelViewMat; uniform vec3 ModelOffset;",
    "light.glsl": """uniform vec3 Light0_Direction;
    const vec3 Light1_Direction = vec3(0,0,0);
    const float MINECRAFT_LIGHT_POWER = 1.0;
    const float MINECRAFT_AMBIENT_LIGHT = 0.0;""",
    "projection.glsl": "uniform mat4 ProjMat;",
    "oit.glsl": "",
    "fog.glsl": "",
}
VERTEX = """#version 460
layout(location=0) out vec2 uv;
layout(location=1) out vec4 tint;
uniform vec4 factor;
uniform vec3 position;
#ifdef VERTEX_LIGHT
layout(location=2) out vec3 backColor;
#else
layout(location=2) out vec3 relativePosition;
layout(location=3) out vec3 worldNormal;
layout(location=4) flat out vec3 lightColor;
layout(location=13) flat out vec4 localLight;
uniform vec4 exposure;
layout(location=5) out vec4 coordinates;
layout(location=6) out vec4 worldTangent;
layout(location=10) flat out mat3 objectFromWorld;
#endif
void main() {
    uv = vec2(gl_VertexID << 1 & 2, gl_VertexID & 2);
    gl_Position = vec4(uv*2.0-1.0,0,1);
    tint = factor;
#ifdef VERTEX_LIGHT
    backColor = factor.rgb;
#else
    relativePosition = position + vec3(uv - 0.5, 0);
    worldNormal = vec3(0,0,1);
    lightColor = vec3(1);
    localLight = exposure;
    coordinates = uv.xyxy;
    worldTangent = vec4(1,0,0,1);
    objectFromWorld = mat3(1);
#endif
}
"""
WHITE = (1, 1, 1, 1)
SURFACE = (0, 0.45, 1, 0, 0, 0, 0, 0, 0.04, 0.04, 0.04, 1)
IDENTITY = tuple(float(i % 5 == 0) for i in range(16))
UV = (1, 0, 0, 0, 0, 1, 0, 0)


def source(name):
    return re.sub(
        r"#include <(.*?):(.*?)>",
        lambda m: MC[m[2]] if m[1] == "minecraft" else source("include/" + m[2]),
        (SHADERS / name).read_text(),
    )


def srgb(v):
    return v * 12.92 if v <= 0.0031308 else 1.055 * v ** (1 / 2.4) - 0.055


def floats(values):
    return struct.pack(f"{len(values)}f", *values)


class Materials(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.ctx = gl.create_standalone_context(require=460, backend="egl")
        cls.frame = cls.ctx.simple_framebuffer((1, 1), components=4, dtype="f4")
        cls.frame.use()

    @classmethod
    def tearDownClass(cls):
        cls.frame.release()
        cls.ctx.release()

    def render(
        self,
        flags="PBR",
        surface=SURFACE,
        position=(0, 0, -4),
        factor=WHITE,
        light=(0, 0, 1),
        maps=None,
        ortho=False,
        env=None,
        exposure=(0, 0, 0, 1),
    ):
        defines = "#define NO_FOG\n" + "".join(
            f"#define {x.replace('=', ' ')}\n" for x in flags.split()
        )
        vertex, fragment = [
            s.replace("#version 460\n", "#version 460\n" + defines)
            for s in (VERTEX, source("core/model.fsh"))
        ]
        program = self.ctx.program(vertex_shader=vertex, fragment_shader=fragment)
        self.addCleanup(program.release)
        for name, value in {
            "factor": factor,
            "exposure": exposure,
            "position": position,
            "Light0_Direction": light,
            "ModelViewMat": IDENTITY,
            "ProjMat": IDENTITY if ortho else (*IDENTITY[:11], -1, *IDENTITY[12:]),
        }.items():
            if name in program:
                program[name].value = value
        for index, (block, values) in enumerate(
            [
                ("Surface", surface),
                ("Environment", env),
                ("ReflectionCamera", IDENTITY + (0, 0, 0, 1)),
            ]
        ):
            if block in program:
                self.assertEqual(program[block].size, len(values) * 4, block)
                data = self.ctx.buffer(floats(values))
                self.addCleanup(data.release)
                program[block].binding = index
                data.bind_to_uniform_block(index)
        for index, (name, pixels) in enumerate((maps or {}).items()):
            if name not in program:
                continue
            tex = self.ctx.texture((len(pixels) // 4, 1), 4, floats(pixels), dtype="f4")
            self.addCleanup(tex.release)
            tex.use(index)
            program[name].value = index
        vao = self.ctx.vertex_array(program, [])
        self.addCleanup(vao.release)
        self.frame.clear()
        vao.render(vertices=3)
        self.assertEqual(self.ctx.error, "GL_NO_ERROR")
        result = struct.unpack("4f", self.frame.read(components=4, dtype="f4"))
        self.assertTrue(all(math.isfinite(v) for v in result))
        return result

    def test_unlit(self):
        for g in [0, 0.001, 0.0031308, 0.21763764, 0.5, 1]:
            value = self.render(
                "VERTEX_LIGHT LINEAR_UNLIT TEXTURED TRANSLUCENT",
                factor=(1, g, 0, 0.7),
                maps={"Sampler0": (0.5, 1, 1, 0.5)},
            )
            for a, b in zip(value, (0.5, srgb(g), 0, 0.35), strict=True):
                self.assertAlmostEqual(a, b, places=5)

    def test_orthographic(self):
        center = self.render(ortho=True)
        self.assertNotEqual(center, self.render(position=(4, 0, -4)))
        for x in [-4, 1, 4]:
            self.assertEqual(center, self.render(position=(x, 0, -4), ortho=True))

    def test_retroreflection(self):
        opts = {"position": (-3, 0, -4), "light": (0.6, 0, 0.8)}
        normal = self.render(**opts)
        for strength in [0, 0.5, 1]:
            retro = self.render(
                "PBR RETROREFLECTION", SURFACE + (strength, 0, 0, 0), **opts
            )
            if strength == 0:
                self.assertEqual(normal, retro)
            else:
                self.assertGreater(retro[0], normal[0])

    def test_room_rejects_sky_and_retains_local_light(self):
        maps = {
            "BrdfLookup": (1, 0, 0, 1),
            "RadianceMap": (0, 0, 1, 1),
            "IrradianceMap": (0, 0, 1, 1),
        }

        def sample(block, sky, strength=1):
            return self.render(
                "PBR IMAGE_BASED_LIGHTING",
                maps=maps,
                env=(1, 0, strength, 0, 0, 1, 0, 0),
                exposure=(block, 0, 0, sky),
            )

        self.assertEqual(sample(0, 0), (0, 0, 0, 1))
        inside = sample(0.5, 0)
        self.assertGreater(inside[0], 0.1)
        self.assertEqual(inside[1:3], (0, 0))
        self.assertEqual((0, 0, 0, 1), sample(0.5, 0, 0))
        self.assertGreater(sample(0, 1)[2], sample(0, 0.5)[2])
        self.assertGreater(sample(0, 0.5)[2], 0)
        self.assertEqual(sample(0, 1)[0], 0)
        coat = self.render(
            "PBR IMAGE_BASED_LIGHTING CLEARCOAT",
            SURFACE + (1, 0.3, 1, 0),
            maps=maps,
            env=(1, 0, 1, 0, 0, 1, 0, 0),
            exposure=(0, 0, 0, 0),
        )
        self.assertEqual(coat, (0, 0, 0, 1))

    def test_reflected_local_radiance_survives_a_roof(self):
        def sample(sky, strength):
            return self.render(
                "PBR IMAGE_BASED_LIGHTING WORLD_REFLECTIONS",
                (1, 0.08, *SURFACE[2:]),
                position=(0, 0, -2),
                maps={
                    "BrdfLookup": (1, 0, 0, 1),
                    "IrradianceMap": (0, 0, 1, 1),
                    "RadianceMap": (0, 0, 1, 1),
                    "WorldFrame": (1, 0, 0, 1.968),
                },
                env=(1, 0, strength, 0, 0, 1, 0, 0),
                exposure=(0, 0, 0, sky),
            )

        self.assertGreater(sample(1, 1)[0], 0.5)
        self.assertGreater(sample(0, 1)[0], 0.5)
        self.assertEqual(sample(0, 1)[2], 0)
        self.assertEqual(sample(0, 0), (0, 0, 0, 1))

    def test_ibl_direction_and_occlusion(self):
        gradient = tuple(x / 16 if c < 3 else 1 for x in range(16) for c in range(4))
        opts = {
            "position": (-3, 0, -4),
            "env": (1, 0, 1, 0, 0, 0, 0, 0),
            "maps": {
                "BrdfLookup": (1, 0, 0, 1),
                "RadianceMap": gradient,
                "IrradianceMap": WHITE,
            },
        }
        flags = "PBR IMAGE_BASED_LIGHTING"
        metal = (1, 0.2, *SURFACE[2:])
        ref = self.render(flags, metal, **opts)

        def brushed(strength, x, y):
            return self.render(
                flags + " ANISOTROPY TANGENTS", metal + (strength, x, y, 0), **opts
            )

        self.assertEqual(ref, brushed(0, 1, 0))
        self.assertNotEqual(brushed(1, 1, 0), brushed(1, 0, 1))
        self.assertNotEqual(
            ref, self.render(flags + " RETROREFLECTION", metal + (1, 0, 0, 0), **opts)
        )
        opts["maps"]["OcclusionMap"] = (0.3, 0, 0, 1)
        spec = self.render(
            flags + " SURFACE_MAPS=1 OCCLUSION_MAP=0",
            (*metal[:3], 1, *metal[4:], *UV),
            **opts,
        )
        self.assertGreater(spec[0], srgb(0.3 * ((ref[0] + 0.055) / 1.055) ** 2.4))
        opts["maps"]["BentNormalMap"] = (1, 0.5, 0.5, 1)
        opts["maps"]["IrradianceMap"] = gradient
        plain = self.render(flags, **opts)
        bent = self.render(
            flags + " SURFACE_MAPS=1 BENT_NORMAL_MAP=0 TANGENTS", SURFACE + UV, **opts
        )
        self.assertNotEqual(plain, bent)

    def test_scatter_hemispheres(self):
        flags = "PBR TRANSMISSION SCENE_COLOR"
        optical = SURFACE + (1, 1.5, 0, 0)
        maps = {"SceneColor": (0.1, 0.1, 0.1, 1)}
        ref = self.render(flags, optical, maps=maps)

        def scatter(amount, phase):
            return self.render(
                flags + " SCATTER",
                optical + (1, 0.1, 0, amount, phase, 0, 0, 0),
                maps=maps,
            )

        self.assertEqual(ref, scatter(0, 0.4))
        self.assertGreater(scatter(1, -0.99)[0], scatter(1, 0.99)[0])
        self.assertGreater(scatter(1, 0)[0], scatter(1, 0)[1])
        volume = SURFACE + (1, 1.5, 0, 0.5, -1, -1, -1, 1) + IDENTITY[:12]
        ref = self.render(flags + " VOLUME", volume, maps=maps)
        for strength in [0, 0.01, 0.5, 1]:
            value = self.render(
                flags + " VOLUME SCATTER",
                volume + (1, 0, 0, strength, 0.9, 0, 0, 0),
                maps=maps,
            )
            self.assertEqual(ref[1:], value[1:])
            if strength:
                self.assertGreater(value[0], ref[0])
            else:
                self.assertEqual(value, ref)

    def test_opaque_mip(self):
        texels = (73, 191, 227, 0, 213, 226, 82, 0, 152, 211, 145, 0, 234, 232, 60, 0)
        image = self.ctx.texture((2, 2), 4, bytes(texels))
        self.addCleanup(image.release)
        image.use(0)
        for mode, expected in [
            ("COLOR", (0, 0, 0, 0)),
            ("SRGB", (182, 216, 148, 0)),
            ("OPAQUE", (182, 216, 148, 255)),
        ]:
            shader = source("core/mipmap.fsh")
            shader = shader.replace(
                "#version 330", f"#version 330\n#define {mode}_LEVEL"
            )
            p = self.ctx.program(vertex_shader=VERTEX, fragment_shader=shader)
            self.addCleanup(p.release)
            vao = self.ctx.vertex_array(p, [])
            self.addCleanup(vao.release)
            vao.render(vertices=3)
            self.assertEqual(tuple(self.frame.read(components=4)), expected)

    def test_cloth_environment(self):
        maps = {
            "BrdfLookup": (1, 0, 0, 1),
            "RadianceMap": (0, 0, 0, 1),
            "IrradianceMap": (0, 0, 0, 1),
            "CharlieMap": (1, 0, 0, 1),
        }
        value = self.render(
            "PBR IMAGE_BASED_LIGHTING SHEEN",
            SURFACE + (1, 1, 1, 0.6),
            position=(-4, 0, -1),
            maps=maps,
            env=(1, 0, 1, 0, 0, 0, 0, 0),
        )
        self.assertGreater(value[0], 0.1)
        self.assertEqual(value[1:3], (0, 0))

    def test_parallax_intersection_and_shadow(self):
        flags = "PBR LAB_PBR TEXTURED NORMAL_MAP=0 SURFACE_MAPS=1"
        data = (0, 0.4, 1, *SURFACE[3:], *UV)
        base = tuple(v for i in range(64) for v in ((i + 0.5) / 64, 0, 0, 1))
        normal = lambda height: tuple(
            v for i in range(64) for v in (0.5, 0.5, 1, height((i + 0.5) / 64))
        )

        def sample(height, light=(0, 0, 1), ortho=False):
            return self.render(
                flags + " PARALLAX",
                data,
                position=(-4, 0, -4),
                maps={"Sampler0": base, "NormalMap": normal(height)},
                light=light,
                ortho=ortho,
            )[0]

        slope = sample(lambda x: x)
        self.assertAlmostEqual(slope, sample(lambda x: 1 - 0.5 / 0.6), places=4)
        self.assertGreater(sample(lambda x: 1), slope)
        self.assertEqual(
            sample(lambda x: x, ortho=True), sample(lambda x: 1, ortho=True)
        )
        self.assertLess(
            sample(lambda x: float(x > 0.6), (0.8, 0, 0.6), True),
            sample(lambda x: 0, (0.8, 0, 0.6), True) * 0.5,
        )

    def test_zero_layers_are_neutral(self):
        flags = "PBR CLEARCOAT ANISOTROPY SHEEN IRIDESCENCE TRANSMISSION VOLUME RETROREFLECTION SCATTER"
        neutral = (
            0,
            0,
            1,
            0,
            0,
            1,
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            1.3,
            100,
            400,
            0,
            1.5,
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            1,
            1,
            1,
            0,
            0,
            0,
            0,
            0,
        )
        neutral = neutral[:23] + (1,) + IDENTITY[:12] + neutral[24:]
        for x in [0, 0.1, 1, 10]:
            opts = {
                "position": (x, 0, -1),
                "factor": (0.2, 0.5, 0.8, 1),
                "light": (0.6, 0, 0.8),
            }
            control = self.render(**opts)
            layered = self.render(flags, SURFACE + neutral, **opts)
            for target, actual in zip(control, layered, strict=True):
                self.assertAlmostEqual(target, actual, places=5)

    def test_scatter_limits(self):
        fragment = (
            """#version 460
#define VOLUME
uniform float phase;
uniform float depth;
uniform float strength;
layout(location=0) out vec4 pixel;
"""
            + source("include/scattering.glsl").split("void scatterLight")[0]
            + """
void main(){
    vec3 reflected,transmitted;
    vec3 albedo = singleAlbedo(vec3(strength),phase);
    slabFlux(vec3(depth),albedo,phase,reflected,transmitted);
    pixel=vec4(reflected.r,transmitted.r,albedo.r,1);
}
"""
        )
        program = self.ctx.program(vertex_shader=VERTEX, fragment_shader=fragment)
        self.addCleanup(program.release)
        vao = self.ctx.vertex_array(program, [])
        self.addCleanup(vao.release)
        for phase in [-0.999, 0, 0.5, 0.999]:
            program["phase"].value = phase
            for depth in [0, 0.00001, 0.1, 1, 10, 10000]:
                program["depth"].value = depth
                previous = 0
                for strength in [0, 0.01, 0.25, 0.5, 0.75, 1]:
                    program["strength"].value = strength
                    vao.render(vertices=3)
                    front, back, albedo = struct.unpack(
                        "3f", self.frame.read(components=3, dtype="f4")
                    )
                    self.assertTrue(0 <= albedo <= 1 and front >= 0 and back >= 0)
                    self.assertLessEqual(front + back + math.exp(-depth), 1.00005)
                    self.assertGreaterEqual(front + back + 1e-5, previous)
                    if strength == 0 or depth == 0:
                        self.assertEqual((front, back), (0, 0))
                    previous = front + back

    def test_glsl_330(self):
        for flags in [
            "TRANSMISSION SCENE_COLOR",
            "TRANSMISSION VOLUME SCENE_COLOR DISPERSION IMAGE_BASED_LIGHTING",
            "NORMAL_MAP=0 SURFACE_MAPS=1",
            "SHEEN IRIDESCENCE ANISOTROPY CLEARCOAT RETROREFLECTION IMAGE_BASED_LIGHTING",
            "TRANSMISSION VOLUME SCATTER SCENE_COLOR REFRACTION_MIDDLE",
            "TEXTURED LAB_PBR NORMAL_MAP=0 PARALLAX SURFACE_MAPS=1",
        ]:
            with self.subTest(flags=flags):
                header = "#version 330 core\n#extension GL_ARB_separate_shader_objects : require\n"
                header += "#define NO_FOG\n#define PBR\n"
                header += "".join(
                    f"#define {f.replace('=', ' ')}\n" for f in flags.split()
                )
                vertex, fragment = [
                    s.replace("#version 460\n", header)
                    for s in (VERTEX, source("core/model.fsh"))
                ]
                self.ctx.program(
                    vertex_shader=vertex, fragment_shader=fragment
                ).release()


if __name__ == "__main__":
    unittest.main()
