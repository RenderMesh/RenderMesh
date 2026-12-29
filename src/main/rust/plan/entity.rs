use crate::plan::view::Rows;
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::Mat4;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Section {
    count: u32,
    binding: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Range {
    part: u32,
    first: u32,
    count: u32,
}

pub fn prepare(
    input: &[u8],
    format: &[u8],
    indices: &mut [u8],
    output: &mut [u8],
) -> Result<usize> {
    let sections = read::<Section>(input)?;
    let [width @ (2 | 4)] = read::<u32>(format)? else {
        return Err(Error::Layout);
    };
    let width = *width as usize;
    let ranges = write::<Range>(output)?;
    if sections.len() > i32::MAX as usize || indices.len() / width > i32::MAX as usize {
        return Err(Error::Capacity);
    }
    let mut bindings = vec![usize::MAX; sections.len()];
    let mut destinations = Vec::with_capacity(sections.len());
    let mut total = 0_u32;
    let mut length = 0;
    let mut start = 0;
    let mut reorder = false;
    for (i, section) in sections.iter().enumerate() {
        if !section.count.is_multiple_of(3) {
            return Err(Error::Input);
        }
        total = total.checked_add(section.count).ok_or(Error::Input)?;
        let slot = if section.binding == u32::MAX {
            start = length + 1;
            length
        } else {
            let entry = bindings
                .get_mut(section.binding as usize)
                .ok_or(Error::Input)?;
            if *entry < start || *entry == usize::MAX {
                *entry = length;
            }
            *entry
        };
        if slot == length {
            *ranges.get_mut(slot).ok_or(Error::Capacity)? = Range {
                part: i as u32,
                first: 0,
                count: 0,
            };
            length += 1;
        }
        reorder |= slot + 1 != length;
        destinations.push((slot, ranges[slot].count));
        ranges[slot].count += section.count;
    }
    if total as usize * width != indices.len() {
        return Err(Error::Layout);
    }
    let mut first = 0;
    for range in &mut ranges[..length] {
        range.first = first;
        first += range.count;
    }
    if reorder {
        let original = indices.to_vec();
        let mut source = 0;
        for (section, (slot, offset)) in sections.iter().zip(destinations) {
            let target = (ranges[slot].first + offset) as usize * width;
            let size = section.count as usize * width;
            indices[target..target + size].copy_from_slice(&original[source..source + size]);
            source += size;
        }
    }
    Ok(length)
}

pub fn views(input: &[u8], frame: &[u8], layout: &[u8], output: &mut [u8]) -> Result<usize> {
    let [view, parent] = read::<[f32; 16]>(frame)? else {
        return Err(Error::Layout);
    };
    let view = Mat4::from_cols_array(view);
    let parent = Mat4::from_cols_array(parent);
    let rows = read::<Rows>(input)?;
    let parameters = read::<u32>(layout)?;
    let (stride, faces) = match parameters {
        [] => (4, 0),
        &[width] if width >= 4 => (width as usize, 0),
        &[width, height] | &[width, height, 0] if width > 4 || width == 4 && height == 0 => {
            (width as usize, height)
        }
        &[width, 0, 1] if width >= 8 => (width as usize, 0),
        _ => return Err(Error::Layout),
    };
    let matrices = write::<[f32; 4]>(output)?;
    if rows.len().checked_mul(stride) != Some(matrices.len()) {
        return Err(Error::Layout);
    }
    for (Rows([x, y, z, _]), matrix) in rows.iter().zip(matrices.chunks_exact_mut(stride)) {
        let local = Mat4::from_cols_array_2d(&[*x, *y, *z, [0.0, 0.0, 0.0, 1.0]]).transpose();
        matrix[..4].copy_from_slice(&(view * (parent * local)).to_cols_array_2d());
        if stride > 4 {
            matrix[stride - 1][0] = faces as f32;
            matrix[stride - 1][3] = parameters.get(2).copied().unwrap_or(0) as f32;
        }
    }
    Ok(rows.len())
}

pub fn atlas(input: &[u8], settings: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let draws = read::<super::Draw>(input)?;
    let &[vertices, columns, layers, limit, capacity] = read::<u32>(settings)? else {
        return Err(Error::Layout);
    };
    let [rows, width, height, slots @ ..] = write::<u32>(output)? else {
        return Err(Error::Capacity);
    };
    if vertices == 0 || columns == 0 || !(2..=3).contains(&layers) || limit > i32::MAX as u32 {
        return Err(Error::Input);
    }
    let first = draws.first().ok_or(Error::Input)?;
    if draws.len() != first.compatible as usize || draws.len() < 2 || slots.len() < draws.len() {
        return Err(Error::Layout);
    }
    *rows = vertices.div_ceil(columns);
    *width = columns.checked_mul(layers).ok_or(Error::Capacity)?;
    let max_slots = limit / *rows;
    let mut used = 0;
    for (draw, slot) in draws.iter().zip(slots) {
        *slot = draw.batch.checked_sub(first.row).ok_or(Error::Input)?;
        if *slot < used {
            return Err(Error::Input);
        }
        used = slot.checked_add(1).ok_or(Error::Capacity)?;
    }
    if *width > limit || used > max_slots {
        return Ok(0);
    }
    let size = used.next_power_of_two().max(capacity).min(max_slots);
    *height = size * *rows;
    Ok(size as usize)
}

pub fn project_detail(rows: &[u8], clip: &[u8], limits: &[u8], _: &mut [u8]) -> Result<usize> {
    let rows = read::<Rows>(rows)?;
    let [camera] = read::<[f32; 16]>(clip)? else {
        return Err(Error::Layout);
    };
    let ([width, height, error, budget], bounds) = read::<f32>(limits)?
        .split_first_chunk::<4>()
        .ok_or(Error::Layout)?;
    let (boxes, extra) = bounds.as_chunks::<7>();
    if boxes.len() != rows.len()
        || !extra.is_empty()
        || !(*width > 0.0 && *height > 0.0 && *budget > 0.0 && *error >= 0.0)
    {
        return Ok(0);
    }
    let camera = Mat4::from_cols_array(camera);
    for (Rows([x, y, z, _]), b) in rows.iter().zip(boxes) {
        let local = Mat4::from_cols_array_2d(&[*x, *y, *z, [0.0, 0.0, 0.0, 1.0]]).transpose();
        let projection = (camera * local).transpose();
        let w = projection.w_axis;
        let w_axis = w.truncate();
        let min = glam::Vec3::from_slice(b);
        let max = glam::Vec3::from_slice(&b[3..]);
        let depth = w.w + (min * w_axis).min(max * w_axis).element_sum();
        let distance = *error * b[6];
        let dw = w_axis.length();
        let near = depth - dw * distance;
        if near <= 0.0 {
            return Ok(0);
        }
        let dx = (projection.x_axis.truncate().length() + dw) * width;
        let dy = (projection.y_axis.truncate().length() + dw) * height;
        let pixels = distance * dx.max(dy) * 0.5 / near;
        if !pixels.is_finite() || pixels > *budget {
            return Ok(0);
        }
    }
    Ok(1)
}
