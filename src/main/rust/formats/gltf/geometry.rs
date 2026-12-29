use super::accessor::Attribute;
use super::compressed::Draco;
use super::document::Document;
use super::materials::{Materials, Usage};
use super::morphs::Delta;
use super::topology::Assembly;
use super::vertices::Fields;
use super::weights::{Binding, Weights};
use crate::formats::json::*;
use crate::formats::scene::Scene;
use crate::formats::transform::Transform;
use crate::schema::{Error, Result};
use std::collections::HashMap;
use std::ops::{Range, RangeInclusive};

pub(super) struct Source<'a, 'src> {
    document: &'a Document<'src>,
    draco: Option<&'a Draco>,
    pub attributes: &'a Value,
    count: u32,
}

impl<'a> Source<'a, '_> {
    fn field(&self, id: usize) -> Result<Attribute<'a>> {
        if let Some(field) = self.draco.and_then(|d| d.field(id)) {
            field
        } else {
            self.document.accessor(id)
        }
    }
    pub fn attribute(
        &self,
        name: &str,
        width: RangeInclusive<u32>,
    ) -> Result<Option<Attribute<'a>>> {
        self.attributes
            .index_of(name)?
            .map(|id| self.field(id)?.checked(self.count, width))
            .transpose()
    }

    fn stream(
        &self,
        usage: Usage,
        targets: &[Target],
        binding: Option<Binding>,
        remap: Range<usize>,
    ) -> Result<Stream<'a>> {
        let positions = self.attribute("POSITION", 3..=3)?.ok_or(Error::Input)?;
        let normals = self.attribute("NORMAL", 3..=3)?;
        let tangents = if normals.is_some() {
            self.attribute("TANGENT", 4..=4)?
        } else {
            None
        };
        let colors = if usage.toon {
            None
        } else {
            self.attribute("COLOR_0", 3..=4)?
        };
        let uv = match usage.primary {
            0 => self.attribute("TEXCOORD_0", 2..=2)?,
            index => self.attribute(&format!("TEXCOORD_{index}"), 2..=2)?,
        };
        if usage.required && uv.is_none() {
            return Err(Error::Input);
        }
        let secondary = match usage.secondary {
            Some(index) => Some(
                self.attribute(&format!("TEXCOORD_{index}"), 2..=2)?
                    .ok_or(Error::Input)?,
            ),
            None => None,
        };
        let weights = binding.map(|skin| Weights::load(self, skin)).transpose()?;
        let read = |id: Option<usize>| {
            id.map(|i| self.document.accessor(i)?.checked(self.count, 3..=3))
                .transpose()
        };
        let mut deltas = Vec::with_capacity(targets.len());
        for &[p, n, t] in targets {
            deltas.push(Delta {
                position: read(p)?,
                normal: read(n)?,
                tangent: read(t)?,
            });
        }
        Ok(Stream {
            fields: Fields {
                positions,
                uv,
                normals,
                tangents,
                colors,
                secondary,
            },
            weights,
            deltas,
            remap,
        })
    }
}

type Target = [Option<usize>; 3];

#[derive(Hash, PartialEq, Eq)]
struct Key<'a> {
    attributes: Vec<(&'a str, u32)>,
    compressed: Option<usize>,
    primary: u32,
    secondary: Option<u32>,
    targets: Vec<Target>,
}

struct Stream<'a> {
    fields: Fields<'a>,
    weights: Option<Weights<'a>>,
    deltas: Vec<Delta<'a>>,
    remap: Range<usize>,
}

pub(super) struct Geometry<'a, 'src> {
    pub doc: &'a Document<'src>,
    pub materials: Materials,
    pub assembly: Assembly,
    pub remap: Vec<u32>,
}

