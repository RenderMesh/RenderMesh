use super::document::Document;
use super::weights::Binding;
use crate::formats::json::*;
use crate::formats::rig::Bone;
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::{Mat4, Vec4};
use std::collections::{HashMap, HashSet};

#[derive(Clone, Copy)]
pub(super) struct World {
    pub matrix: Mat4,
    pub orthogonal: bool,
}

fn rotation([x, y, z, w]: [f32; 4]) -> Result<[Vec4; 3]> {
    let inv = (x * x + (y * y + (z * z + w * w))).sqrt().recip();
    if !inv.is_finite() {
        return Err(Error::Input);
    }
    let [x, y, z, w] = [x, y, z, w].map(|v| v * inv);
    let [xx, yy, zz, ww] = [x, y, z, w].map(|v| v * v);
    let [zw, xy, xz, yw, yz, xw] = [z * w, x * y, x * z, y * w, y * z, x * w].map(|v| v + v);
    Ok([
        Vec4::new(ww + xx - zz - yy, xy + zw, xz - yw, 0.0),
        Vec4::new(xy - zw, yy - zz + ww - xx, yz + xw, 0.0),
        Vec4::new(yw + xz, yz - xw, zz - yy - xx + ww, 0.0),
    ])
}

impl World {
    const IDENTITY: Self = Self {
        matrix: Mat4::IDENTITY,
        orthogonal: true,
    };

    fn apply(self, node: &Value) -> Result<Self> {
        let mut world = self.matrix;
        let mut orthogonal = self.orthogonal;
        if let Some(matrix) = node.get("matrix") {
            let local = Mat4::from_cols_array(&matrix.vector()?);
            if local.row(3) != Vec4::W {
                return Err(Error::Input);
            }
            orthogonal &=
                local.x_axis == Vec4::X && local.y_axis == Vec4::Y && local.z_axis == Vec4::Z;
            if world == Mat4::IDENTITY {
                world = local;
            } else {
                let [a, b, c, d] = [world.x_axis, world.y_axis, world.z_axis, world.w_axis];
                let mul = |v: Vec4| a * v.x + (b * v.y + c * v.z);
                let translation = local.w_axis;
                world = Mat4::from_cols(
                    mul(local.x_axis),
                    mul(local.y_axis),
                    mul(local.z_axis),
                    a * translation.x + (b * translation.y + (c * translation.z + d)),
                );
            }
        } else {
            if let Some(value) = node.get("translation") {
                let [x, y, z] = value.vector()?;
                world.w_axis = if world == Mat4::IDENTITY {
                    Vec4::new(x, y, z, 1.0)
                } else {
                    world.x_axis * x + (world.y_axis * y + (world.z_axis * z + world.w_axis))
                };
            }
            if let Some(value) = node.get("rotation") {
                let [a, b, c] = rotation(value.vector()?)?;
                let mul = |v: Vec4| world.x_axis * v.x + world.y_axis * v.y + world.z_axis * v.z;
                world = if world.x_axis == Vec4::X
                    && world.y_axis == Vec4::Y
                    && world.z_axis == Vec4::Z
                {
                    Mat4::from_cols(a, b, c, world.w_axis)
                } else {
                    Mat4::from_cols(mul(a), mul(b), mul(c), world.w_axis)
                };
            }
            if let Some(value) = node.get("scale") {
                let [x, y, z] = value.vector()?;
                orthogonal &= x.abs() == 1.0 && y.abs() == 1.0 && z.abs() == 1.0;
                world.x_axis *= x;
                world.y_axis *= y;
                world.z_axis *= z;
            }
        }
        world.x_axis.w = 0.0;
        world.y_axis.w = 0.0;
        world.z_axis.w = 0.0;
        if !world.is_finite() {
            return Err(Error::Input);
        }
        Ok(Self {
            matrix: world,
            orthogonal,
        })
    }
}

pub(super) struct Nodes {
    pub worlds: Vec<Option<World>>,
    parents: Vec<Option<usize>>,
    pub targets: Vec<Vec<u32>>,
    skins: HashMap<usize, Binding>,
    rigid: HashMap<u32, u32>,
}

