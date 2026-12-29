use crate::formats::scene::Label;
use bytemuck::{Pod, Zeroable};

pub const UNLIT: u32 = 1;
pub const PACKED: u32 = 2;
pub const TOON: u32 = 4;
pub const SINGLE_SIDED: u32 = 8;

pub mod layers {
    pub const COAT: u32 = 1;
    pub const ANISOTROPY: u32 = 1 << 1;
    pub const SHEEN: u32 = 1 << 2;
    pub const FILM: u32 = 1 << 3;
    pub const DIFFUSE: u32 = 1 << 4;
    pub const TRANSMISSION: u32 = 1 << 5;
    pub const VOLUME: u32 = 1 << 6;
    pub const RETRO: u32 = 1 << 7;
    pub const SCATTER: u32 = 1 << 8;
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Toon {
    pub specular: [f32; 3],
    pub shininess: f32,
    pub ambient: [f32; 3],
    pub ramp: u32,
    pub sphere: u32,
    pub mode: u32,
}

const _: () = assert!(size_of::<Toon>() == 40);

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
pub struct Material {
    pub color: u32,
    pub alpha: u32,
    pub name: Label,
    pub texture: u32,
    pub flags: u32,
    pub surface: u32,
    pub cutoff: f32,
}

impl Material {
    pub fn tint(color: u32, blend: bool) -> Self {
        Self {
            color,
            alpha: if blend { 2 } else { 0 },
            cutoff: 0.5,
            ..Self::zeroed()
        }
    }
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
pub struct Texture {
    pub path: Label,
    pub external: u32,
    pub sampler: u32,
    pub uv: u32,
    pub transform: [f32; 5],
    pub bytes: Label,
}

impl Texture {
    pub fn direct(path: Label) -> Self {
        Self {
            path,
            transform: [0.0, 0.0, 1.0, 1.0, 0.0],
            ..Self::zeroed()
        }
    }
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
pub struct Surface {
    pub metallic: f32,
    pub roughness: f32,
    pub normal_scale: f32,
    pub emission: [f32; 3],
    pub ior: f32,
    pub specular: [f32; 3],
    pub coat: f32,
    pub coat_roughness: f32,
    pub normal_map: u32,
    pub metallic_map: u32,
    pub roughness_map: u32,
    pub specular_map: u32,
    pub emission_map: u32,
}

const _: () = assert!(size_of::<Material>() == 32);
const _: () = assert!(size_of::<Texture>() == 48);
const _: () = assert!(size_of::<Surface>() == 68);
