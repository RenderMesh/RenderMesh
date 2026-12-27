use crate::schema::{Error, Result, read, write};

use super::{Corner, Layout, Part};

type Weights = [u32; 4];
type Anchor = [u32; 8];

const JOINT: u32 = 65535;
const SPHERICAL: u32 = 0xffff0000;
const DUAL: u32 = 1 << 31;

struct Modes<'a> {
    entries: &'a [i32],
    centers: &'a [[u32; 6]],
}

impl<'a> Modes<'a> {
    fn parse(data: &'a [u8], vertices: usize) -> Result<Self> {
        if data.is_empty() {
            return Ok(Self {
                entries: &[],
                centers: &[],
            });
        }
        let &[count, ref rest @ ..] = read::<i32>(data)? else {
            return Err(Error::Layout);
        };
        if count as usize != vertices {
            return Err(Error::Layout);
        }
        let (entries, centers) = rest.split_at_checked(vertices).ok_or(Error::Layout)?;
        let centers = bytemuck::try_cast_slice(centers).map_err(|_| Error::Layout)?;
        Ok(Self { entries, centers })
    }

    fn record(&self, mode: i32, weights: Weights) -> Result<Anchor> {
        let offset = mode as usize - 1;
        if !offset.is_multiple_of(6) {
            return Err(Error::Input);
        }
        let &[x, y, z, u, v, w] = self.centers.get(offset / 6).ok_or(Error::Input)?;
        Ok([weights[0], weights[1], x, y, z, u, v, w])
    }
}

fn rigid_index(weight: u32) -> u32 {
    if weight >> 16 == 0 {
        0
    } else {
        (weight & JOINT) + 1
    }
}

fn stride(weights: &[Weights], extended: bool) -> usize {
    let mut single = !extended;
    let mut largest = 0;
    let mut pair = !extended;
    for &[a, b, c, d] in weights {
        if c | d != 0 {
            return 16;
        }
        single &= b == 0;
        largest = largest.max(a & JOINT).max(b & JOINT);
        pair &= (a >> 16) + (b >> 16) == JOINT;
    }
    if single && largest < 255 {
        1
    } else if single && largest < JOINT {
        2
    } else if pair && largest <= 255 {
        4
    } else {
        8
    }
}

fn compact_pair(a: u32, b: u32) -> Result<u32> {
    if (a | b) & 0xff00 != 0 || (a >> 16) + (b >> 16) != JOINT {
        return Err(Error::Input);
    }
    Ok(a | ((b & 255) << 8))
}

pub fn plan(data: &[u8], modes: &[u8], additional: &[u8], layout: &mut [u8]) -> Result<usize> {
    let weights = read::<Weights>(data)?;
    let count = weights.len();
    let [anchors, threshold] = write::<u64>(layout)? else {
        return Err(Error::Layout);
    };
    if count == 0 || count > i32::MAX as usize / 16 || !additional.len().is_multiple_of(4) {
        return Err(Error::Layout);
    }
    let modes = Modes::parse(modes, count)?;
    let records = if modes.centers.is_empty() {
        0
    } else {
        modes.entries.iter().filter(|&&v| v > 0).count()
    };
    *anchors = u64::try_from(records * size_of::<Anchor>()).map_err(|_| Error::Capacity)?;
    let extra = (additional.len() / 4).saturating_sub(count * 2);
    *threshold = if extra < count * 12 {
        i64::MAX as u64
    } else {
        (count * 384).max(2_400_000).div_ceil(extra).max(8) as u64
    };
    Ok(if additional.is_empty() {
        stride(weights, !modes.entries.is_empty())
    } else {
        16
    })
}

pub fn pack(data: &[u8], modes: &[u8], anchors: &mut [u8], out: &mut [u8]) -> Result<usize> {
    let weights = read::<Weights>(data)?;
    if weights.is_empty() || !out.len().is_multiple_of(weights.len()) {
        return Err(Error::Layout);
    }
    let stride = out.len() / weights.len();
    let modes = Modes::parse(modes, weights.len())?;
    let records = write::<Anchor>(anchors)?;
    if modes.entries.is_empty() {
        match stride {
            1 => {
                for (&[a, b, c, d], slot) in weights.iter().zip(out) {
                    if b | c | d != 0 {
                        return Err(Error::Input);
                    }
                    *slot = u8::try_from(rigid_index(a)).map_err(|_| Error::Input)?;
                }
            }
            2 => {
                for (&[a, b, c, d], slot) in weights.iter().zip(write::<u16>(out)?) {
                    if b | c | d != 0 {
                        return Err(Error::Input);
                    }
                    *slot = u16::try_from(rigid_index(a)).map_err(|_| Error::Input)?;
                }
            }
            4 => {
                for (&[a, b, c, d], slot) in weights.iter().zip(write::<u32>(out)?) {
                    if c | d != 0 {
                        return Err(Error::Input);
                    }
                    *slot = compact_pair(a, b)?;
                }
            }
            8 => {
                for (&[a, b, c, d], slot) in weights.iter().zip(write::<[u32; 2]>(out)?) {
                    if c | d != 0 {
                        return Err(Error::Input);
                    }
                    *slot = [a, b];
                }
            }
            16 => out.copy_from_slice(data),
            _ => return Err(Error::Layout),
        }
        return Ok(0);
    }
    if !matches!(stride, 8 | 16) {
        return Err(Error::Layout);
    }
    let mut stored = 0;
    let slots = write::<u32>(out)?.chunks_exact_mut(stride / 4);
    for ((&weight, &mode), slot) in weights.iter().zip(modes.entries).zip(slots) {
        if stride == 8 && weight[2] | weight[3] != 0 {
            return Err(Error::Input);
        }
        slot.copy_from_slice(&weight[..slot.len()]);
        match mode {
            -1 => slot[0] ^= DUAL,
            0 => {}
            1.. => {
                let record = modes.record(mode, weight)?;
                if stored == 0 || records[stored - 1] != record {
                    *records.get_mut(stored).ok_or(Error::Capacity)? = record;
                    stored += 1;
                }
                let index = (stored - 1) as u32;
                slot[0] = SPHERICAL | index;
                slot[1] = SPHERICAL | (index >> 16);
            }
            _ => return Err(Error::Input),
        }
    }
    Ok(stored * size_of::<Anchor>())
}

