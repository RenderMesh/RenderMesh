use super::{Node, rig::Skin, shapes::Shapes};
use crate::formats::{
    scene::Scene,
    transform::{Transform, length_squared},
    vertices::{color, snorm},
};
use crate::schema::{Error, Result, Vertex};
use glam::Vec3;
use std::{
    borrow::Cow,
    collections::{HashMap, hash_map::Entry},
};

struct Layer<'a, const N: usize> {
    mapping: usize,
    indices: Option<Cow<'a, [i32]>>,
    values: Cow<'a, [f32]>,
}

impl<'a, const N: usize> Layer<'a, N> {
    fn new(node: &'a Node, kind: &str, key: &str) -> Result<Option<Self>> {
        for layer in node.children.iter().filter(|n| n.name == kind) {
            let Some(data) = layer.get(key) else { continue };
            let values = data.floats()?;
            if values.is_empty() {
                continue;
            }
            let mapping = match layer.require("MappingInformationType")?.text(0) {
                "ByVertice" | "ByVertex" | "ByControlPoint" => 0,
                "ByPolygonVertex" => 1,
                "ByPolygon" => 2,
                "AllSame" => 3,
                _ => return Err(Error::Input),
            };
            let indices = layer
                .get(&format!("{key}Index"))
                .or_else(|| layer.get(&format!("{key}Indices")))
                .or_else(|| layer.get(&format!("{}Index", key.trim_end_matches('s'))))
                .map(Node::ints)
                .transpose()?;
            return Ok(Some(Self {
                mapping,
                indices,
                values,
            }));
        }
        Ok(None)
    }

    fn lookup(&self, at: [usize; 4]) -> Result<(u32, [f32; N])> {
        let i = at[self.mapping];
        let index = match &self.indices {
            Some(indices) => *indices.get(i).ok_or(Error::Input)? as u32,
            None => i as u32,
        };
        let data = self
            .values
            .as_chunks::<N>()
            .0
            .get(index as usize)
            .ok_or(Error::Input)?;
        Ok((index, *data))
    }
}

pub(super) struct Mesh<'a> {
    positions: Cow<'a, [f32]>,
    faces: Cow<'a, [i32]>,
    normals: Option<Layer<'a, 3>>,
    uv: Option<Layer<'a, 2>>,
    colors: Option<Layer<'a, 4>>,
    materials: Option<Cow<'a, [i32]>>,
}

pub(super) struct Instance<'a> {
    pub transform: Transform,
    pub palette: &'a [u32],
    pub name: &'a str,
    pub skin: Skin,
    pub rigid: Option<u32>,
}

impl<'a> Mesh<'a> {
    pub fn new(node: &'a Node) -> Result<Self> {
        Ok(Self {
            positions: node.require("Vertices")?.floats()?,
            faces: node.require("PolygonVertexIndex")?.ints()?,
            normals: Layer::new(node, "LayerElementNormal", "Normals")?,
            uv: Layer::new(node, "LayerElementUV", "UV")?,
            colors: Layer::new(node, "LayerElementColor", "Colors")?,
            materials: node
                .get("LayerElementMaterial")
                .and_then(|v| v.get("Materials"))
                .map(Node::ints)
                .transpose()?,
        })
    }

    pub fn points(&self) -> usize {
        self.positions.len() / 3
    }

    pub fn emit(
        &self,
        scene: &mut Scene,
        instance: Instance<'_>,
        shapes: &mut Shapes<'_>,
    ) -> Result<()> {
        let Instance {
            transform,
            palette,
            name,
            skin,
            rigid,
        } = instance;
        let (positions, tail) = self.positions.as_chunks::<3>();
        if !tail.is_empty() {
            return Err(Error::Input);
        }
        let mut unique = HashMap::with_capacity(self.faces.len().min(positions.len()).min(1 << 20));
        let mut polygon = Vec::with_capacity(8);
        let mut face = 0;
        let mut active = 0;
        for (corner, &id) in self.faces.iter().enumerate() {
            let v = if id < 0 { !id } else { id } as usize;
            let p = *positions.get(v).ok_or(Error::Input)?;
            let at = [v, corner, face, 0];
            let (n, normal) = self
                .normals
                .as_ref()
                .map(|l| l.lookup(at))
                .transpose()?
                .unwrap_or_default();
            let (t, uv) = self
                .uv
                .as_ref()
                .map(|l| l.lookup(at))
                .transpose()?
                .unwrap_or((0, [0., 1.]));
            let (c, rgba) = self
                .colors
                .as_ref()
                .map(|l| l.lookup(at))
                .transpose()?
                .unwrap_or((0, [1.; 4]));
            let index = match unique.entry([v as u32, n, t, c]) {
                Entry::Occupied(e) => *e.get(),
                Entry::Vacant(e) => {
                    let direction = if self.normals.is_some() {
                        transform.normal(normal)
                    } else {
                        Vec3::ZERO
                    };
                    let len = length_squared(direction);
                    let scale = if len > 0. { len.sqrt().recip() } else { 0. };
                    let normal = direction * scale;
                    if !normal.is_finite() {
                        return Err(Error::Input);
                    }
                    let vertex = scene.push(Vertex {
                        position: transform.point(p).to_array(),
                        normal: snorm(normal, 0.),
                        color: color(rgba),
                        uv: [uv[0], 1. - uv[1]],
                    })?;
                    skin.emit(scene, v, vertex, rigid)?;
                    shapes.vertex(v, scale);
                    *e.insert(vertex)
                }
            };
            polygon.push(index);
            if id < 0 {
                let mat = match self.materials.as_deref() {
                    None => 0,
                    Some([one]) => *one,
                    Some(all) => *all.get(face).ok_or(Error::Input)?,
                };
                let material = palette.get(mat as usize).copied().unwrap_or(0);
                if active != material {
                    scene.end(active, name, "")?;
                    active = material;
                }
                if transform.mirrored {
                    polygon.reverse();
                }
                scene.face(&polygon)?;
                polygon.clear();
                face += 1;
            }
        }
        if !polygon.is_empty() {
            return Err(Error::Input);
        }
        scene.end(active, name, "")
    }
}
