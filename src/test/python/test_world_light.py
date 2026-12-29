import struct
import unittest
from array import array

import moderngl as gl
import test_transmission as fixture


class WorldLight(unittest.TestCase):
    def setUp(self):
        self.ctx = gl.create_standalone_context(require=430, backend="egl")
        self.addCleanup(self.ctx.release)
        fixture.Transmission.setUp(self)
        self.addCleanup(self.target.release)

    draw = fixture.Transmission.draw
    texture_buffer = fixture.Transmission.texture_buffer

    def receiver(self, block, depth, pack=False):
        code = (
            fixture.shader("core/world_light.fsh")
            .split("void main()")[0]
            .replace("layout(push_constant)", "layout(std140)")
        )
        header = "#version 430\n#define SCENE_LIGHTS\n#define WORLD_BLOCKS"
        if pack:
            header += "\n#define PACK_SHADOWS"
        code = (
            code.replace("#version 330", header)
            + """
void main() {
    vec3 color=vec3(0.0);
    vec3 shade=vec3(0.0);
    illuminate(1,texelFetch(SceneLights,0),vec3(0.0),vec3(1.0,0.0,0.0),color,shade);
    result=vec4(shade,1.0);
}
"""
        )
        self.program = self.ctx.program(
            vertex_shader=fixture.VERTEX, fragment_shader=code
        )
        self.addCleanup(self.program.release)
        fixture.GL.glUseProgram(self.program.glo)
        light = [0, 0, 0, -1, 1, 0, 0, -3, 1, 1, 1, 0, 0, 0, 0, 0]
        if "SceneLights" in self.program:
            self.texture_buffer(
                "SceneLights",
                1,
                array("f", [1, 64, 1, 0.5] + light + fixture.IDENTITY),
                0x8814,
            )
        if "BlockField" in self.program:
            grid = array("I", [0]) * ((8 + 27 * 1024 + 8) * 4)
            grid[0] = 8
            grid[29] = 16
            grid[8 * 4 + 1] = int(block)
            self.texture_buffer("BlockField", 2, grid, 0x8D70)
            self.program["BlockGrid"].binding = 1
            uniform = self.ctx.buffer(struct.pack("3fi", 0.5, 0.5, 0.5, 1))
            self.addCleanup(uniform.release)
            uniform.bind_to_uniform_block(1)
        if "ShadowAtlas" in self.program:
            texture = self.ctx.texture(
                (64, 64), 1, struct.pack("f", depth) * 4096, dtype="f4"
            )
            self.addCleanup(texture.release)
            texture.use(0)
        return self.draw()[0]

    def test_roof_does_not_shade_terrain_a_second_time(self):
        self.assertEqual(self.receiver(True, 1), 0)
        self.assertEqual(self.receiver(True, 0), 0)
        self.assertGreater(self.receiver(False, 0), 0.5)
        self.assertEqual(self.receiver(False, 1), 0)

    def test_shader_pack_shadow_already_applied(self):
        self.assertEqual(self.receiver(False, 0, True), 0)
        self.assertGreater(self.receiver(False, 0, False), 0.5)

    def test_hdr_can_receive_light_above_white(self):
        code = fixture.shader("core/world_light.fsh").replace(
            "layout(push_constant)", "layout(std140)"
        )
        code = (
            code[: code.index("void main()")]
            + """
uniform float shadow;
uniform float light;
void main(){
    vec4 scene=vec4(4.0);
    vec3 irradiance=vec3(light);
    vec3 shade=vec3(shadow);
"""
            + code[code.index("    if (all(lessThanEqual(shade") :]
        )
        for mode, exponent in [("LINEAR", 1), ("SQUARE", 2), ("GAMMA", 2.2)]:
            header = f"#version 430\n#define PACK_{mode}"
            self.program = self.ctx.program(
                vertex_shader=fixture.VERTEX,
                fragment_shader=code.replace("#version 330", header),
            )
            self.addCleanup(self.program.release)
            for shadow, light, expected in [(0, 1, 6), (0.75, 0, 1), (0.5, 1, 4)]:
                self.program["shadow"] = shadow
                self.program["light"] = light
                color, _, _, alpha = self.draw()
                self.assertAlmostEqual(
                    (color + 4 ** (1 / exponent) * (1 - alpha)) ** exponent,
                    expected,
                    delta=1e-5,
                )


if __name__ == "__main__":
    unittest.main()
