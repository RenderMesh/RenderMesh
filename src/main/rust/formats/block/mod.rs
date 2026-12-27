mod elements;
use crate::formats::binary::Reader;
use crate::formats::cuboid::{self, Boxes, UNIT, flag};
use crate::formats::json::*;
use crate::formats::material::{Material, PACKED, Texture};
use crate::formats::resources::{Requests, Resources};
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::{Mat4, Vec3};
use std::collections::{BTreeMap, BTreeSet, HashMap};

fn paths(id: &str, qualified: bool, folder: &str, suffix: &str) -> Result<String> {
    if id.is_empty() || id.contains('\0') {
        return Err(Error::Input);
    }
    let (namespace, file) = id.split_once(':').unwrap_or(("minecraft", id));
    if qualified {
        return Ok(format!("{namespace}:{folder}/{file}{suffix}"));
    }
    let tail = file.rsplit('/').next().ok_or(Error::Input)?;
    Ok(format!(
        "{folder}/{file}{suffix}\0{file}{suffix}\0{tail}{suffix}"
    ))
}

fn local(id: &str) -> &str {
    id.strip_prefix("minecraft:").unwrap_or(id)
}

pub fn dependencies(data: &[u8], name: &str, out: &mut Requests<'_>) -> Result<()> {
    let root = relaxed(data)?;
    if root
        .as_object()
        .ok_or(Error::Input)?
        .iter()
        .any(|(k, _)| k == "minecraft:geometry" || k.starts_with("geometry."))
    {
        return out.path(3, 0, "");
    }
    let Some(parent) = root.text("parent") else {
        return Ok(());
    };
    if matches!(local(parent), "builtin/generated" | "item/generated") {
        out.path(4, 0, "")?;
    }
    if !local(parent).starts_with("builtin/") {
        let files = paths(parent, name.contains(':'), "models", ".json")?;
        let mut candidates = files.split('\0');
        while let Some(path) = candidates.next() {
            out.document(path, candidates.clone().count())?;
        }
    }
    Ok(())
}

#[derive(Clone, Eq, PartialEq, Hash)]
struct Sprite {
    id: String,
    blend: bool,
}

impl Sprite {
    fn new(id: &str, blend: bool) -> Result<Self> {
        if id.trim().is_empty() || id == "#" || id.contains('\0') {
            return Err(Error::Input);
        }
        Ok(Self {
            id: id.to_owned(),
            blend,
        })
    }
}

#[derive(Default)]
struct Definition {
    qualified: bool,
    parents: Vec<String>,
    textures: BTreeMap<String, Sprite>,
    resolved: BTreeMap<String, Sprite>,
    slots: BTreeSet<String>,
    materials: HashMap<Sprite, u32>,
    builtin: Option<String>,
    ambient: Option<bool>,
    light: Option<u32>,
    elements: Option<Value>,
    display: bool,
    missing: Option<String>,
}

fn string<'a>(input: &mut Reader<'a>) -> Result<&'a str> {
    let size = input.u32()? as usize;
    std::str::from_utf8(input.slice(size)?).map_err(|_| Error::Input)
}

