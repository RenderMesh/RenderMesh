use crate::schema::{Error, Part, Result, Vertex, read, validate_parts, write};
use meshopt::{VertexDataAdapter, build_meshlets};

const MAX_VERTICES: usize = 64;
const MAX_TRIANGLES: usize = 96;
const HEADER: usize = 7;
const BATCH: usize = (MAX_VERTICES - 2) * 3072;

struct Groups<'a> {
    data: &'a mut [u32],
    positions: &'a [Vertex],
    count: usize,
    table: usize,
    cursor: usize,
}

impl Groups<'_> {
    fn push(&mut self, ids: &[u32], triangles: &[u8]) -> Result<()> {
        let triangles = triangles.as_chunks::<3>().0;
        let end = self.cursor + HEADER + ids.len() + triangles.len();
        if self.count >= self.table || end > self.data.len() {
            return Err(Error::Capacity);
        }
        self.data[self.count] = self.cursor as u32;
        let out = &mut self.data[self.cursor..end];
        out[0] = ids.len() as u32 | (triangles.len() as u32) << 8;
        let mut low = [f32::INFINITY; 3];
        let mut high = [f32::NEG_INFINITY; 3];
        for &id in ids {
            let position = self.positions[id as usize].position;
            for axis in 0..3 {
                low[axis] = low[axis].min(position[axis]);
                high[axis] = high[axis].max(position[axis]);
            }
        }
        for axis in 0..3 {
            let center = low[axis] * 0.5 + high[axis] * 0.5;
            let radius = (center - low[axis]).max(high[axis] - center);
            out[1 + axis * 2] = center.to_bits();
            out[2 + axis * 2] = radius.to_bits();
        }
        let (vertices, faces) = out[HEADER..].split_at_mut(ids.len());
        vertices.copy_from_slice(ids);
        for (slot, &[a, b, c]) in faces.iter_mut().zip(triangles) {
            *slot = u32::from_le_bytes([a, b, c, 0]);
        }
        self.count += 1;
        self.cursor = end;
        Ok(())
    }

    fn ordered(&mut self, indices: &[u32]) -> Result<()> {
        let mut slots = [u8::MAX; MAX_VERTICES * 2];
        let mut ids = [0; MAX_VERTICES];
        let mut corners = [0; MAX_TRIANGLES * 3];
        let mut vertices = 0;
        let mut count = 0;
        for face in indices.as_chunks::<3>().0 {
            if count == corners.len() || vertices > MAX_VERTICES - 3 {
                self.push(&ids[..vertices], &corners[..count])?;
                slots.fill(u8::MAX);
                vertices = 0;
                count = 0;
            }
            for &id in face {
                let mut key = (id.wrapping_mul(0x9e37_79b9) >> 25) as usize;
                while slots[key] != u8::MAX && ids[slots[key] as usize] != id {
                    key = (key + 1) & (slots.len() - 1);
                }
                if slots[key] == u8::MAX {
                    slots[key] = vertices as u8;
                    ids[vertices] = id;
                    vertices += 1;
                }
                corners[count] = slots[key];
                count += 1;
            }
        }
        if count != 0 {
            self.push(&ids[..vertices], &corners[..count])?;
        }
        Ok(())
    }

    fn cluster(&mut self, indices: &[u32], source: &VertexDataAdapter<'_>) -> Result<()> {
        let packed = build_meshlets(indices, source, MAX_VERTICES, MAX_TRIANGLES, 0.0);
        for item in packed.iter() {
            self.push(item.vertices, item.triangles)?;
        }
        Ok(())
    }

    fn finish(self) -> (usize, usize) {
        let first = self.table - self.count;
        for i in (0..self.count).rev() {
            self.data[first + i] = self.data[i] - first as u32;
        }
        (first, self.cursor - first)
    }
}

pub fn pack(vertices: &[u8], indices: &[u8], config: &[u8], output: &mut [u8]) -> Result<usize> {
    let positions = read::<Vertex>(vertices)?;
    let parts = read::<Part>(config)?;
    let width = if positions.len() <= 65536 { 2 } else { 4 };
    if !indices.len().is_multiple_of(width) || positions.is_empty() || parts.is_empty() {
        return Err(Error::Input);
    }
    validate_parts(parts, indices.len() / width)?;
    let table = parts
        .iter()
        .map(|p| (p.count as usize).div_ceil(MAX_VERTICES - 2))
        .sum();
    let words = write::<u32>(output)?;
    let (info, data) = words
        .split_at_mut_checked(parts.len() + 3)
        .ok_or(Error::Capacity)?;
    if table > data.len() || data.len() > i32::MAX as usize / size_of::<u32>() {
        return Err(Error::Capacity);
    }
    let source =
        VertexDataAdapter::new(vertices, size_of::<Vertex>(), 0).map_err(|_| Error::Layout)?;
    let mut writer = Groups {
        data,
        positions,
        count: 0,
        table,
        cursor: table,
    };
    let mut converted = Vec::new();
    let mut clustered = 0;
    for (index, part) in parts.iter().enumerate() {
        info[index + 2] = writer.count as u32;
        let start = part.first as usize * width;
        let end = start + part.count as usize * width;
        for bytes in indices[start..end].chunks(BATCH * width) {
            let ids = if width == 2 {
                converted.clear();
                converted.extend(read::<u16>(bytes)?.iter().copied().map(u32::from));
                &converted[..]
            } else {
                read::<u32>(bytes)?
            };
            if ids.iter().any(|&v| v as usize >= positions.len()) {
                return Err(Error::Input);
            }
            let spatial = part.opaque != 0
                && ids.len() >= MAX_TRIANGLES * 3
                && positions.len() <= ids.len() * 4;
            let result = if spatial {
                clustered += ids.len();
                writer.cluster(ids, &source)
            } else {
                writer.ordered(ids)
            };
            match result {
                Err(Error::Capacity) => return Ok(0),
                result => result?,
            }
        }
    }
    info[parts.len() + 2] = writer.count as u32;
    let (first, length) = writer.finish();
    info[0] = first as u32;
    info[1] = clustered as u32;
    Ok(length * size_of::<u32>())
}
