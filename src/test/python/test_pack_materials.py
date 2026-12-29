import struct
import unittest
from itertools import product

import moderngl as gl
from test_materials import SURFACE, UV, floats, source, srgb

VERTEX = """#version 460
void main() {
    gl_Position = vec4(vec2(gl_VertexID << 1 & 2, gl_VertexID & 2) * 2.0 - 1.0, 0, 1);
}
"""
EXTENSIONS = (
    "CLEARCOAT ANISOTROPY SHEEN IRIDESCENCE TRANSMISSION RETROREFLECTION SCATTER"
)
PARAMETERS = (
    (0.75, 0.3, 1, 0)
    + (0.7, 0, 1, 0)
    + (0.15, 0.6, 0.9, 0.8)
    + (0.45, 1.3, 200, 440)
    + (1, 1.5, 0, 0)
    + (0.4, 0, 0, 0)
    + (0.1, 0.2, 0.4, 0.3)
    + (0.25, 0, 0, 0)
)


def glsl(file, flags):
    defines = "".join(
        "#define " + key.replace("=", " ") + "\n" for key in flags.split()
    )
    shader = source("core/" + file).replace("#version 330", "#version 460\n" + defines)
    return shader.replace("layout(push_constant)", "layout(std140)").replace(
        "gl_VertexIndex", "gl_VertexID"
    )