impl Nodes {
    pub fn load(root: &Value) -> Result<Self> {
        let nodes = root.list("nodes")?;
        let scenes = root.list("scenes")?;
        let mut stack: Vec<(usize, Option<usize>, usize)> = Vec::new();
        if scenes.is_empty() {
            let mut roots = vec![true; nodes.len()];
            for node in nodes {
                for next in node.list("children")? {
                    *roots
                        .get_mut(next.unsigned()? as usize)
                        .ok_or(Error::Input)? = false;
                }
            }
            for (id, &root) in roots.iter().enumerate() {
                if root {
                    stack.push((id, None, 0));
                }
            }
        } else {
            let scene = root.entry("scenes", root.uint("scene", 0)? as usize)?;
            for entry in scene.list("nodes")? {
                stack.push((entry.unsigned()? as usize, None, 0));
            }
        }
        let mut worlds = vec![None; nodes.len()];
        let mut parents = vec![None; nodes.len()];
        while let Some((id, parent, depth)) = stack.pop() {
            let node = nodes.get(id).ok_or(Error::Input)?;
            if worlds[id].is_some() || depth >= 512 {
                return Err(Error::Input);
            }
            let world = match parent {
                Some(index) => worlds[index].ok_or(Error::Input)?,
                None => World::IDENTITY,
            };
            worlds[id] = Some(world.apply(node)?);
            parents[id] = parent;
            for next in node.list("children")? {
                stack.push((next.unsigned()? as usize, Some(id), depth + 1));
            }
        }
        if scenes.is_empty() && worlds.iter().any(Option::is_none) {
            return Err(Error::Input);
        }
        Ok(Self {
            worlds,
            parents,
            targets: vec![Vec::new(); nodes.len()],
            skins: HashMap::new(),
            rigid: HashMap::new(),
        })
    }

    pub fn skins(
        &mut self,
        doc: &Document<'_>,
        scene: &mut Scene,
        roles: &HashMap<usize, &str>,
        animated: &[bool],
    ) -> Result<()> {
        let nodes = doc.root.list("nodes")?;
        let mut joints = Vec::new();
        for (i, node) in nodes.iter().enumerate() {
            if self.worlds[i].is_none() {
                continue;
            }
            let Some(id) = node.index_of("skin")? else {
                continue;
            };
            if self.skins.contains_key(&id) {
                continue;
            }
            let skin = doc.root.entry("skins", id)?;
            let ids = skin.list("joints")?;
            if ids.is_empty() || ids.len() + joints.len() > 65536 {
                return Err(Error::Input);
            }
            let matrices = skin
                .index_of("inverseBindMatrices")?
                .map(|m| doc.accessor(m))
                .transpose()?;
            if matrices.is_some_and(|m| m.width() != 16 || (m.layout.count as usize) < ids.len()) {
                return Err(Error::Input);
            }
            self.skins.insert(
                id,
                Binding {
                    start: joints.len() as u32,
                    size: ids.len() as u32,
                },
            );
            let mut seen = HashSet::with_capacity(ids.len());
            for (index, value) in ids.iter().enumerate() {
                let joint = value.unsigned()? as usize;
                if !seen.insert(joint) || !self.worlds.get(joint).is_some_and(Option::is_some) {
                    return Err(Error::Input);
                }
                let inverse = match matrices {
                    Some(m) => m.vector(index as u32)?,
                    None => Mat4::IDENTITY.to_cols_array(),
                };
                self.targets[joint].push(joints.len() as u32);
                joints.push((joint, Some(inverse)));
            }
        }
        for (id, &active) in animated.iter().enumerate() {
            if self.worlds[id].is_some()
                && self.targets[id].is_empty()
                && (active || roles.contains_key(&id))
            {
                if joints.len() >= 65536 {
                    return Err(Error::Capacity);
                }
                self.targets[id].push(joints.len() as u32);
                joints.push((id, None));
            }
        }
        for (id, inverse) in joints {
            let role = roles.get(&id).copied();
            let name = match nodes[id].text("name").or(role) {
                Some(name) => scene.label(name)?,
                None => scene.label(&id.to_string())?,
            };
            let role = scene.label(role.unwrap_or_default())?;
            scene.rig.bones.push(Bone {
                name,
                role,
                parent: self.closest(self.parents[id]),
                bound: u32::from(inverse.is_some()),
                rest: self.worlds[id].ok_or(Error::Input)?.matrix.to_cols_array(),
                inverse: inverse.unwrap_or([0.0; 16]),
            });
        }
        Ok(())
    }

    pub fn closest(&self, mut node: Option<usize>) -> i32 {
        while let Some(index) = node {
            if let Some(&joint) = self.targets[index].first() {
                return joint as i32;
            }
            node = self.parents[index];
        }
        -1
    }

    pub fn binding(
        &mut self,
        scene: &mut Scene,
        node: &Value,
        parent: i32,
    ) -> Result<Option<Binding>> {
        if let Some(id) = node.index_of("skin")? {
            return self.skins.get(&id).copied().map(Some).ok_or(Error::Input);
        }
        if parent < 0 {
            return Ok(None);
        }
        let joint = scene.rig.bones[parent as usize];
        let start = if joint.bound == 0 {
            parent as u32
        } else if let Some(&slot) = self.rigid.get(&(parent as u32)) {
            slot
        } else {
            let id = scene.rig.bones.len() as u32;
            if id >= 65536 {
                return Err(Error::Capacity);
            }
            let name = scene.label(&format!("{}.rigid", scene.string(joint.name)?))?;
            scene.rig.bones.push(Bone {
                name,
                parent,
                role: Default::default(),
                bound: 0,
                rest: joint.rest,
                inverse: [0.0; 16],
            });
            self.rigid.insert(parent as u32, id);
            id
        };
        Ok(Some(Binding { start, size: 0 }))
    }
}
