use crate::formats::weights::{Influence, combine};
use crate::schema::{Error, Result, read, write};

pub fn bind(
    [layout, counts, indices, joints, weights]: [&[u8]; 5],
    target: &mut [u8],
) -> Result<usize> {
    let [stride, joint_slot, weight_slot, unbound, start, step, rows] = *read::<u32>(layout)?
    else {
        return Err(Error::Layout);
    };
    if joint_slot >= stride || weight_slot >= stride || step == 0 {
        return Err(Error::Layout);
    }
    let counts = read::<u32>(counts)?;
    let mut tuples = read::<u32>(indices)?.chunks_exact(stride as usize);
    if !tuples.remainder().is_empty() {
        return Err(Error::Input);
    }
    let joints = read::<u32>(joints)?;
    let weights = read::<f32>(weights)?;
    let output = write::<u32>(target)?;
    let (header, data) = output.split_at_mut_checked(2).ok_or(Error::Capacity)?;
    let (records, payload) = data
        .split_at_mut_checked(counts.len().checked_mul(5).ok_or(Error::Capacity)?)
        .ok_or(Error::Capacity)?;
    let mut extra = Vec::new();
    let mut active = Vec::new();
    let mut fallback = false;
    let mut limit = 0;
    for (&count, record) in counts.iter().zip(records.as_chunks_mut::<5>().0) {
        if count > 65536 || count as usize > tuples.len() {
            return Err(Error::Input);
        }
        active.clear();
        for tuple in tuples.by_ref().take(count as usize) {
            let index = tuple[joint_slot as usize];
            let joint = if index == u32::MAX {
                fallback = true;
                unbound
            } else {
                *joints.get(index as usize).ok_or(Error::Input)?
            };
            let row = tuple[weight_slot as usize];
            if row >= rows || joint > 65535 {
                return Err(Error::Input);
            }
            let offset = start as usize + row as usize * step as usize;
            let weight = *weights.get(offset).ok_or(Error::Input)?;
            if !weight.is_finite() || weight < 0.0 {
                return Err(Error::Input);
            }
            if weight > 0.0 {
                active.push(Influence { joint, weight });
                limit = limit.max(joint + 1);
            }
        }
        *record = [0; 5];
        if let [single] = active.as_slice() {
            record[0] = single.joint | 0xffff0000;
        } else if !active.is_empty() {
            let offset = extra.len();
            record[..4].copy_from_slice(&combine(&active, 0, &mut extra)?);
            if extra.len() > offset {
                record[4] = u32::try_from(offset + 1).map_err(|_| Error::Capacity)?;
                extra.remove(offset);
            }
        }
    }
    if tuples.len() != 0 {
        return Err(Error::Input);
    }
    payload
        .get_mut(..extra.len())
        .ok_or(Error::Capacity)?
        .copy_from_slice(&extra);
    header[0] = u32::try_from(counts.len()).map_err(|_| Error::Capacity)?;
    header[1] = limit;
    Ok(usize::from(fallback))
}

pub fn expand(
    [binding, points, layout]: [&[u8]; 3],
    base: &mut [u8],
    additional: &mut [u8],
) -> Result<usize> {
    let [first] = *read::<u32>(layout)? else {
        return Err(Error::Layout);
    };
    let [count, _, data @ ..] = read::<u32>(binding)? else {
        return Err(Error::Layout);
    };
    let (records, payload) = data
        .split_at_checked(*count as usize * 5)
        .ok_or(Error::Layout)?;
    let points = read::<u32>(points)?;
    let output = write::<[u32; 4]>(base)?;
    let extra = write::<u32>(additional)?;
    if !output.is_empty() && points.len() != output.len() {
        return Err(Error::Layout);
    }
    let mut written = 0;
    let mut extended = 0;
    for (i, &id) in points.iter().enumerate() {
        let &[a, b, c, d, pointer] = records
            .as_chunks::<5>()
            .0
            .get(id as usize)
            .ok_or(Error::Input)?;
        if let Some(slot) = output.get_mut(i) {
            *slot = [a, b, c, d];
        }
        if pointer == 0 {
            continue;
        }
        let data = payload.get(pointer as usize - 1..).ok_or(Error::Input)?;
        let size = (data.first().ok_or(Error::Input)? & 65535) as usize + 1;
        let values = data.get(..size).ok_or(Error::Input)?;
        let end = written + size + 1;
        if !output.is_empty() {
            let target = extra.get_mut(written..end).ok_or(Error::Capacity)?;
            target[0] = first.checked_add(i as u32).ok_or(Error::Capacity)?;
            target[1..].copy_from_slice(values);
        }
        written = end;
        extended += 1;
    }
    if written > i32::MAX as usize / 4 || extended > i32::MAX as usize {
        return Err(Error::Capacity);
    }
    Ok((extended << 32) | (written * 4))
}
