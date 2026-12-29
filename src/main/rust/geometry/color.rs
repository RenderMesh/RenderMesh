use crate::geometry::{Corner, Layout, Part};
use crate::schema::{Error, Result, Vertex, read, write};
use bytemuck::{Pod, Zeroable};
use std::sync::LazyLock;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Paint {
    tint: u32,
    light: u32,
    overlay: u32,
    full_bright: u32,
    template: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Entity {
    position: [f32; 3],
    color: u32,
    uv: [f32; 2],
    overlay: u32,
    light: u32,
    normal: u32,
    metadata: [u32; 2],
    mid_uv: [f32; 2],
    tangent: u32,
}

static SRGB: LazyLock<[u8; 256]> = LazyLock::new(|| {
    std::array::from_fn(|i| {
        let channel = i as f64 / 255.0;
        let value = if channel <= 0.0031308 {
            12.92 * channel
        } else {
            1.055 * channel.powf(1.0 / 2.4) - 0.055
        };
        (value * 255.0).round() as u8
    })
});

static THRESHOLDS: LazyLock<[f32; 255]> = LazyLock::new(|| {
    std::array::from_fn(|i| {
        let code = (i as f64 + 0.5) / 255.0;
        if code <= 0.04045 {
            (code / 12.92) as f32
        } else {
            ((code + 0.055) / 1.055).powf(2.4) as f32
        }
    })
});

fn modulate(part: &Part, raw: u32) -> u32 {
    if raw == u32::MAX {
        return part.color;
    }
    let mut rgba = raw.to_le_bytes();
    for (value, factor) in rgba.iter_mut().zip(part.factor) {
        let linear = factor * (f32::from(*value) / 255.0);
        *value = THRESHOLDS.partition_point(|&threshold| threshold <= linear) as u8;
    }
    rgba[3] = (((part.color >> 24) * u32::from(rgba[3]) + 127) / 255) as u8;
    u32::from_le_bytes(rgba)
}

fn multiply(a: u32, b: u32) -> u32 {
    if a == u32::MAX {
        return b;
    }
    if b == u32::MAX {
        return a;
    }
    let channel = |n: u32| ((((a >> n) & 255) * ((b >> n) & 255) + 127) / 255) << n;
    channel(0) | channel(8) | channel(16) | channel(24)
}

fn encode(color: u32) -> u32 {
    let [r, g, b, a] = color.to_le_bytes();
    let lookup = &*SRGB;
    u32::from_le_bytes([
        lookup[r as usize],
        lookup[g as usize],
        lookup[b as usize],
        a,
    ])
}

pub fn pack(source: &[u8], data: &[u8], settings: &[u8], output: &mut [u8]) -> Result<usize> {
    let vertices = read::<Vertex>(source)?;
    let [paint] = read::<Paint>(settings)? else {
        return Err(Error::Layout);
    };
    let (header, data) = data
        .split_at_checked(size_of::<Layout>())
        .ok_or(Error::Layout)?;
    let [layout] = read::<Layout>(header)? else {
        return Err(Error::Layout);
    };
    let (parts, corners) = data
        .split_at_checked(layout.parts as usize * size_of::<Part>())
        .ok_or(Error::Layout)?;
    let parts = read::<Part>(parts)?;
    let corners = read::<Corner>(corners)?;
    let (buffer, mapping) = output
        .split_at_mut_checked(corners.len() * size_of::<Entity>())
        .ok_or(Error::Capacity)?;
    let template = paint.template != 0;
    let entries = write::<Entity>(buffer)?;
    let attributes = paint.template == 2;
    if template {
        let mapping = write::<u32>(mapping)?;
        let (indices, transforms) = mapping
            .split_at_mut_checked(corners.len())
            .ok_or(Error::Layout)?;
        if attributes {
            if transforms.len() != parts.len() * 7 || parts.len() > 1 << 27 {
                return Err(Error::Layout);
            }
            for (matrix, part) in transforms.as_chunks_mut::<7>().0.iter_mut().zip(parts) {
                for (out, value) in matrix[..4].iter_mut().zip(part.transform) {
                    *out = value.to_bits();
                }
                for (out, value) in matrix[4..].iter_mut().zip(part.factor) {
                    *out = value.to_bits();
                }
            }
        } else if !transforms.is_empty() {
            return Err(Error::Layout);
        }
        for (i, c) in indices.iter_mut().zip(corners) {
            *i = c.vertex();
        }
    } else if !mapping.is_empty() {
        return Err(Error::Layout);
    }
    let mut start = 0;
    for (id, part) in parts.iter().enumerate() {
        let material = if attributes {
            ((id as u32) << 5) | ((part.flags & (Part::LINEAR_FACTOR | Part::OPAQUE)) >> 1)
        } else {
            0
        };
        let end = part.end as usize;
        if end < start || end > corners.len() {
            return Err(Error::Input);
        }
        let linear = part.flags & Part::LINEAR != 0;
        let factor = part.flags & Part::LINEAR_FACTOR != 0;
        let opaque = part.flags & Part::OPAQUE != 0;
        let tint = multiply(part.color, paint.tint);
        let light = if part.flags & Part::UNLIT != 0 {
            paint.full_bright
        } else if template {
            0
        } else {
            paint.light
        };
        for (c, vertex) in corners[start..end].iter().zip(&mut entries[start..end]) {
            let v = vertices.get(c.vertex() as usize).ok_or(Error::Input)?;
            let mut raw = if layout.flags & Layout::COLORS != 0 {
                v.color
            } else {
                u32::MAX
            };
            if opaque && !attributes {
                raw |= 0xff00_0000;
            }
            let base = if factor && !attributes {
                let color = modulate(part, raw);
                raw = u32::MAX;
                color
            } else {
                part.color
            };
            let (color, metadata) = if template {
                (
                    base,
                    [
                        raw,
                        u32::from(linear) | (c.triangle_position() << 1) | material,
                    ],
                )
            } else {
                let color = if factor {
                    multiply(base, paint.tint)
                } else {
                    multiply(tint, raw)
                };
                (
                    if linear { encode(color) } else { color },
                    [0, part.flags & 0xffff_0000],
                )
            };
            let uv = part.uv(v);
            *vertex = Entity {
                position: v.position,
                color,
                uv: uv.to_array(),
                overlay: paint.overlay,
                light,
                normal: c.normal,
                metadata,
                mid_uv: (uv + 0.5).to_array(),
                tangent: c.tangent,
            };
        }
        start = end;
    }
    if start != corners.len() {
        return Err(Error::Layout);
    }
    Ok(output.len())
}

const _: () = assert!(size_of::<Entity>() == 56);
const _: () = assert!(size_of::<Paint>() == 20);
