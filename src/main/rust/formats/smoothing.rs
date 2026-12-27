use crate::formats::scene::{Scene, Topology};
use crate::formats::vertices::snorm;
use crate::schema::{Result, Vertex};
use glam::DVec3;
use std::collections::HashMap;

struct Group {
    point: u32,
    mask: u32,
    normal: DVec3,
    next: Option<usize>,
}

pub struct Corners {
    base: usize,
    ids: HashMap<[u32; 4], u32>,
    links: Vec<Option<usize>>,
    slots: HashMap<(u32, u32), usize>,
    groups: Vec<Group>,
    heads: Option<HashMap<u32, usize>>,
}

impl Corners {
    pub fn new(scene: &Scene, overlap: bool) -> Self {
        Self {
            base: scene.vertices.len(),
            ids: HashMap::new(),
            links: Vec::new(),
            slots: HashMap::new(),
            groups: Vec::new(),
            heads: overlap.then(HashMap::new),
        }
    }

    pub fn index(
        &mut self,
        scene: &mut Scene,
        key: [u32; 4],
        make: impl FnOnce() -> Vertex,
    ) -> Result<u32> {
        if let Some(&id) = self.ids.get(&key) {
            return Ok(id);
        }
        let [point, _, _, mask] = key;
        let slot = if mask == 0 {
            None
        } else {
            Some(*self.slots.entry((point, mask)).or_insert_with(|| {
                let id = self.groups.len();
                let next = self
                    .heads
                    .as_mut()
                    .and_then(|heads| heads.insert(point, id));
                self.groups.push(Group {
                    point,
                    mask,
                    normal: DVec3::ZERO,
                    next,
                });
                id
            }))
        };
        let id = scene.push(make())?;
        self.ids.insert(key, id);
        if let Some(group) = slot {
            self.links.resize(id as usize - self.base, None);
            self.links.push(Some(group));
        }
        Ok(id)
    }

    pub fn face(&mut self, scene: &mut Scene, ids: &[u32], smooth: bool) -> Result<()> {
        if !smooth && ids.len() == 3 {
            return scene.indexed(Topology::Triangles, ids);
        }
        let normal = scene.face(ids)?;
        if smooth {
            for &id in &ids[..crate::formats::polygon::size(ids)] {
                if let Some(&Some(index)) = self.links.get(id as usize - self.base) {
                    self.groups[index].normal += normal;
                }
            }
        }
        Ok(())
    }

    pub fn finish(self, scene: &mut Scene) {
        let mut filled = 0;
        for (v, slot) in scene.vertices[self.base..].iter_mut().zip(self.links) {
            let Some(group) = slot else {
                continue;
            };
            let target = &self.groups[group];
            let mut normal = target.normal;
            if let Some(ref heads) = self.heads {
                let mut next = heads.get(&target.point).copied();
                normal = DVec3::ZERO;
                while let Some(neighbor) = next {
                    let other = &self.groups[neighbor];
                    if target.mask & other.mask != 0 {
                        normal += other.normal;
                    }
                    next = other.next;
                }
            }
            if let Some(n) = normal.try_normalize() {
                v.normal = snorm(n.as_vec3(), 0.0);
                filled += 1;
            }
        }
        scene.summary.filled(filled);
    }
}