pub fn entity_weights(
    data: &[u8],
    layout: &[u8],
    settings: &[u8],
    output: &mut [u8],
) -> Result<usize> {
    let weights = read::<Weights>(data)?;
    let (width, joints, rigid) = match *read::<u32>(settings)? {
        [width, joints] | [width, joints, 0] => (width, joints, false),
        [width, joints, 1] => (width, joints, true),
        _ => return Err(Error::Layout),
    };
    if joints == 0 || joints > 65536 || width < joints * 3 + 4 || !width.is_multiple_of(2) {
        return Err(Error::Input);
    }
    let (header, layout) = layout
        .split_at_checked(size_of::<Layout>())
        .ok_or(Error::Layout)?;
    let parts = read::<Layout>(header)?[0].parts as usize;
    let corners = read::<Corner>(
        layout
            .get(parts * size_of::<Part>()..)
            .ok_or(Error::Layout)?,
    )?;
    if rigid {
        let indices = write::<f32>(output)?;
        let stride = width as usize * 4;
        let height = corners.len().div_ceil(stride);
        if indices.len() != height * stride {
            return Err(Error::Layout);
        }
        for (source, row) in corners
            .chunks(stride)
            .zip(indices.rchunks_exact_mut(stride))
        {
            for (corner, slot) in source.iter().zip(row) {
                let &[a, b, c, d] = weights.get(corner.vertex() as usize).ok_or(Error::Input)?;
                let joint = rigid_index(a);
                if b | c | d != 0 || joint > joints {
                    return Err(Error::Input);
                }
                *slot = if joint == 0 {
                    0.0
                } else {
                    (1 + 3 * joint) as f32
                };
            }
        }
        return Ok(height);
    }
    let pairs = write::<[[f32; 4]; 2]>(output)?;
    let per_row = width as usize / 2;
    let height = corners.len().div_ceil(per_row);
    if pairs.len() != height * per_row {
        return Err(Error::Layout);
    }
    for (source, row) in corners
        .chunks(per_row)
        .zip(pairs.rchunks_exact_mut(per_row))
    {
        for (corner, pair) in source.iter().zip(row) {
            let influences = weights.get(corner.vertex() as usize).ok_or(Error::Input)?;
            let total: u32 = influences.iter().map(|w| w >> 16).sum();
            *pair = [[0.0; 4]; 2];
            if total == 0 {
                continue;
            }
            let mut slot = 0;
            for &influence in influences {
                let weight = influence >> 16;
                if weight == 0 {
                    continue;
                }
                let joint = influence & JOINT;
                if joint >= joints {
                    return Err(Error::Input);
                }
                pair[0][slot] = (4 + 3 * joint) as f32;
                pair[1][slot] = weight as f32 / total as f32;
                slot += 1;
            }
        }
    }
    Ok(height)
}

pub fn entity_faces(
    data: &[u8],
    layout: &[u8],
    settings: &[u8],
    output: &mut [u8],
) -> Result<usize> {
    let vertices = read::<crate::schema::Vertex>(data)?;
    let &[width] = read::<u32>(settings)? else {
        return Err(Error::Layout);
    };
    if width == 0 || !width.is_multiple_of(2) {
        return Err(Error::Input);
    }
    let (header, layout) = layout
        .split_at_checked(size_of::<Layout>())
        .ok_or(Error::Layout)?;
    let header = &read::<Layout>(header)?[0];
    let (parts, corners) = layout
        .split_at_checked(header.parts as usize * size_of::<Part>())
        .ok_or(Error::Layout)?;
    let parts = read::<Part>(parts)?;
    let corners = read::<Corner>(corners)?;
    let pairs = write::<[[f32; 4]; 2]>(output)?;
    let per_row = width as usize / 2;
    let height = corners.len().div_ceil(per_row);
    if pairs.len() != height * per_row {
        return Err(Error::Layout);
    }
    let flat = header.flags & Layout::NORMALS == 0;
    let mut start = 0;
    for part in parts {
        let end = part.end as usize;
        let section = corners.get(start..end).ok_or(Error::Input)?;
        if flat && !section.len().is_multiple_of(3) {
            return Err(Error::Input);
        }
        for (offset, corner) in section.iter().enumerate() {
            let id = start + offset;
            let v = vertices.get(corner.vertex() as usize).ok_or(Error::Input)?;
            let uv = part.uv(v);
            let index = if flat {
                offset % 3 + 1
            } else {
                corner.triangle_position() as usize
            };
            if index != 0 && (offset + 1 < index || offset + 4 - index > section.len()) {
                return Err(Error::Input);
            }
            let [x, y, z] = v.position;
            let row = height - 1 - id / per_row;
            pairs[row * per_row + id % per_row] = [
                [x, y, z, index as f32],
                [uv.x, uv.y, u32::from(flat) as f32, 0.0],
            ];
        }
        start = end;
    }
    if start != corners.len() {
        return Err(Error::Input);
    }
    Ok(height)
}
