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
            if transforms.len() != parts.len() * 4 || parts.len() > 1 << 29 {
                return Err(Error::Layout);
            }
            for (matrix, part) in transforms.as_chunks_mut::<4>().0.iter_mut().zip(parts) {
                for (out, value) in matrix.iter_mut().zip(part.transform) {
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
        let material = if attributes { (id as u32) << 3 } else { 0 };
        let end = part.end as usize;
        if end < start || end > corners.len() {
            return Err(Error::Input);
        }
        let linear = part.flags & Part::LINEAR != 0;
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
            let raw = if layout.flags & Layout::COLORS != 0 {
                v.color
            } else {
                u32::MAX
            };
            let (color, metadata) = if template {
                (
                    part.color,
                    [
                        raw,
                        u32::from(linear) | (c.triangle_position() << 1) | material,
                    ],
                )
            } else {
                let color = multiply(tint, raw);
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
