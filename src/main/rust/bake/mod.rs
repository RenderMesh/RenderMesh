pub mod meshlets;
pub mod morphs;

use crate::schema::{Error, Part, Result, Vertex, read, validate_parts, write};

pub fn sequence(_: &[u8], _: &[u8], header: &[u8], bytes: &mut [u8]) -> Result<usize> {
    let [first, width] = *read::<u32>(header)? else {
        return Err(Error::Layout);
    };
    match width {
        2 if first as usize + bytes.len() / 2 <= 65536 => {
            for (index, slot) in write::<u16>(bytes)?.iter_mut().enumerate() {
                *slot = (first + index as u32) as u16;
            }
        }
        4 if first as usize + bytes.len() / 4 <= u32::MAX as usize + 1 => {
            for (index, slot) in write::<u32>(bytes)?.iter_mut().enumerate() {
                *slot = first + index as u32;
            }
        }
        _ => return Err(Error::Input),
    }
    Ok(bytes.len())
}

pub fn narrow(input: &[u8], _: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let src = read::<u32>(input)?;
    let dst = write::<u16>(output)?;
    if src.len() != dst.len() {
        return Err(Error::Capacity);
    }
    if src.iter().any(|&i| i > u16::MAX as u32) {
        return Err(Error::Input);
    }
    for (d, &s) in dst.iter_mut().zip(src) {
        *d = s as u16;
    }
    Ok(output.len())
}

pub fn compact(vertices: &[u8], order: &[u8], _: &[u8], bytes: &mut [u8]) -> Result<usize> {
    let vertices: &[Vertex] = read(vertices)?;
    let out: &mut [[u32; 4]] = write(bytes)?;
    if vertices.len() != out.len() {
        return Err(Error::Capacity);
    }
    let convert = |v: &Vertex| {
        let [x, y, z] = v.position;
        [
            x.to_bits(),
            y.to_bits(),
            z.to_bits(),
            bytemuck::cast(v.normal),
        ]
    };
    let mut prefix = 0;
    if !order.is_empty() {
        for &index in read::<u32>(order)? {
            let first = index as usize;
            let input = vertices.get(first..first + 3).ok_or(Error::Input)?;
            let target = out.get_mut(prefix..prefix + 3).ok_or(Error::Capacity)?;
            for (dst, v) in target.iter_mut().zip(input) {
                *dst = convert(v);
            }
            prefix += 3;
        }
    }
    for (dst, v) in out[prefix..].iter_mut().zip(&vertices[prefix..]) {
        *dst = convert(v);
    }
    Ok(bytes.len())
}

pub fn index_buffer(input: &[u8], ranges: &[u8], header: &[u8], bytes: &mut [u8]) -> Result<usize> {
    let [vertex_count] = *read::<u32>(header)? else {
        return Err(Error::Layout);
    };
    let indices: &[u32] = read(input)?;
    let parts: &[Part] = read(ranges)?;
    validate_parts(parts, indices.len())?;
    if vertex_count == 0 || indices.iter().any(|&index| index >= vertex_count) {
        return Err(Error::Input);
    }
    if vertex_count <= 65536 {
        encode(indices, parts, vertex_count, write::<u16>(bytes)?, |v| {
            v as u16
        })?;
    } else {
        encode(indices, parts, vertex_count, write::<u32>(bytes)?, |v| v)?;
    }
    Ok(bytes.len())
}

fn encode<T: Copy + Into<u32>>(
    indices: &[u32],
    parts: &[Part],
    vertex_count: u32,
    output: &mut [T],
    pack: impl Fn(u32) -> T,
) -> Result<()> {
    if indices.len() != output.len() {
        return Err(Error::Capacity);
    }
    let mut recent = [None; 64];
    for part in parts {
        let start = part.first as usize;
        let end = start + part.count as usize;
        let source = &indices[start..end];
        let (past, dest) = output[..end].split_at_mut(start);
        if part.opaque == 0 || source.len() < 96 {
            for (target, &index) in dest.iter_mut().zip(source) {
                *target = pack(index);
            }
            continue;
        }
        let slot = source.len() % recent.len();
        if let Some(previous) = recent[slot].replace(part)
            && previous.count == part.count
        {
            let first = previous.first as usize;
            let range = first..first + source.len();
            let shift = i64::from(source[0]) - i64::from(indices[first]);
            if source
                .iter()
                .zip(&indices[range.clone()])
                .all(|(&a, &b)| i64::from(a) - i64::from(b) == shift)
            {
                for (dst, &old) in dest.iter_mut().zip(&past[range]) {
                    *dst = pack((i64::from(old.into()) + shift) as u32);
                }
                continue;
            }
        }
        let (order, base) = cache_order(source, vertex_count as usize);
        let indices = order.as_deref().unwrap_or(source);
        for (target, &index) in dest.iter_mut().zip(indices) {
            *target = pack(index + base);
        }
    }
    Ok(())
}

fn cache_order(source: &[u32], vertex_count: usize) -> (Option<Vec<u32>>, u32) {
    let budget = source.len().saturating_mul(4);
    if vertex_count <= budget {
        return (
            Some(meshopt::optimize_vertex_cache(source, vertex_count)),
            0,
        );
    }
    let (low, high) = source
        .iter()
        .fold((u32::MAX, 0), |(low, high), &i| (low.min(i), high.max(i)));
    let span = (high - low) as usize + 1;
    if span > budget {
        return (None, 0);
    }
    let mut relative: Vec<_> = source.iter().map(|&i| i - low).collect();
    meshopt::optimize_vertex_cache_in_place(&mut relative, span);
    (Some(relative), low)
}

#[cfg(test)]
mod tests {
    use super::*;
    use bytemuck::cast_slice;

    fn bake(n: u32, indices: &[u32], parts: &[Part]) -> Vec<u8> {
        let len = indices.len() * if n <= 65536 { 2 } else { 4 };
        let mut out = vec![0u32; len.div_ceil(4)];
        let bytes = &mut bytemuck::cast_slice_mut(&mut out)[..len];
        let written = index_buffer(
            cast_slice(indices),
            cast_slice(parts),
            cast_slice(&[n]),
            bytes,
        );
        assert_eq!(written.unwrap(), len);
        bytes.to_vec()
    }

    #[test]
    fn batched_ranges_match_individual_draws() {
        let mesh: Vec<u32> = (0..64)
            .map(|i| i * 17 % 64)
            .flat_map(|i| [i, i + 1, i + 2])
            .collect();
        for n in [600, 65536, 65537, u32::MAX] {
            let high: Vec<_> = mesh.iter().map(|i| n - 66 + i).collect();
            let mut different = mesh.clone();
            *different.last_mut().unwrap() = 19;
            let mut sparse = mesh.clone();
            *sparse.last_mut().unwrap() = n - 1;
            let mut indices = Vec::new();
            let mut parts = Vec::new();
            let mut expected = Vec::new();
            for (input, opaque) in [
                (&mesh[..], 0),
                (&high, 1),
                (&mesh[..3], 1),
                (&mesh, 1),
                (&high, 1),
                (&high, 0),
                (&different, 1),
                (&sparse, 1),
                (&sparse, 1),
            ] {
                let mut part = Part {
                    first: 0,
                    count: input.len() as u32,
                    opaque,
                };
                expected.extend(bake(n, input, &[part]));
                part.first = indices.len() as u32;
                parts.push(part);
                indices.extend_from_slice(input);
            }
            assert_eq!(bake(n, &indices, &parts), expected);
        }
    }
}
