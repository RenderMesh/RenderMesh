use super::clip::{Clip, Corner, Solid};
use crate::schema::{Error, Result};
use glam::{Vec2, Vec3};
use std::f32::consts::TAU;

struct End {
    center: Vec3,
    radius: f32,
    color: u32,
    cap: u32,
}

impl End {
    fn parse(words: &[u32]) -> Result<Self> {
        let center = Vec3::new(
            f32::from_bits(words[0]),
            f32::from_bits(words[1]),
            f32::from_bits(words[2]),
        );
        let radius = f32::from_bits(words[3]);
        if !center.is_finite() || !radius.is_finite() || radius <= 0.0 || words[5] > 3 {
            return Err(Error::Input);
        }
        Ok(Self {
            center,
            radius,
            color: words[4],
            cap: words[5],
        })
    }
}

fn sphere(sides: usize) -> Solid {
    let mut solid = Solid::default();
    let steps = sides / 4;
    let mut previous = 0;
    for band in 0..=steps * 2 {
        let start = solid.vertices.len();
        let count = 4 * band.min(steps * 2 - band);
        let (z, radial) = (TAU * (band as f32 / sides as f32 - 0.25)).sin_cos();
        for i in 0..count.max(1) {
            let point = if count > 0 {
                let circle = Vec2::from_angle(TAU * i as f32 / count as f32);
                (circle * radial).extend(z)
            } else {
                Vec3::Z * z
            };
            solid.vertices.push(Corner {
                point,
                normal: point,
                color: u32::MAX,
            });
        }
        let lower = start - previous;
        if lower == 1 || (lower != 0 && count == 0) {
            for i in 0..4 {
                solid.faces.push(if count == 0 {
                    [previous + i, previous + (i + 1) % 4, start]
                } else {
                    [previous, start + (i + 1) % 4, start + i]
                });
            }
        } else if lower > 1 {
            let (mut i, mut j) = (0, 0);
            while i < lower || j < count {
                let a = previous + i % lower;
                let b = start + j % count;
                if (i + 1) * count <= (j + 1) * lower {
                    i += 1;
                    solid.faces.push([a, previous + i % lower, b]);
                } else {
                    j += 1;
                    solid.faces.push([a, start + j % count, b]);
                }
            }
        }
        previous = start;
    }
    solid
}

struct Revolve {
    sphere: Solid,
    shape: Solid,
    directions: Vec<Vec2>,
    latitudes: Vec<Vec2>,
}

impl Revolve {
    fn new(sides: usize) -> Self {
        let step = TAU / sides as f32;
        let directions: Vec<_> = (0..sides)
            .map(|i| Vec2::from_angle(step * i as f32))
            .collect();
        let latitudes = directions[..sides / 4].to_vec();
        Self {
            sphere: sphere(sides),
            shape: Solid::default(),
            directions,
            latitudes,
        }
    }

    fn ring(&mut self, axis: Vec3, u: Vec3, end: &End, angle: Vec2, slope: Vec2) -> usize {
        let start = self.shape.vertices.len();
        let v = axis.cross(u);
        for dir in &self.directions {
            let radial = dir.x * u + dir.y * v;
            self.shape.vertices.push(Corner {
                point: end.center + end.radius * (angle.x * radial + angle.y * axis),
                normal: slope.x * radial + slope.y * axis,
                color: end.color,
            });
        }
        start
    }

    fn join(&mut self, lower: usize, upper: usize) {
        let sides = self.directions.len();
        for i in 0..sides {
            let next = (i + 1) % sides;
            self.shape
                .faces
                .push([lower + i, lower + next, upper + next]);
            self.shape.faces.push([lower + i, upper + next, upper + i]);
        }
    }

    fn fan(&mut self, ring: usize, center: Corner) {
        let index = self.shape.vertices.len();
        self.shape.vertices.push(center);
        let n = self.directions.len();
        for i in 0..n {
            self.shape.faces.push([ring + i, ring + (i + 1) % n, index]);
        }
    }

    fn cap(&mut self, axis: Vec3, u: Vec3, end: &End) {
        let rounded = end.cap == 1;
        let slope = if rounded { Vec2::X } else { Vec2::Y };
        let mut ring = self.ring(axis, u, end, Vec2::X, slope);
        if rounded {
            for i in 1..self.latitudes.len() {
                let angle = self.latitudes[i];
                let next = self.ring(axis, u, end, angle, angle);
                self.join(ring, next);
                ring = next;
            }
        }
        self.fan(
            ring,
            Corner {
                point: if rounded {
                    end.center + axis * end.radius
                } else {
                    end.center
                },
                normal: axis,
                color: end.color,
            },
        );
    }

    fn beam(&mut self, a: End, b: End, clipped: bool) -> Result<()> {
        self.shape.clear();
        if a.cap == 3 {
            self.shape
                .vertices
                .extend(self.sphere.vertices.iter().map(|v| Corner {
                    point: a.center + v.point * a.radius,
                    normal: v.normal,
                    color: a.color,
                }));
            self.shape.faces.extend_from_slice(&self.sphere.faces);
            return Ok(());
        }
        let delta = b.center - a.center;
        let axis = delta.try_normalize().ok_or(Error::Input)?;
        let u = axis.any_orthonormal_vector();
        let slope = Vec2::new(delta.length(), a.radius - b.radius).normalize();
        let lower = self.ring(axis, u, &a, Vec2::X, slope);
        let upper = self.ring(axis, u, &b, Vec2::X, slope);
        self.join(lower, upper);
        if clipped || a.cap != 2 {
            self.cap(-axis, u, &a);
        }
        if clipped || b.cap != 2 {
            self.cap(axis, u, &b);
        }
        Ok(())
    }
}

pub(crate) fn generate(
    surface: &mut super::Surface<'_>,
    primitives: &[[u32; 12]],
    clipping: &[[f32; 3]],
    sides: u32,
    mode: u32,
) -> Result<()> {
    if !(4..=128).contains(&sides) || !sides.is_multiple_of(4) {
        return Err(Error::Input);
    }
    let clip = Clip::parse(bytemuck::cast_slice(clipping), mode)?;
    let mut mesh = Revolve::new(sides as usize);
    for words in primitives {
        mesh.beam(
            End::parse(&words[..6])?,
            End::parse(&words[6..])?,
            mode != 0,
        )?;
        clip.emit(&mesh.shape, surface)?;
    }
    Ok(())
}
