import math
import unittest

import moderngl as gl
import test_materials as base


class Retroreflection(unittest.TestCase):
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

    def sample(self, view, light, roughness, strength):
        return self.render(
            "PBR RETROREFLECTION PACK_LINEAR",
            (0, roughness, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, strength, 0, 0, 0),
            position=tuple(-x for x in view),
            light=light,
        )[0]

    def test_reciprocal_body_return(self):
        view = (0.6, 0, 0.8)
        front = (-0.6, 0, 0.8)
        side = (0, 0.8, 0.6)
        self.assertAlmostEqual(self.sample(view, view, 0.5, 1), 3.2, delta=0.0001)
        for light in (view, front, side):
            for roughness in (0.15, 0.33, 0.5, 0.9, 1):
                full = self.sample(view, light, roughness, 1)
                reverse = self.sample(light, view, roughness, 1)
                self.assertAlmostEqual(full / light[2], reverse / view[2], delta=0.0001)
                self.assertAlmostEqual(
                    self.sample(view, light, roughness, 0), light[2], delta=0.0001
                )
                self.assertAlmostEqual(
                    self.sample(view, light, roughness, 0.5),
                    (light[2] + full) / 2,
                    delta=0.0001,
                )
                if roughness == 1:
                    self.assertAlmostEqual(full, light[2], delta=0.0001)

    def test_sheen_remains_separate(self):
        for strength in (0, 1):
            color = self.render(
                "PBR SHEEN RETROREFLECTION PACK_LINEAR",
                (
                    0,
                    0.4,
                    1,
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
                    0.6,
                    0.2,
                    0.7,
                    strength,
                    0,
                    0,
                    0,
                ),
                factor=(0, 0, 0, 1),
                position=(-0.8, 0, -0.6),
                light=(0.8, 0, 0.6),
            )
            if strength == 0:
                reference = color
            else:
                self.assertEqual(color, reference)

    def test_projected_lobe_integrates_to_one(self):
        fragment = (
            """#version 430
uniform float widthSquared;
uniform float cosine;
out float energy;
"""
            + base.source("include/retroreflection.glsl")
            + """
void main() {
    float nz = sqrt(gl_FragCoord.x/2048.0);
    float phi = gl_FragCoord.y*(6.28318530718/256.0);
    vec3 l = vec3(sqrt(1.0-nz*nz)*vec2(cos(phi),sin(phi)),nz);
    vec3 v = vec3(sqrt(1.0-cosine*cosine),0.0,cosine);
    energy = returnDistribution(vec3(0,0,1),v,l,widthSquared);
}
"""
        )
        p = self.ctx.program(vertex_shader=base.VERTEX, fragment_shader=fragment)
        self.addCleanup(p.release)
        vao = self.ctx.vertex_array(p, [])
        self.addCleanup(vao.release)
        frame = self.ctx.simple_framebuffer((2048, 256), components=1, dtype="f4")
        self.addCleanup(frame.release)
        self.addCleanup(self.frame.use)
        frame.use()
        for width in (0.12, 0.3, 0.5, 0.8, 1.0):
            p["widthSquared"].value = width * width
            for cosine in (0.01, 0.3, 0.7, 1.0):
                p["cosine"].value = cosine
                vao.render(vertices=3)
                values = memoryview(frame.read(components=1, dtype="f4")).cast("f")
                self.assertGreaterEqual(min(values), 0)
                self.assertAlmostEqual(math.fsum(values) / len(values), 1, delta=0.001)


if __name__ == "__main__":
    unittest.main()
