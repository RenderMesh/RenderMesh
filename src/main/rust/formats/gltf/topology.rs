use super::accessor::Attribute;
use crate::formats::scene::Topology;
use crate::schema::{Error, Result};

#[derive(Default)]
pub(super) struct Assembly {
    pub order: Vec<u32>,
    pub corners: Vec<u32>,
}

impl Assembly {
    pub fn expand(
        &mut self,
        source: Option<Attribute<'_>>,
        remap: &mut [u32],
        mode: u32,
        mirrored: bool,
        first: usize,
        mesh_start: u32,
    ) -> Result<Topology> {
        if source.is_some_and(|v| v.layout.width != 1 || v.layout.normalized != 0) {
            return Err(Error::Input);
        }
        let count = source.map_or(remap.len(), |v| v.layout.count as usize);
        let (topology, size) = match mode {
            0 if count > 0 => (Topology::Points, count),
            1 if count > 0 && count.is_multiple_of(2) => (Topology::Lines, count),
            2 if count >= 2 => (Topology::Lines, count * 2),
            3 if count >= 2 => (Topology::Lines, (count - 1) * 2),
            4 if count > 0 && count.is_multiple_of(3) => (Topology::Triangles, count),
            5 | 6 if count >= 3 => (Topology::Triangles, (count - 2) * 3),
            _ => return Err(Error::Input),
        };
        if size > i32::MAX as usize / 4 {
            return Err(Error::Capacity);
        }
        self.corners.clear();
        self.corners
            .try_reserve(size)
            .map_err(|_| Error::Capacity)?;
        self.order.clear();
        self.order
            .try_reserve(count.min(remap.len()))
            .map_err(|_| Error::Capacity)?;
        let mut resolve = |i: usize| -> Result<u32> {
            let id = match source {
                Some(view) => view.index(i as u32)?,
                None => i as u32,
            };
            let cached = remap.get_mut(id as usize).ok_or(Error::Input)?;
            if *cached <= mesh_start {
                self.order.push(id);
                *cached = (first + self.order.len()) as u32;
            }
            Ok(*cached - 1)
        };
        let out = &mut self.corners;
        if matches!(mode, 0 | 1 | 4) && (mode != 4 || !mirrored) {
            for i in 0..count {
                out.push(resolve(i)?);
            }
        } else if mode <= 3 {
            let start = resolve(0)?;
            let mut prev = start;
            for i in 1..count {
                let next = resolve(i)?;
                out.extend([prev, next]);
                prev = next;
            }
            if mode == 2 {
                out.extend([prev, start]);
            }
        } else if mode == 4 {
            for i in (0..count).step_by(3) {
                let a = resolve(i)?;
                out.extend([resolve(i + 1)?, a, resolve(i + 2)?]);
            }
        } else {
            let mut a = resolve(0)?;
            let mut b = resolve(1)?;
            for i in 2..count {
                let c = resolve(i)?;
                let reverse = mirrored ^ (mode == 5 && i % 2 != 0);
                out.extend(if reverse { [b, a, c] } else { [a, b, c] });
                if mode == 5 {
                    a = b;
                }
                b = c;
            }
        }
        Ok(topology)
    }
}
