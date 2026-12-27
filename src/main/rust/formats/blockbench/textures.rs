use crate::formats::cuboid::{flag, number};
use crate::formats::json::*;
use crate::formats::material::{Material, PACKED, Texture, UNLIT};
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::Vec2;
use std::collections::HashMap;

pub(super) struct Textures<'a> {
    definitions: &'a [Value],
    lookup: HashMap<&'a str, usize>,
    materials: Vec<Option<u32>>,
    pub extent: Vec2,
    default: u32,
}

impl<'a> Textures<'a> {
    pub fn new(root: &'a Value, scene: &mut Scene) -> Result<Self> {
        let definitions = root.list("textures")?;
        let extent = root.get("resolution").map_or(Vec2::splat(16.), |r| {
            Vec2::new(number(r, "width", 16.), number(r, "height", 16.))
        });
        if extent.min_element() <= 0. {
            return Err(Error::Input);
        }
        let mut lookup = HashMap::new();
        for (i, v) in definitions.iter().enumerate() {
            if let Some(uuid) = v.text("uuid") {
                lookup.entry(uuid).or_insert(i);
            }
        }
        Ok(Self {
            definitions,
            lookup,
            materials: vec![None; definitions.len()],
            extent,
            default: scene.material(u32::MAX, false),
        })
    }

    pub fn material(&mut self, scene: &mut Scene, face: Option<&Value>) -> Result<u32> {
        let Some(key) = face.and_then(|v| v.get("texture")) else {
            return Ok(self.default);
        };
        let index = key
            .as_str()
            .and_then(|s| s.parse().ok().or_else(|| self.lookup.get(s).copied()))
            .or_else(|| key.unsigned().ok().map(|n| n as usize));
        let Some(index) = index.filter(|&i| i < self.definitions.len()) else {
            return Ok(self.default);
        };
        if let Some(id) = self.materials[index] {
            return Ok(id);
        }
        let info = &self.definitions[index];
        let name = info.text("name").unwrap_or_default();
        let path = info
            .text("relative_path")
            .filter(|s| !s.trim().is_empty())
            .unwrap_or(name);
        let id = scene.material(u32::MAX, false);
        let mut material = Material::tint(u32::MAX, false);
        material.name = scene.label(name)?;
        material.cutoff = 0.1;
        material.alpha = if info.text("render_mode") == Some("translucent") {
            2
        } else {
            1
        };
        material.flags = if flag(info, "emissive", false) {
            UNLIT
        } else {
            PACKED
        };
        let embedded = info.text("source").filter(|uri| uri.starts_with("data:"));
        if embedded.is_some() || !path.trim().is_empty() {
            let mut texture = Texture::direct(scene.label(path)?);
            texture.sampler = 256 | (2 << 6);
            if let Some(uri) = embedded {
                texture.bytes = scene.embed(data_url(uri)?.into())?;
                texture.external = 2;
            }
            scene.textures.push(texture);
            material.texture = scene.textures.len() as u32;
        }
        scene.materials[id as usize] = material;
        self.materials[index] = Some(id);
        Ok(id)
    }
}