class PackMaterials(unittest.TestCase):
    def setUp(self):
        self.ctx = gl.create_standalone_context(require=460, backend="egl")
        self.addCleanup(self.ctx.release)

    def track(self, resource):
        self.addCleanup(resource.release)
        return resource

    def render(self, file, flags, targets, parameters=(), maps=None, tile=0):
        fragment = glsl(file, flags)
        program = self.track(
            self.ctx.program(vertex_shader=VERTEX, fragment_shader=fragment)
        )
        inputs = {
            "Surface": parameters,
            "PackTransform": (1, 0, 0, tile, 0, 1, 0, 0),
            "Coverage": parameters,
        }
        for unit, (name, value) in enumerate(inputs.items()):
            if name in program:
                buffer = self.track(self.ctx.buffer(floats(value)))
                program[name].binding = unit
                buffer.bind_to_uniform_block(unit)
        for unit, (name, value) in enumerate((maps or {}).items()):
            tex = self.track(self.ctx.texture((1, 1), 4, floats(value), dtype="f4"))
            tex.use(unit)
            program[name].value = unit
        images = [
            self.track(self.ctx.texture((1, 1), 4, dtype="f4")) for _ in range(targets)
        ]
        fbo = self.track(self.ctx.framebuffer(images))
        fbo.use()
        self.track(self.ctx.vertex_array(program, [])).render(vertices=3)
        self.assertEqual(self.ctx.error, "GL_NO_ERROR")
        return [struct.unpack("4f", image.read()) for image in images]

    def test_entity_mask_uses_animated_cutoff_and_factor(self):
        texel = (0.25, 0.5, 0.75, 0.5)
        for factor, cutoff, visible in [
            (1, 0.25, 1),
            (1, 0.75, 0),
            (0.5, 0.25, 1),
            (0.5, 0.251, 0),
            (0, 0, 1),
        ]:
            params = (1, 1, 1, factor, 1, 1, cutoff, 1)
            (result,) = self.render(
                "translucent.fsh", "MASK_ONLY", 1, params, {"Sampler0": texel}
            )
            self.assertEqual(result, (*texel[:3], visible))

    def test_emissive_transmission_coverage_survives_mip_filtering(self):
        params = (1, 1, 1, 1, 1, 1, 0, 1)
        for flags in ("", "OLD_PBR", "LAB_PBR"):
            maps = {"Sampler0": (1, 1, 1, 1), "TransmittanceMap": (1, 1, 1, 0.5)}
            if flags:
                maps["PropertiesMap"] = (0, 0, 0, 0)
            (glass,) = self.render("translucent.fsh", flags, 1, params, maps)
            base, _ = self.render(
                "emissive_base.fsh",
                "EMISSION_LAYER",
                2,
                maps={"Sampler0": glass, "EmissionLayer": (1, 0, 0, 0.5)},
            )
            (mip,) = self.render(
                "mipmap.fsh", "COLOR_LEVEL", 1, maps={"Sampler0": base}
            )
            self.assertAlmostEqual(mip[3], 0.5)

    def test_extension_tiles(self):
        expected = [
            (0.75, 0.3, 0, 0.7),
            (0.15, 0.6, 0.9, 0.8),
            (0.45, 440, 1.3, 0.4),
            (0.03, 0.06, 0.12, 0.625),
        ]
        for mode in ["LAB_PBR", "OLD_PBR"]:
            flags = f"{mode} DETAILS_ONLY {EXTENSIONS}"
            for tile, wanted in enumerate(expected):
                with self.subTest(mode=mode, tile=tile):
                    got = self.render(
                        "pack_pbr.fsh", flags, 1, SURFACE + PARAMETERS, tile=tile
                    )
                    for a, b in zip(got[0], wanted, strict=True):
                        self.assertAlmostEqual(a, b, places=5)

    def test_extension_programs_link(self):
        variants = (
            "IRIDESCENCE",
            "ANISOTROPY SURFACE_MAPS=1 ANISOTROPY_MAP=0",
            "RETROREFLECTION SURFACE_MAPS=1 RETROREFLECTION_MAP=0",
            "SHEEN SURFACE_MAPS=2 SHEEN_ROUGHNESS_MAP=0 SHEEN_COLOR_MAP=1",
            "TRANSMISSION VOLUME SCATTER SURFACE_MAPS=3 TRANSMISSION_VOLUME_MAP=0 SCATTER_COMBINED_MAP=1 BENT_NORMAL_MAP=2",
            EXTENSIONS
            + " DIFFUSE_TRANSMISSION EMISSION_TARGET=4 VOLUME SURFACE_MAPS=4 PROPERTIES_DIFFUSE_MAP=0 SCATTER_STRENGTH_MAP=1 SCATTER_COLOR_MAP=2 COAT_NORMAL_MAP=3",
            "CLEARCOAT SURFACE_MAPS=2 COAT_MAP=0 COAT_NORMAL_MAP=1",
        )
        for mode, secondary, details, variant in product(
            ("LAB_PBR", "OLD_PBR"), ("", "SECONDARY_UV"), ("", "DETAILS_ONLY"), variants
        ):
            flags = f"{mode} {secondary} {details} {variant}"
            with self.subTest(flags=flags):
                vertex = glsl("pack_uv.vsh", flags) if secondary else VERTEX
                self.ctx.program(
                    vertex_shader=vertex, fragment_shader=glsl("pack_pbr.fsh", flags)
                ).release()
                self.assertEqual(self.ctx.error, "GL_NO_ERROR")

    def test_additive_layer_preserves_hdr_and_alpha(self):
        maps = {"Sampler0": (1, 1, 1, 0.4), "EmissionLayer": (1, 0, 0, 0.25)}
        for extra in [False, True]:
            flags = "EMISSION_LAYER"
            if extra:
                flags += " EMISSION_MAP"
                maps["EmissionMap"] = (0, 1, 0, 3 / 255)
            base, emission = self.render("emissive_base.fsh", flags, 2, maps=maps)
            self.assertAlmostEqual(base[3], 0.4)
            self.assertAlmostEqual(
                emission[0], srgb(0.25 / (8 if extra else 1)), places=5
            )
            self.assertAlmostEqual(emission[1], srgb(0.5 if extra else 0), places=5)
            self.assertEqual(round(emission[3] * 255), 4 if extra else 1)

    def test_hdr_overlay_filtering_preserves_mean_radiance(self):
        flags = "EMISSION_MAP EMISSION_LAYER"
        layers = {"Sampler0": (1, 1, 1, 1), "EmissionLayer": (0, 1, 0, 0.25)}
        samples = []
        for red in (0, 1):
            layers["EmissionMap"] = (red, 0, 0, 3 / 255)
            _, glow = self.render("emissive_base.fsh", flags, 2, maps=layers)
            samples.append(glow)
        exponent = round(255 * (samples[0][3] + samples[1][3]) / 2) - 1
        for channel, expected in enumerate((2, 0.25, 0)):
            mean = (
                sum(
                    ((v[channel] + 0.055) / 1.055) ** 2.4
                    if v[channel] > 0.04045
                    else v[channel] / 12.92
                    for v in samples
                )
                / 2
            )
            self.assertAlmostEqual(mean * 2**exponent, expected, places=5)

    def test_scattering_respects_transmission_and_metallic_masks(self):
        flags = "LAB_PBR TRANSMISSION SCATTER"
        for metallic, transmission, scatter in [
            (0, 1, 1),
            (0, 0, 1),
            (1, 1, 1),
            (0.25, 0.8, 0.5),
        ]:
            params = (
                (metallic, *SURFACE[1:])
                + (transmission, 1.5, 0, 0)
                + (1, 0.5, 0, scatter)
                + (0.25, 0, 0, 0)
            )
            _, specular, transmitted = self.render("pack_pbr.fsh", flags, 3, params)
            (fallback,) = self.render(
                "pack_pbr.fsh", flags + " TRANSMISSION_ONLY", 1, params
            )
            self.assertEqual(fallback, transmitted)
            (details,) = self.render(
                "pack_pbr.fsh", flags + " DETAILS_ONLY", 1, params, tile=3
            )
            expected = (1 - metallic) * transmission
            self.assertAlmostEqual(transmitted[3], expected * (1 - scatter), places=5)
            self.assertAlmostEqual(
                max(0, (255 * specular[2] - 65) / 190), expected * scatter, places=5
            )
            self.assertAlmostEqual(details[0], expected * scatter, places=5)
            self.assertAlmostEqual(details[3], 0.625, places=5)

    def test_scatter_follows_independent_textures(self):
        flags = "LAB_PBR TRANSMISSION SCATTER SURFACE_MAPS=3 METALLIC_MAP=0 TRANSMISSION_MAP=1 SCATTER_STRENGTH_MAP=2"
        params = (1, *SURFACE[1:], 1, 1.5, 0, 0, 1, 0, 0, 1, -0.5, 0, 0, 0) + UV * 3
        pixels = {
            "MetallicMap": (0.25, 0, 0, 0),
            "TransmissionMap": (0.5, 0, 0, 0),
            "ScatterStrengthMap": (0, 0, 0, 0.75),
        }
        _, _, transmission = self.render("pack_pbr.fsh", flags, 3, params, pixels)
        (details,) = self.render(
            "pack_pbr.fsh", flags + " DETAILS_ONLY", 1, params, pixels, tile=3
        )
        self.assertAlmostEqual(transmission[3], 0.09375)
        self.assertEqual(details, (0.28125, 0, 0, 0.25))

    def test_pack_format_channels(self):
        params = (0.75, 0.3, 1, 0, 0.5, 0, 0, 0, 0.04, 0.04, 0.04, 1)
        for mode, expected in [
            ("LAB_PBR", (0.7, 1, 0, 127 / 255)),
            ("OLD_PBR", (0.7, 0.75, 0.5, 1)),
        ]:
            _, specular = self.render("pack_pbr.fsh", mode, 2, params)
            for a, b in zip(specular, expected, strict=True):
                self.assertAlmostEqual(a, b, places=6)


if __name__ == "__main__":
    unittest.main()
