use crate::schema::Vertex;
use glam::{Vec2, Vec3};

fn dot(a: Vec3, b: Vec3) -> f32 {
    a.x * b.x + (a.y * b.y + a.z * b.z)
}

fn unit(v: Vec3, fallback: Vec3) -> Vec3 {
    let d = dot(v, v);
    if d < 1e-20 || !d.is_finite() {
        fallback
    } else {
        v * d.sqrt().recip()
    }
}

fn pack(v: Vec3) -> u32 {
    let byte = |x: f32| ((x.clamp(-1.0, 1.0) * 127.0 + 0.5).floor() as i32 as u32) & 255;
    byte(v.x) | (byte(v.y) << 8) | (byte(v.z) << 16)
}

pub(super) struct Basis {
    pub normal: u32,
    du: Vec3,
    dv: Vec3,
}

impl Basis {
    pub fn new(vertices: [&Vertex; 3], uv: [Vec2; 3]) -> Self {
        let [a, b, c] = vertices.map(|v| Vec3::from_array(v.position));
        let (u, v) = (b - a, c - a);
        let (s, t) = (uv[1] - uv[0], uv[2] - uv[0]);
        let sign = if s.x * t.y < t.x * s.y { -1.0 } else { 1.0 };
        Self {
            normal: pack(unit(u.cross(v), Vec3::Y)),
            du: (u * t.y - v * s.y) * sign,
            dv: (v * s.x - u * t.x) * sign,
        }
    }

    pub fn tangent(&self, normal: u32) -> u32 {
        let [x, y, z, _] = normal.to_le_bytes().map(|b| f32::from(b as i8));
        let n = unit(Vec3::new(x, y, z), Vec3::Y);
        let mut t = self.du - n * dot(self.du, n);
        if dot(t, t) < 1e-20 {
            let axis = if n.y.abs() < 0.99 { Vec3::Y } else { Vec3::X };
            t = axis.cross(n);
        }
        let direction = unit(t, Vec3::X);
        let sign = if dot(direction.cross(n), self.dv) < 0.0 {
            -127_i32
        } else {
            127
        };
        pack(direction) | ((sign as u32) << 24)
    }
}