impl Definition {
    fn load(data: &[u8], resources: &Resources<'_>, mut scene: Option<&mut Scene>) -> Result<Self> {
        let mut options = Reader::new(resources.documents.get("").ok_or(Error::Input)?);
        let mut model = Self {
            qualified: options.u32()? != 0,
            ..Self::default()
        };
        while options.remaining() > 0 {
            let slot = string(&mut options)?;
            let sprite = Sprite::new(string(&mut options)?, options.u32()? != 0)?;
            model.textures.insert(slot.to_owned(), sprite);
        }
        let mut root = relaxed(data)?;
        loop {
            if model.elements.is_none()
                && let Some(elements) = root.get("elements")
            {
                elements.values()?;
                model.elements = Some(elements.clone());
            }
            if model.ambient.is_none() && root.get("ambientocclusion").is_some() {
                model.ambient = Some(flag(&root, "ambientocclusion", false));
            }
            if model.light.is_none()
                && let Some(light) = root.text("gui_light")
            {
                model.light = Some(if light.eq_ignore_ascii_case("front") {
                    0
                } else if light.eq_ignore_ascii_case("side") {
                    1
                } else {
                    return Err(Error::Input);
                });
            }
            if let Some(display) = root.get("display") {
                model.display |= !display.as_object().ok_or(Error::Input)?.is_empty();
                if let Some(dst) = scene.as_deref_mut() {
                    cuboid::display(dst, &root)?;
                }
            }
            if let Some(textures) = root.get("textures") {
                for (slot, entry) in textures.as_object().ok_or(Error::Input)? {
                    if model.textures.contains_key(slot) {
                        continue;
                    }
                    let texture = if let Some(id) = entry.as_str() {
                        Sprite::new(id, false)?
                    } else {
                        Sprite::new(
                            entry.text("sprite").ok_or(Error::Input)?,
                            flag(entry, "force_translucent", false),
                        )?
                    };
                    model.textures.insert(slot.to_owned(), texture);
                }
            }
            let Some(parent) = root.text("parent") else {
                break;
            };
            if model.parents.len() >= 127 || model.parents.iter().any(|s| s == parent) {
                return Err(Error::Input);
            }
            model.parents.push(parent.to_owned());
            let id = local(parent);
            if id.starts_with("builtin/") {
                model.builtin = Some(id.to_owned());
                break;
            }
            let paths = paths(parent, model.qualified, "models", ".json")?;
            let Some(bytes) = paths.split('\0').find_map(|p| resources.documents.get(p)) else {
                if id == "item/generated" {
                    model.builtin = Some("builtin/generated".into());
                } else {
                    model.missing = Some(parent.to_owned());
                }
                break;
            };
            root = relaxed(bytes)?;
        }
        if model.elements.is_none()
            && model.builtin.is_none()
            && model.textures.is_empty()
            && !model.display
            && model.ambient.is_none()
            && model.light.is_none()
        {
            return Err(Error::Input);
        }
        Ok(model)
    }

    fn resolve(&mut self, key: &str) -> Result<Option<Sprite>> {
        if let Some(sprite) = self.resolved.get(key) {
            return Ok(Some(sprite.clone()));
        }
        let mut slot = key;
        let mut blend = false;
        for _ in 0..=self.textures.len() {
            let Some(texture) = self.textures.get(slot) else {
                self.slots.insert(slot.to_owned());
                return Ok(None);
            };
            blend |= texture.blend;
            let Some(next) = texture.id.strip_prefix('#') else {
                let sprite = Sprite::new(&texture.id, blend)?;
                self.resolved.insert(key.to_owned(), sprite.clone());
                return Ok(Some(sprite));
            };
            if next == slot {
                self.slots.insert(slot.to_owned());
                return Ok(None);
            }
            slot = next;
        }
        Err(Error::Input)
    }

    fn generated(&self) -> bool {
        self.elements.is_none() && self.builtin.as_deref() == Some("builtin/generated")
    }

    fn layer(&mut self, id: usize) -> Result<Option<Sprite>> {
        let slot = format!("layer{id}");
        if id != 0 && !self.textures.contains_key(&slot) {
            return Ok(None);
        }
        self.resolve(&slot)
    }

    fn material(&mut self, scene: &mut Scene, key: &str) -> Result<u32> {
        let sprite = if let Some(k) = key.strip_prefix('#') {
            self.resolve(k)?
        } else {
            None
        };
        self.load_material(scene, sprite.unwrap_or(Sprite::new(key, false)?))
    }

