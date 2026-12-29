mod basis;
mod color;
pub mod detail;
pub mod skin;

use crate::schema::{Error, Result, Vertex, read, write};
use basis::Basis;
use bytemuck::{Pod, Zeroable};
use glam::Vec2;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Layout {
    parts: u32,
    flags: u32,
}

impl Layout {
    const NORMALS: u32 = 1;
    const COLORS: u32 = 2;
    const TANGENTS: u32 = 4;
    const SURFACE: u32 = 8;
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Part {
    indices: u32,
    color: u32,
    flags: u32,
    end: u32,
    transform: [f32; 6],
    factor: [f32; 3],
}

impl Part {
    const SPLIT: u32 = 1;
    const REBUILD: u32 = 2;
    const LINEAR: u32 = 4;
    const UNLIT: u32 = 8;
    const LINEAR_FACTOR: u32 = 16;
    const OPAQUE: u32 = 32;

    fn uv(&self, v: &Vertex) -> Vec2 {
        let [x, y, z, w, s, t] = self.transform;
        let [u, v] = v.uv;
        Vec2::new(x * u + y * v + s, z * u + w * v + t)
    }
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Corner {
    source: u32,
    normal: u32,
    tangent: u32,
}

impl Corner {
    const INDEX_BITS: u32 = 30;

    fn vertex(self) -> u32 {
        self.source & ((1 << Self::INDEX_BITS) - 1)
    }

    fn triangle_position(self) -> u32 {
        self.source >> Self::INDEX_BITS
    }
}

struct Builder<'a> {
    vertices: &'a [Vertex],
    tangents: &'a [u32],
    surface: &'a [u32],
    lookup: &'a mut [u32],
    corners: &'a mut [Corner],
    normals: bool,
    generated: bool,
    count: usize,
}

impl Builder<'_> {
    fn append<I: Copy + Into<u32>>(
        &mut self,
        part: &mut Part,
        input: &[I],
        indices: &mut [u32],
    ) -> Result<()> {
        let first = self.count;
        let split = part.flags & Part::SPLIT != 0;
        let authored = part.flags & Part::REBUILD == 0 && !self.tangents.is_empty();
        let (triangles, _) = input.as_chunks::<3>();
        let (target, _) = indices.as_chunks_mut::<3>();
        for (tri, out) in triangles.iter().zip(target) {
            let ids = tri.map(|id| id.into() as usize);
            if ids.iter().any(|&id| id >= self.vertices.len()) {
                return Err(Error::Input);
            }
            let src = ids.map(|id| &self.vertices[id]);
            let tangents = if authored {
                ids.map(|i| self.tangents[i])
            } else {
                [0; 3]
            };
            let missing = tangents.contains(&0);
            let mapped = !self.surface.is_empty() && ids.iter().any(|&i| self.surface[i] != 0);
            let rebuild = split && self.normals && (missing || mapped);
            self.generated |= rebuild;
            let basis = if !self.normals || missing || src.iter().any(|v| v.normal == [0; 4]) {
                Some(Basis::new(src, src.map(|v| part.uv(v))))
            } else {
                None
            };
            for j in 0..3 {
                let id = ids[j];
                let tangent = tangents[j];
                if !split || (self.normals && !rebuild) {
                    let cached = self.lookup[id] as usize;
                    if cached > first {
                        out[j] = (cached - 1) as u32;
                        continue;
                    }
                    self.lookup[id] = self.count as u32 + 1;
                }
                let normal = match bytemuck::cast(src[j].normal) {
                    0 => basis.as_ref().ok_or(Error::Input)?.normal,
                    value => value,
                };
                let tangent = if tangent == 0 {
                    basis.as_ref().ok_or(Error::Input)?.tangent(normal)
                } else {
                    (tangent & 0x00ff_ffff) | (0u32.wrapping_sub(tangent & 0xff00_0000))
                };
                let corner = self.corners.get_mut(self.count).ok_or(Error::Capacity)?;
                let position = if rebuild && (tangent == 0 || mapped) {
                    j as u32 + 1
                } else {
                    0
                };
                *corner = Corner {
                    source: id as u32 | (position << Corner::INDEX_BITS),
                    normal,
                    tangent,
                };
                out[j] = self.count as u32;
                self.count += 1;
            }
        }
        part.end = self.count as u32;
        Ok(())
    }

