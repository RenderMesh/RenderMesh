use crate::schema::{Error, Result};
use bytemuck::{Pod, Zeroable};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(crate) struct Influence {
    pub joint: u32,
    pub weight: f32,
}

pub(crate) fn pack(set: [Influence; 4]) -> Result<[u32; 4]> {
    let sum = set.iter().map(|entry| entry.weight).sum::<f32>();
    if !sum.is_finite() || sum <= 0.0 {
        return Err(Error::Input);
    }
    Ok(set.map(|entry| {
        if entry.weight == 0.0 {
            0
        } else {
            let value = (entry.weight / sum * 65535.0 + 0.5) as u32;
            entry.joint | (value << 16)
        }
    }))
}

pub(crate) fn combine(active: &[Influence], vertex: u32, extra: &mut Vec<u32>) -> Result<[u32; 4]> {
    if !(1..=65536).contains(&active.len()) {
        return Err(Error::Input);
    }
    let total = active.iter().map(|v| f64::from(v.weight)).sum::<f64>();
    if !total.is_finite() || total <= 0.0 {
        return Err(Error::Input);
    }
    let mut slots = [0; 4];
    let mut sum = 0.0;
    let mut previous = 0;
    for (i, entry) in active.iter().enumerate() {
        if i == slots.len() {
            extra.extend([
                vertex,
                ((65535 - previous) << 16) | (active.len() as u32 - 4),
            ]);
        }
        sum += f64::from(entry.weight);
        let cumulative = (sum / total * 65535.0 + 0.5) as u32;
        let packed = entry.joint | ((cumulative - previous) << 16);
        if let Some(slot) = slots.get_mut(i) {
            *slot = packed;
        } else {
            extra.push(packed);
        }
        previous = cumulative;
    }
    Ok(slots)
}
