pub mod body;
pub mod cloth;
pub mod field;
pub mod motion;
pub mod rigid;
mod terrain;
mod volume;

use glam::DVec3;

fn dot(a: DVec3, b: DVec3) -> f64 {
    a.x * b.x + (a.y * b.y + a.z * b.z)
}

fn squared(v: DVec3) -> f64 {
    dot(v, v)
}