    fn assemble<I: Copy + Into<u32>>(
        &mut self,
        parts: &mut [Part],
        input: &[I],
        indices: &mut [u32],
    ) -> Result<()> {
        if indices.len() != input.len() || indices.len() >= u32::MAX as usize {
            return Err(Error::Layout);
        }
        self.lookup.fill(0);
        let mut start = 0;
        for part in parts {
            let end = start + part.indices as usize;
            if end > input.len() || !part.indices.is_multiple_of(3) {
                return Err(Error::Input);
            }
            self.append(part, &input[start..end], &mut indices[start..end])?;
            start = end;
        }
        if start != input.len() || self.count == 0 {
            return Err(Error::Input);
        }
        if self.count <= 65536 {
            let words: &mut [u16] = bytemuck::cast_slice_mut(indices);
            for i in 0..input.len() {
                words[i] = words[i * 2];
            }
        }
        Ok(())
    }
}

pub fn build(source: &[u8], input: &[u8], data: &mut [u8], workspace: &mut [u8]) -> Result<usize> {
    let vertices = read::<Vertex>(source)?;
    if vertices.len() > 1 << Corner::INDEX_BITS {
        return Err(Error::Input);
    }
    let (header, data) = data
        .split_at_mut_checked(size_of::<Layout>())
        .ok_or(Error::Layout)?;
    let [layout] = read::<Layout>(header)? else {
        return Err(Error::Layout);
    };
    let (parts, corners) = data
        .split_at_mut_checked(layout.parts as usize * size_of::<Part>())
        .ok_or(Error::Layout)?;
    let parts = write::<Part>(parts)?;
    let scratch = write::<u32>(workspace)?;
    let length = if layout.flags & Layout::TANGENTS == 0 {
        0
    } else {
        vertices.len()
    };
    let (tangents, scratch) = scratch.split_at_mut_checked(length).ok_or(Error::Layout)?;
    let mapped = if layout.flags & Layout::SURFACE == 0 {
        0
    } else {
        vertices.len()
    };
    let (surface, scratch) = scratch.split_at_mut_checked(mapped).ok_or(Error::Layout)?;
    let (lookup, indices) = scratch
        .split_at_mut_checked(vertices.len())
        .ok_or(Error::Layout)?;
    let mut builder = Builder {
        vertices,
        tangents,
        surface,
        lookup,
        corners: write::<Corner>(corners)?,
        normals: layout.flags & Layout::NORMALS != 0,
        generated: false,
        count: 0,
    };
    if vertices.len() <= 65536 {
        builder.assemble(parts, read::<u16>(input)?, indices)?;
    } else {
        builder.assemble(parts, read::<u32>(input)?, indices)?;
    }
    Ok(builder.count | (usize::from(builder.generated) << 32))
}

pub use color::pack;

const _: () = assert!(size_of::<Layout>() == 8);
const _: () = assert!(size_of::<Part>() == 52);
const _: () = assert!(size_of::<Corner>() == 12);

pub fn ordered_rows(
    layout: &[u8],
    ordered: &[u8],
    params: &[u8],
    output: &mut [u8],
) -> Result<usize> {
    let &[width] = read::<u32>(params)? else {
        return Err(Error::Layout);
    };
    let (header, body) = layout
        .split_at_checked(size_of::<Layout>())
        .ok_or(Error::Layout)?;
    let n = read::<Layout>(header)?[0].parts as usize;
    if n != ordered.len() || width == 0 {
        return Err(Error::Input);
    }
    let (parts, vertices) = body
        .split_at_checked(n * size_of::<Part>())
        .ok_or(Error::Layout)?;
    let count = read::<Corner>(vertices)?.len();
    let rows = write::<[u32; 2]>(output)?;
    let mut cursor = 0_usize;
    let mut start = 0;
    for (part, &flag) in read::<Part>(parts)?.iter().zip(ordered) {
        let end = part.end;
        if end < start || end as usize > count || flag > 1 {
            return Err(Error::Input);
        }
        if flag != 0 && end > start {
            let lo = start / width;
            let hi = end.div_ceil(width);
            if cursor > 0 && lo <= rows[cursor - 1][1] {
                rows[cursor - 1][1] = hi;
            } else {
                *rows.get_mut(cursor).ok_or(Error::Capacity)? = [lo, hi];
                cursor += 1;
            }
        }
        start = end;
    }
    if start as usize != count {
        return Err(Error::Input);
    }
    Ok(cursor)
}
