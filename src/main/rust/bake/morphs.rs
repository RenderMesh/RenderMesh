use crate::schema::{
    Directions, Error, MorphDelta, Result, pack_directions, read, unpack_directions, write,
};

pub fn bake(
    [ends, deltas, directions]: [&[u8]; 3],
    ranges: &mut [u8],
    output: &mut [u8],
    vectors: &mut [u8],
    radii: &mut [u8],
) -> Result<usize> {
    bake_channels(
        [ends, deltas, directions, &[]],
        ranges,
        output,
        vectors,
        &mut [],
        radii,
    )
}

pub fn bake_channels(
    [ends, deltas, directions, colors]: [&[u8]; 4],
    ranges: &mut [u8],
    output: &mut [u8],
    vectors: &mut [u8],
    attributes: &mut [u8],
    radii: &mut [u8],
) -> Result<usize> {
    let ends = read::<u32>(ends)?;
    let deltas = read::<MorphDelta>(deltas)?;
    let directions = read::<Directions>(directions)?;
    let ranges = write::<u32>(ranges)?;
    let output = write::<MorphDelta>(output)?;
    let vectors = write::<Directions>(vectors)?;
    let colors = read::<Directions>(colors)?;
    let attributes = write::<Directions>(attributes)?;
    let radii = write::<f32>(radii)?;
    let count = deltas.len();
    if count > u32::MAX as usize
        || ranges.len() < 2
        || ends.len() != radii.len()
        || output.len() != count
        || (!directions.is_empty() && directions.len() != count)
        || vectors.len() != directions.len()
        || (!colors.is_empty() && colors.len() != count)
        || attributes.len() != colors.len()
    {
        return Err(Error::Layout);
    }
    if ends.last().copied() != Some(count as u32) || !ends.is_sorted() {
        return Err(Error::Input);
    }
    let mut channels = [(directions, vectors), (colors, attributes)];
    if directions.is_empty() {
        channels.swap(0, 1);
    }
    let n = usize::from(!directions.is_empty()) + usize::from(!colors.is_empty());
    let channels = &mut channels[..n];
    let vertices = ranges.len() - 1;
    ranges.fill(0);
    for delta in deltas {
        let index = delta.index as usize;
        if index >= vertices {
            return Err(Error::Input);
        }
        ranges[index] += 1;
    }
    let mut sum = 0;
    for cursor in ranges.iter_mut() {
        sum += *cursor;
        *cursor = sum;
    }
    for id in (0..ends.len()).rev() {
        let first = if id == 0 { 0 } else { ends[id - 1] as usize };
        for i in (first..ends[id] as usize).rev() {
            let cursor = &mut ranges[deltas[i].index as usize];
            *cursor -= 1;
            let j = *cursor as usize;
            output[j] = MorphDelta {
                index: id as u32,
                position: deltas[i].position,
            };
            for (source, target) in &mut *channels {
                target[j] = source[i];
            }
        }
    }
    compact(ranges, output, channels, radii)
}

fn compact(
    ranges: &mut [u32],
    deltas: &mut [MorphDelta],
    channels: &mut [(&[Directions], &mut [Directions])],
    radii: &mut [f32],
) -> Result<usize> {
    radii.fill(0.0);
    let mut cursor = 0;
    let vertices = ranges.len() - 1;
    for v in 0..vertices {
        let mut i = ranges[v] as usize;
        let end = ranges[v + 1] as usize;
        ranges[v] = cursor as u32;
        while i < end {
            let first = i;
            let id = deltas[first].index;
            let mut position = [0.0; 3];
            while i < end && deltas[i].index == id {
                for (sum, value) in position.iter_mut().zip(deltas[i].position) {
                    *sum += value;
                }
                i += 1;
            }
            if cursor != i - 1 {
                deltas[cursor] = MorphDelta {
                    index: id,
                    position,
                };
                for (_, directions) in &mut *channels {
                    let mut values = [0.0; 8];
                    for &pair in &directions[first..i] {
                        for (sum, value) in values.iter_mut().zip(unpack_directions(pair)) {
                            *sum += value;
                        }
                    }
                    directions[cursor] = pack_directions(values)?;
                }
            }
            let [x, y, z] = position;
            let d2 = x * x + y * y + z * z;
            if !d2.is_finite() {
                return Err(Error::Input);
            }
            let radius = &mut radii[id as usize];
            *radius = radius.max(d2);
            cursor += 1;
        }
    }
    ranges[vertices] = cursor as u32;
    for radius in radii {
        *radius = radius.sqrt();
    }
    Ok(cursor * size_of::<MorphDelta>())
}
