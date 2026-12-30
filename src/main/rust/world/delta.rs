use crate::schema::{Error, Result, read};

const COLUMN: u16 = u16::MAX;

fn column_end(a: &[u32], b: &[u32], mut offset: usize) -> usize {
    while offset + 4 < a.len()
        && a[offset + 1] == b[offset + 1]
        && a[offset + 2] == b[offset + 2]
        && a[offset + 3] == b[offset + 3]
        && a[offset + 4] != b[offset + 4]
    {
        offset += 4;
    }
    offset
}

pub fn encode(before: &[u8], after: &[u8], _: &[u8], out: &mut [u8]) -> Result<usize> {
    let a = read::<u32>(before)?;
    let b = read::<u32>(after)?;
    if a.len() != b.len() || a.len() > u16::MAX as usize || out.len() < after.len() {
        return Err(Error::Layout);
    }
    let (mut i, mut written) = (0, 0);
    while i < a.len() {
        if a[i] == b[i] {
            i += 1;
            continue;
        }
        let start = i;
        let last = column_end(a, b, start);
        if last >= start + 8 {
            let count = (last - start) / 4 + 1;
            let end = written + 8 + count * 4;
            if end >= after.len() {
                return Ok(0);
            }
            out[written..written + 2].copy_from_slice(&COLUMN.to_le_bytes());
            out[written + 2..written + 4].copy_from_slice(&(count as u16).to_le_bytes());
            out[written + 4..written + 8].copy_from_slice(&(start as u32).to_le_bytes());
            for (word, value) in out[written + 8..end]
                .as_chunks_mut::<4>()
                .0
                .iter_mut()
                .zip(b[start..=last].iter().step_by(4))
            {
                word.copy_from_slice(&value.to_le_bytes());
            }
            written = end;
            i = last + 1;
            continue;
        }
        i += 1;
        while i < a.len() && (a[i] != b[i] || i + 1 < a.len() && a[i + 1] != b[i + 1]) {
            i += 1;
        }
        let end = written + 4 + (i - start) * 4;
        if end >= after.len() {
            return Ok(0);
        }
        out[written..written + 2].copy_from_slice(&(start as u16).to_le_bytes());
        out[written + 2..written + 4].copy_from_slice(&((i - start) as u16).to_le_bytes());
        out[written + 4..end].copy_from_slice(&after[start * 4..i * 4]);
        written = end;
    }
    Ok(written)
}

pub fn apply(before: &[u8], mut patch: &[u8], _: &[u8], out: &mut [u8]) -> Result<usize> {
    if before.len() != out.len()
        || !before.len().is_multiple_of(4)
        || before.len() / 4 > u16::MAX as usize
        || patch.is_empty()
        || patch.len() >= before.len()
    {
        return Err(Error::Layout);
    }
    let mut last = 0;
    while !patch.is_empty() {
        let (&[a, b, c, d], rest) = patch.split_first_chunk().ok_or(Error::Input)?;
        let kind = u16::from_le_bytes([a, b]);
        let count = usize::from(u16::from_le_bytes([c, d]));
        let (first, step, data) = if kind == COLUMN {
            let (start, data) = rest.split_first_chunk().ok_or(Error::Input)?;
            (u32::from_le_bytes(*start) as usize, 16, data)
        } else {
            (usize::from(kind), 4, rest)
        };
        if count == 0 || count * 4 > data.len() || first >= before.len() / 4 {
            return Err(Error::Input);
        }
        let start = first * 4;
        let end = start + (count - 1) * step + 4;
        if start < last || end > before.len() {
            return Err(Error::Input);
        }
        let (values, tail) = data.split_at(count * 4);
        if step == 4 {
            out[last..start].copy_from_slice(&before[last..start]);
            out[start..end].copy_from_slice(values);
        } else {
            out[last..end].copy_from_slice(&before[last..end]);
            for (slot, value) in out[start..end]
                .chunks_mut(step)
                .zip(values.as_chunks::<4>().0)
            {
                slot[..4].copy_from_slice(value);
            }
        }
        patch = tail;
        last = end;
    }
    out[last..].copy_from_slice(&before[last..]);
    Ok(out.len())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_twelve_word_mask_round_trips_or_requests_full_state() {
        let base = [0u32; 12];
        for mask in 0..4096 {
            let mut next = base;
            for (i, value) in next.iter_mut().enumerate() {
                if mask & (1 << i) != 0 {
                    *value = u32::MAX - i as u32;
                }
            }
            let mut patch = [0u8; 48];
            let bytes = bytemuck::bytes_of(&base);
            let n = encode(bytes, bytemuck::bytes_of(&next), &[], &mut patch).unwrap();
            if n == 0 {
                let runs = (0..12)
                    .filter(|i| mask & (1 << i) != 0 && (*i == 0 || mask & (1 << (i - 1)) == 0))
                    .count();
                assert!(mask == 0 || runs + next.iter().filter(|x| **x != 0).count() >= 12);
            } else {
                let mut decoded = [0u8; 48];
                apply(bytes, &patch[..n], &[], &mut decoded).unwrap();
                assert_eq!(decoded, bytemuck::bytes_of(&next));
            }
        }
    }

    #[test]
    fn every_particle_axis_can_share_one_index_range() {
        let base = [0u32; 4000];
        for axis in 0..4 {
            let mut changed = base;
            for (i, value) in changed[axis..].iter_mut().step_by(4).enumerate() {
                *value = (i + 1) as u32;
            }
            let mut patch = [0u8; 16000];
            let a: &[u8] = bytemuck::cast_slice(&base);
            let b: &[u8] = bytemuck::cast_slice(&changed);
            let length = encode(a, b, &[], &mut patch).unwrap();
            assert_eq!(length, 4008);
            let mut restored = [0u8; 16000];
            apply(a, &patch[..length], &[], &mut restored).unwrap();
            assert_eq!(restored, b);
            for end in [0, 4, 7, length - 1] {
                assert!(apply(a, &patch[..end], &[], &mut restored).is_err());
            }
        }
    }

    #[test]
    fn invalid_or_repeated_ranges_never_touch_the_reference() {
        let before = [7; 64];
        let mut result = [0; 64];
        let run = [0, 0, 1, 0, 42, 0, 0, 0];
        for size in 0..run.len() {
            assert!(apply(&before, &run[..size], &[], &mut result).is_err());
        }
        for invalid in [[0, 0, 0, 0], [16, 0, 1, 0], [0, 0, 255, 255]] {
            assert!(apply(&before, &invalid, &[], &mut result).is_err());
        }
        assert!(apply(&before, &[run, run].concat(), &[], &mut result).is_err());
        assert_eq!(before, [7; 64]);
    }
}
