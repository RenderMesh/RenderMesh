use glam::{Mat4, Vec3};

pub use crate::animation::pivot::{point, rotate, sin_cos, translate};

pub fn zyx(m: Mat4, rotation: Vec3) -> Mat4 {
    let r = rotation * (std::f32::consts::PI / 180.);
    rotate(rotate(rotate(m, 2, r.z), 1, r.y), 0, r.x)
}

pub fn xyz(m: Mat4, rotation: Vec3) -> Mat4 {
    let r = rotation * (std::f32::consts::PI / 180.);
    rotate(rotate(rotate(m, 0, r.x), 1, r.y), 2, r.z)
}

pub fn around(m: Mat4, origin: Vec3, rotation: Vec3) -> Mat4 {
    translate(zyx(translate(m, origin), rotation), -origin)
}

pub fn pivot(m: Mat4, origin: Vec3) -> Mat4 {
    let mut local = translate(m, origin);
    local.x_axis *= 16.;
    local.y_axis *= 16.;
    local.z_axis *= 16.;
    local
}