impl Geometry<'_, '_> {
    pub fn emit(
        &mut self,
        scene: &mut Scene,
        id: usize,
        transform: Transform,
        binding: Option<Binding>,
        node: Option<&Value>,
    ) -> Result<()> {
        let mesh = self.doc.root.entry("meshes", id)?;
        let label = node
            .and_then(|v| v.text("name"))
            .or_else(|| mesh.text("name"))
            .unwrap_or_default();
        let primitives = mesh.required("primitives")?.values()?;
        let mesh_start = scene.vertices.len() as u32;
        let mut keys = HashMap::new();
        let mut streams = Vec::new();
        let mut total = 0usize;
        for (slot, primitive) in primitives.iter().enumerate() {
            let draco = self.doc.compressed(id, slot, primitive)?;
            let attributes = primitive.required("attributes")?;
            let usage = self
                .materials
                .select(self.doc, scene, primitive, &transform)?;
            let mut names = Vec::new();
            for (name, id) in attributes.as_object().ok_or(Error::Input)? {
                if !usage.toon || name != "COLOR_0" {
                    let id = id.unsigned()?;
                    if primitives.len() > 1 {
                        names.push((name, id));
                    }
                }
            }
            names.sort_unstable();
            let mut targets = Vec::new();
            for shape in primitive.list("targets")? {
                targets.push([
                    shape.index_of("POSITION")?,
                    shape.index_of("NORMAL")?,
                    shape.index_of("TANGENT")?,
                ]);
            }
            let key = Key {
                attributes: names,
                compressed: draco.map(|_| slot),
                primary: usage.primary,
                secondary: usage.secondary,
                targets,
            };
            let index = if let Some(&existing) = keys.get(&key) {
                existing
            } else {
                let count = self.doc.layout(attributes.id("POSITION")?)?.count;
                let start = total;
                total = total.checked_add(count as usize).ok_or(Error::Capacity)?;
                if total > i32::MAX as usize / size_of::<crate::schema::Vertex>() {
                    return Err(Error::Capacity);
                }
                let source = Source {
                    document: self.doc,
                    draco,
                    attributes,
                    count,
                };
                let stream = source.stream(usage, &key.targets, binding, start..total)?;
                if self.remap.len() < total {
                    self.remap.resize(total, 0);
                }
                let idx = streams.len();
                streams.push(stream);
                if primitives.len() > 1 {
                    keys.insert(key, idx);
                }
                idx
            };
            let stream = &streams[index];
            let (indices, mode) = if let Some(packed) = draco {
                (Some(packed.indices()?), 4)
            } else {
                (
                    primitive
                        .index_of("indices")?
                        .map(|id| self.doc.accessor(id))
                        .transpose()?,
                    primitive.uint("mode", 4)?,
                )
            };
            let first = scene.vertices.len();
            let topology = self.assembly.expand(
                indices,
                &mut self.remap[stream.remap.clone()],
                mode,
                transform.mirrored,
                first,
                mesh_start,
            )?;
            let order = &self.assembly.order;
            if !order.is_empty() {
                stream.fields.emit(scene, &transform, order)?;
                if let Some(weights) = &stream.weights {
                    weights.emit(&mut scene.rig, first, order)?;
                }
            }
            scene.indexed(topology, &self.assembly.corners)?;
            scene.end(usage.material, label, "")?;
        }
        let count = streams.first().map_or(0, |s| s.deltas.len());
        if streams.iter().any(|s| s.deltas.len() != count) {
            return Err(Error::Input);
        }
        if count == 0 {
            return Ok(());
        }
        let defaults = node
            .and_then(|n| n.get("weights"))
            .or_else(|| mesh.get("weights"))
            .map(Json::values)
            .transpose()?;
        if defaults.is_some_and(|v| v.len() != count) {
            return Err(Error::Input);
        }
        let names = mesh
            .get("extras")
            .and_then(|v| v.get("targetNames"))
            .and_then(|n| n.as_array());
        for target in 0..count {
            for stream in &streams {
                stream.deltas[target].emit(
                    &mut scene.rig,
                    &transform,
                    &self.remap[stream.remap.clone()],
                    mesh_start,
                    &stream.fields,
                )?;
            }
            let name = match names.and_then(|a| a.get(target)).and_then(|v| v.as_str()) {
                Some(value) => scene.label(value)?,
                None => scene.label(&format!("morph_{}", scene.rig.targets.len()))?,
            };
            let weight = defaults.map_or(Ok(0.0), |v| v[target].number())?;
            scene.rig.end(name, weight);
        }
        Ok(())
    }
}
