use super::Node;
use crate::animation::pivot::{CUBIC, Key, THIRD};
use crate::schema::{Error, Result};

const AUTO: u32 = 0x100;
const CLAMP: u32 = 0x1000;
const PROGRESSIVE: u32 = 0x4000;
const WEIGHT_RIGHT: i32 = 0x1000000;
const WEIGHT_LEFT: i32 = 0x2000000;

fn slope(keys: &[Key], i: usize) -> f32 {
    let a = keys[i.saturating_sub(1)];
    let b = keys[i];
    let c = keys[(i + 1).min(keys.len() - 1)];
    let before = b.value - a.value;
    let after = c.value - b.value;
    if b.mode & CLAMP != 0 && (before == 0. || after == 0.) {
        return 0.;
    }
    let slope = (before + after) / (c.time - a.time);
    if b.mode & PROGRESSIVE == 0 {
        return slope;
    }
    if before * after <= 0. {
        return 0.;
    }
    let limit = 3. * (before.abs() / (b.time - a.time)).min(after.abs() / (c.time - b.time));
    slope.clamp(-limit, limit)
}

pub(super) fn seconds(at: i64, start: i64, frequency: f64) -> Result<f32> {
    Ok((at.checked_sub(start).ok_or(Error::Input)? as f64 / frequency) as f32)
}

pub(super) fn compile(
    node: &Node,
    start: i64,
    frequency: f64,
    pool: &mut Vec<u32>,
) -> Result<Option<(u32, f32)>> {
    let Some(times) = node.get("KeyTime") else {
        return Ok(None);
    };
    let times = times.times()?;
    let Some(&end) = times.last() else {
        return Ok(None);
    };
    let values = node.require("KeyValueFloat")?.floats()?;
    let flags = node
        .get("KeyAttrFlags")
        .map(Node::ints)
        .transpose()?
        .unwrap_or_default();
    let repeats = node
        .get("KeyAttrRefCount")
        .map(Node::ints)
        .transpose()?
        .unwrap_or_default();
    let tangents = node
        .get("KeyAttrDataFloat")
        .map(Node::floats)
        .transpose()?
        .unwrap_or_default();
    let (tangents, tail) = tangents.as_chunks::<4>();
    if values.len() != times.len() || !tail.is_empty() {
        return Err(Error::Input);
    }
    let constant =
        values.iter().all(|&v| v == values[0]) && tangents.iter().all(|v| v[0] == 0. && v[1] == 0.);
    let count = if constant { 1 } else { values.len() };
    let mut group = 0;
    let mut remaining = repeats.first().copied().unwrap_or(1);
    let mut keys = Vec::<Key>::with_capacity(count);
    for i in 0..count {
        let time = seconds(times[i], start, frequency)?;
        let value = values[i];
        if !value.is_finite() || keys.last().is_some_and(|k| time <= k.time) {
            return Err(Error::Input);
        }
        let flags = flags.get(group).copied().unwrap_or(4);
        let mode = flags as u32 & 65535;
        let mut key = Key {
            time,
            value,
            mode,
            ..Key::default()
        };
        if mode & CUBIC != 0 && i + 1 < count {
            let [outgoing, incoming, packed, _] = tangents.get(group).copied().unwrap_or_default();
            let handle = |mask, shift: u32| {
                if flags & mask == 0 {
                    THIRD
                } else {
                    (((packed.to_bits() >> shift) & 65535) as f32 / 10000.).min(1.)
                }
            };
            key.right = handle(WEIGHT_RIGHT, 0);
            key.left = handle(WEIGHT_LEFT, 16);
            if mode & AUTO == 0 {
                key.outgoing = outgoing;
                key.incoming = incoming;
            }
        }
        keys.push(key);
        remaining = remaining.saturating_sub(1);
        if remaining == 0 {
            group += 1;
            remaining = repeats.get(group).copied().unwrap_or(1);
        }
    }
    for i in 0..count - 1 {
        let key = keys[i];
        if key.mode & CUBIC == 0 {
            continue;
        }
        let next = keys[i + 1];
        let dt = next.time - key.time;
        let out = if key.mode & AUTO != 0 {
            slope(&keys, i)
        } else {
            key.outgoing
        };
        let input = if next.mode & AUTO != 0 {
            slope(&keys, i + 1)
        } else {
            key.incoming
        };
        if !out.is_finite() || !input.is_finite() {
            return Err(Error::Input);
        }
        keys[i].outgoing = out * (3. * dt * key.right);
        keys[i].incoming = input * (3. * dt * key.left);
    }
    let at = pool.len() as u32 + 1;
    pool.push(count as u32);
    pool.extend_from_slice(bytemuck::cast_slice(&keys));
    Ok(Some((at, seconds(end, start, frequency)?)))
}