    fn load_material(&mut self, scene: &mut Scene, sprite: Sprite) -> Result<u32> {
        if let Some(&id) = self.materials.get(&sprite) {
            return Ok(id);
        }
        let mut material = Material::tint(u32::MAX, false);
        material.name = scene.label(&sprite.id)?;
        if !sprite.id.starts_with('#') {
            material.alpha = if sprite.blend { 2 } else { 1 };
            material.flags = PACKED;
            let candidates = paths(&sprite.id, self.qualified, "textures", ".png")?;
            let mut texture = Texture::direct(scene.label(&candidates)?);
            texture.sampler = 256 | (2 << 6);
            texture.external = 3;
            scene.textures.push(texture);
            material.texture = scene.textures.len() as u32;
        }
        let id = scene.materials.len() as u32;
        scene.materials.push(material);
        self.materials.insert(sprite, id);
        Ok(id)
    }
}

pub fn layers(data: &[u8], resources: Resources<'_>, out: &mut Requests<'_>) -> Result<()> {
    let mut model = Definition::load(data, &resources, None)?;
    if model.generated() {
        for i in 0..model.textures.len().max(1) {
            let Some(sprite) = model.layer(i)? else { break };
            out.path(
                1,
                0,
                &paths(&sprite.id, model.qualified, "textures", ".png")?,
            )?;
        }
    }
    Ok(())
}

pub fn decode(data: &[u8], resources: Resources<'_>, scene: &mut Scene) -> Result<()> {
    let mut model = Definition::load(data, &resources, Some(scene))?;
    if let Some(parent) = &model.missing {
        scene.report(2, &format!("Missing parent model {parent}"))?;
    }
    let mut boxes = Boxes::default();
    if model.generated() {
        for i in 0..model.textures.len().max(1) {
            let Some(sprite) = model.layer(i)? else { break };
            let key = paths(&sprite.id, model.qualified, "textures", ".png")?;
            let Some(image) = resources.documents.get(key.as_str()) else {
                scene.report(2, &format!("Missing generated sprite {}", sprite.id))?;
                break;
            };
            let transform = Mat4::from_scale_rotation_translation(
                Vec3::new(UNIT, UNIT, UNIT * (1. + i as f32 * 0.02)),
                glam::Quat::IDENTITY,
                Vec3::new(0., 0., 0.5),
            );
            let id = model.load_material(scene, sprite)?;
            boxes.sprite(scene, transform, id, -1, true, image)?;
        }
    } else if let Some(elements) = model.elements.clone() {
        elements::read(&elements, &mut model, scene, &mut boxes)?;
    }
    boxes.finish(scene)?;
    model.write(scene)
}

fn label(scene: &mut Scene, text: &str) -> Result<()> {
    let name = scene.label(text)?;
    scene.document.extend([name.start, name.length]);
    Ok(())
}

impl Definition {
    fn write(mut self, scene: &mut Scene) -> Result<()> {
        for slot in self.textures.keys().cloned().collect::<Vec<_>>() {
            self.resolve(&slot)?;
        }
        let particle = if let Some(sprite) = self.resolved.get("particle") {
            self.load_material(scene, sprite.clone())? + 1
        } else {
            0
        };
        let kind = if self.elements.is_some() {
            0
        } else if self.generated() {
            1
        } else if self.builtin.is_some() {
            4
        } else if self.display || self.light.is_some() {
            3
        } else {
            2
        };
        scene.document_only = true;
        scene.document.insert(0, scene.document.len() as u32 / 17);
        scene.document.extend([
            kind,
            u32::from(self.ambient.unwrap_or(true)),
            self.light.unwrap_or(1),
            particle,
        ]);
        label(scene, self.builtin.as_deref().unwrap_or_default())?;
        scene.document.push(self.parents.len() as u32);
        for id in self.parents {
            label(scene, &id)?;
        }
        for table in [self.textures, self.resolved] {
            scene.document.push(table.len() as u32);
            for (key, texture) in table {
                label(scene, &key)?;
                label(scene, &texture.id)?;
                scene.document.push(u32::from(texture.blend));
            }
        }
        scene.document.push(self.slots.len() as u32);
        for slot in self.slots {
            label(scene, &slot)?;
        }
        Ok(())
    }
}
