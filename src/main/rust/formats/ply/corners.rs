use crate::formats::scene::Scene;
use crate::schema::{Error, Result, Vertex};
use std::collections::HashMap;

#[derive(Default)]
pub struct Corners {
    pub vertices: Vec<Vertex>,
    table: HashMap<[u32; 4], u32>,
}

fn multiply(base: u32, tint: u32) -> u32 {
    if tint == u32::MAX {
        return base;
    }
    if base == u32::MAX {
        return tint;
    }
    let a = base.to_le_bytes();
    let b = tint.to_le_bytes();
    u32::from_le_bytes(std::array::from_fn(|i| {
        ((u32::from(a[i]) * u32::from(b[i]) + 127) / 255) as u8
    }))
}

impl Corners {
    pub fn map(&mut self, scene: &mut Scene, ids: &mut [u32], uv: &[f32], tint: u32) -> Result<()> {
        if !uv.is_empty() && uv.len() != ids.len() * 2 {
            return Err(Error::Input);
        }
        for (i, id) in ids.iter_mut().enumerate() {
            let mut vertex = *self.vertices.get(*id as usize).ok_or(Error::Input)?;
            if !uv.is_empty() {
                vertex.uv = [uv[2 * i], 1.0 - uv[2 * i + 1]];
            }
            vertex.color = multiply(vertex.color, tint);
            let [u, v] = vertex.uv;
            let key = [*id, vertex.color, u.to_bits(), v.to_bits()];
            *id = match self.table.entry(key) {
                std::collections::hash_map::Entry::Occupied(entry) => *entry.get(),
                std::collections::hash_map::Entry::Vacant(entry) => {
                    *entry.insert(scene.push(vertex)?)
                }
            };
        }
        Ok(())
    }
}
