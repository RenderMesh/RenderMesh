use super::attributes::Attributes;
use super::topology::{Elements, Primitive};
use crate::formats::text::number;
use crate::formats::vertices::VertexBlock;
use crate::schema::{Error, Result, Vertex, read, write};
use bytemuck::{Pod, Zeroable};
use glam::Mat4;
use std::collections::{HashMap, hash_map::Entry};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Layout {
    matrix: [f32; 16],
    first: u32,
    stride: u32,
    mode: u32,
    orthogonal: u32,
    attributes: [[u32; 8]; 4],
}

pub fn assemble(
    [layout, faces, counts, positions, normals, uv, colors]: [&[u8]; 7],
    vertices: &mut [u8],
    indices: &mut [u8],
    mapping: &mut [u8],
) -> Result<usize> {
    let [header] = read::<Layout>(layout)? else {
        return Err(Error::Layout);
    };
    let Layout {
        matrix,
        first,
        stride,
        mode,
        orthogonal,
        attributes,
    } = *header;
    let mode = Primitive::parse(mode)?;
    let mut sources = Attributes::new(
        [positions, normals, uv, colors],
        &attributes,
        stride,
        Mat4::from_cols_array(&matrix),
        orthogonal != 0,
    )?;
    let capacity = vertices.len().checked_sub(32).ok_or(Error::Capacity)? / size_of::<Vertex>();
    if capacity > i32::MAX as usize || first.checked_add(capacity as u32).is_none() {
        return Err(Error::Capacity);
    }
    let mut block = VertexBlock::open(vertices, capacity)?;
    let (flags, remap) = write::<u32>(mapping)?
        .split_first_mut()
        .ok_or(Error::Layout)?;
    if !remap.is_empty() && remap.len() < capacity {
        return Err(Error::Capacity);
    }
    let mut elements = Elements {
        output: write(indices)?,
        used: 0,
        reverse: sources.transform.mirrored,
    };
    let point_count = sources.count();
    let slots = sources.slots();
    let mut count = 0;
    let mut add = |key: [u32; 4], block: &mut VertexBlock<'_>| -> Result<u32> {
        let id = count;
        let slot = block.vertices.get_mut(id).ok_or(Error::Capacity)?;
        *slot = sources.vertex(key)?;
        block.summary.vertex(slot)?;
        if let Some(point) = remap.get_mut(id) {
            *point = key[0];
        }
        count += 1;
        Ok(id as u32)
    };
    if mode == Primitive::Cloud {
        for p in 0..point_count {
            let id = add([p as u32, u32::MAX, u32::MAX, u32::MAX], &mut block)?;
            *elements.output.get_mut(p).ok_or(Error::Capacity)? = id;
            elements.used += 1;
        }
    } else {
        let counts = read::<u32>(counts)?;
        let mut unique = HashMap::with_capacity(capacity.min(point_count).min(1 << 18));
        let mut ids = Vec::new();
        let text = std::str::from_utf8(faces).map_err(|_| Error::Input)?;
        for face in text.split('\u{1}') {
            ids.clear();
            let mut words = super::words(face);
            while let Some(token) = words.next() {
                let mut key = [u32::MAX; 4];
                let mut value = number::<i32>(token)? as u32;
                for offset in 0..stride as usize {
                    if offset != 0 {
                        value = number::<i32>(words.next().ok_or(Error::Input)?)? as u32;
                    }
                    for (i, slot) in slots.iter().enumerate() {
                        if *slot == Some(offset) {
                            key[i] = value;
                        }
                    }
                }
                let id = match unique.entry(key) {
                    Entry::Occupied(hit) => *hit.get(),
                    Entry::Vacant(slot) => *slot.insert(add(key, &mut block)?),
                };
                ids.push(id);
            }
            if !ids.is_empty() {
                elements.emit(mode, block.vertices, &mut ids, counts)?;
            }
        }
    }
    let used = elements.used;
    if used > i32::MAX as usize {
        return Err(Error::Capacity);
    }
    let mut sequential = used == count;
    for (offset, index) in elements.output[..used].iter_mut().enumerate() {
        sequential &= *index as usize == offset;
        *index += first;
    }
    *flags = u32::from(sources.projected()) | (u32::from(sequential) << 1);
    let size = block.finish();
    vertices.copy_within(size..size + 32, count * size_of::<Vertex>());
    Ok((count << 32) | used)
}
