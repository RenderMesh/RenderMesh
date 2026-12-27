use bytemuck::{Pod, Zeroable};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum Error {
    #[error("malformed input")]
    Input,
    #[error("invalid buffer layout")]
    Layout,
    #[error("insufficient output capacity")]
    Capacity,
    #[error("operation not available for this input")]
    Unsupported,
}

pub type Result<T> = std::result::Result<T, Error>;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Bone {
    pub rest: [f32; 16],
    pub inverse: [f32; 16],
    pub binding: [f32; 16],
    pub index: u32,
    pub parent: i32,
    pub bound: u32,
    pub reserved: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Vertex {
    pub position: [f32; 3],
    pub uv: [f32; 2],
    pub color: u32,
    pub normal: [i8; 4],
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Part {
    pub first: u32,
    pub count: u32,
    pub opaque: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct MorphDelta {
    pub index: u32,
    pub position: [f32; 3],
}

pub type Directions = [u16; 8];

pub fn pack_directions(values: [f32; 8]) -> Result<Directions> {
    if !values.iter().all(|x| x.abs() <= 65504.0) {
        return Err(Error::Input);
    }
    Ok(values.map(|x| half::f16::from_f32(x).to_bits()))
}

pub fn unpack_directions(values: Directions) -> [f32; 8] {
    values.map(|x| half::f16::from_bits(x).to_f32())
}

pub fn read<T: Pod>(bytes: &[u8]) -> Result<&[T]> {
    if bytes.is_empty() {
        return Ok(&[]);
    }
    bytemuck::try_cast_slice(bytes).map_err(|_| Error::Layout)
}

pub fn write<T: Pod>(bytes: &mut [u8]) -> Result<&mut [T]> {
    if bytes.is_empty() {
        return Ok(&mut []);
    }
    bytemuck::try_cast_slice_mut(bytes).map_err(|_| Error::Layout)
}

pub fn validate_parts(parts: &[Part], count: usize) -> Result<()> {
    let mut cursor = 0;
    for part in parts {
        if part.first as usize != cursor || !part.count.is_multiple_of(3) || part.opaque > 1 {
            return Err(Error::Input);
        }
        cursor = cursor
            .checked_add(part.count as usize)
            .ok_or(Error::Input)?;
    }
    if cursor != count {
        return Err(Error::Input);
    }
    Ok(())
}

const _: () = assert!(size_of::<Vertex>() == 28);
const _: () = assert!(size_of::<Part>() == 12);
const _: () = assert!(size_of::<MorphDelta>() == 16);
