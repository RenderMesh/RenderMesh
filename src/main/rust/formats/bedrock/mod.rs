use crate::formats::cuboid::transform::{around, pivot, translate, zyx};
use crate::formats::cuboid::{self, Boxes, UNIT, flag, number, vector};
use crate::formats::json::*;
use crate::formats::resources::{Requests, Resources};
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::{Mat4, Vec2, Vec3};
use sonic_rs::JsonValueMutTrait;
use std::collections::{HashMap, HashSet};

mod animation;
mod cube;
pub mod palette;

struct Geometry {
    bones: Vec<Value>,
    indices: HashMap<String, usize>,
    extent: Vec2,
}

fn entry(document: &Value, id: Option<&str>) -> Option<(String, Value)> {
    document
        .as_object()?
        .iter()
        .find(|(key, _)| match id {
            Some(id) => key.split(':').next() == Some(id),
            None => key.starts_with("geometry."),
        })
        .map(|(key, v)| (key.to_owned(), v.clone()))
}

fn layers(
    root: &Value,
    files: &Resources<'_>,
    pending: &mut Option<(String, String)>,
) -> Result<Vec<Value>> {
    if let Some(first) = root.list("minecraft:geometry")?.first() {
        return Ok(vec![first.clone()]);
    }
    let mut doc = root.clone();
    let mut next = entry(&doc, None).ok_or(Error::Input)?;
    let mut visited = HashSet::new();
    let mut layers = Vec::new();
    loop {
        let (key, layer) = next;
        layers.push(layer);
        let Some((_, id)) = key.split_once(':').filter(|(_, p)| !p.is_empty()) else {
            break;
        };
        let stem = id.strip_prefix("geometry.").ok_or(Error::Input)?;
        if id.contains(['/', '\\', '\0', ':'])
            || !visited.insert(id.to_owned())
            || visited.len() >= 64
        {
            return Err(Error::Input);
        }
        if let Some(local) = entry(&doc, Some(id)) {
            next = local;
            continue;
        }
        let full = format!("{id}.geo.json");
        let short = format!("{stem}.geo.json");
        let Some(bytes) = files
            .documents
            .get(full.as_str())
            .or_else(|| files.documents.get(short.as_str()))
        else {
            if !files.images.contains(short.as_str()) {
                *pending = Some((full, short));
            }
            break;
        };
        doc = relaxed(bytes)?;
        let modern = doc.list("minecraft:geometry")?;
        if !modern.is_empty() {
            let found = modern
                .iter()
                .find(|v| v.get("description").and_then(|d| d.text("identifier")) == Some(id))
                .or({
                    if let [only] = modern {
                        Some(only)
                    } else {
                        None
                    }
                })
                .ok_or(Error::Input)?;
            layers.push(found.clone());
            break;
        }
        let Some(remote) = entry(&doc, Some(id)) else {
            break;
        };
        next = remote;
    }
    Ok(layers)
}

impl Geometry {
    fn merge(layers: Vec<Value>) -> Result<Self> {
        let mut bones: Vec<Value> = Vec::new();
        let mut indices: HashMap<String, usize> = HashMap::new();
        let mut extent = Vec2::splat(64.);
        for layer in layers.iter().rev() {
            let desc = layer.get("description").unwrap_or(layer);
            extent.x = number(
                desc,
                "texture_width",
                number(desc, "texturewidth", extent.x),
            );
            extent.y = number(
                desc,
                "texture_height",
                number(desc, "textureheight", extent.y),
            );
            for bone in layer.list("bones")? {
                let key = bone.text("name").ok_or(Error::Input)?.to_lowercase();
                if let Some(&index) = indices.get(&key) {
                    if flag(bone, "reset", false) {
                        bones[index] = bone.clone();
                    } else {
                        let inherited = bones[index].as_object_mut().ok_or(Error::Input)?;
                        for (key, value) in bone.as_object().ok_or(Error::Input)? {
                            inherited.insert(key, value.clone());
                        }
                    }
                } else {
                    if bones.len() > u16::MAX as usize {
                        return Err(Error::Capacity);
                    }
                    indices.insert(key, bones.len());
                    bones.push(bone.clone());
                }
            }
        }
        if extent.min_element() <= 0. {
            return Err(Error::Input);
        }
        Ok(Self {
            bones,
            indices,
            extent,
        })
    }

    fn transforms(&self, rotations: &[Vec3]) -> Result<Vec<(Mat4, i32)>> {
        let mut result = vec![(Mat4::IDENTITY, -1); self.bones.len()];
        let mut resolved = vec![false; self.bones.len()];
        let mut chain = Vec::new();
        for start in 0..self.bones.len() {
            let mut index = start;
            while !resolved[index] {
                if chain.len() >= 256 {
                    return Err(Error::Input);
                }
                chain.push(index);
                let Some(name) = self.bones[index].text("parent") else {
                    break;
                };
                let parent = *self.indices.get(&name.to_lowercase()).ok_or(Error::Input)?;
                result[index].1 = parent as i32;
                index = parent;
            }
            while let Some(i) = chain.pop() {
                let parent = result[i].1;
                let rest = if parent < 0 {
                    Mat4::from_scale(Vec3::splat(UNIT))
                } else {
                    result[parent as usize].0
                };
                result[i].0 = around(rest, vector(&self.bones[i], "pivot")?, rotations[i]);
                resolved[i] = true;
            }
        }
        Ok(result)
    }

    fn build(&self, id: &str, files: &Resources<'_>, scene: &mut Scene) -> Result<Vec<Vec3>> {
        let rotations = self
            .bones
            .iter()
            .map(|bone| vector(bone, "rotation"))
            .collect::<Result<Vec<_>>>()?;
        let transforms = self.transforms(&rotations)?;
        let mut boxes = Boxes::default();
        scene.material(u32::MAX, false);
        for (bone, (world, parent)) in self.bones.iter().zip(transforms) {
            let name = bone.text("name").ok_or(Error::Input)?;
            let joint = cuboid::bone(scene, name, parent, pivot(world, vector(bone, "pivot")?))?;
            if let Some(points) = bone.get("locators") {
                for (key, point) in points.as_object().ok_or(Error::Input)? {
                    let rest = if point.is_array() {
                        pivot(world, cuboid::vec3(point)?)
                    } else {
                        zyx(
                            pivot(world, vector(point, "offset")?),
                            vector(point, "rotation")?,
                        )
                    };
                    cuboid::locator(scene, key, joint, rest)?;
                }
            }
            if flag(bone, "neverRender", false) {
                continue;
            }
            for sprite in bone.list("texture_meshes")? {
                let key = format!("binding/{}", sprite_name(sprite, id));
                let bytes = files.documents.get(key.as_str()).ok_or(Error::Input)?;
                let material = u32::from_le_bytes((*bytes).try_into().map_err(|_| Error::Layout)?);
                if material as usize > scene.materials.len() {
                    return Err(Error::Input);
                }
                if material as usize == scene.materials.len() {
                    scene.material(u32::MAX, false);
                }
                let pixels = files
                    .documents
                    .get(format!("sprite/{material}").as_str())
                    .ok_or(Error::Input)?;
                let mut matrix = zyx(
                    translate(world, vector(sprite, "position")?),
                    vector(sprite, "rotation")?,
                );
                if let Some(scale) = sprite.get("scale") {
                    let v = cuboid::vec3(scale)?;
                    matrix.x_axis *= v.x;
                    matrix.y_axis *= v.y;
                    matrix.z_axis *= v.z;
                }
                let shift = Vec3::new(-8., -8., 0.) - vector(sprite, "local_pivot")?;
                boxes.sprite(
                    scene,
                    translate(matrix, shift),
                    material,
                    joint,
                    flag(sprite, "use_pixel_depth", true),
                    pixels,
                )?;
            }
            for cube in bone.list("cubes")? {
                cube::draw(&mut boxes, scene, self.extent, bone, cube, joint, world)?;
            }
        }
        boxes.finish(scene)?;
        Ok(rotations)
    }
}

fn sprite_name<'a>(sprite: &'a Value, id: &'a str) -> &'a str {
    match sprite.text("texture") {
        None | Some("default") => id,
        Some(name) => name,
    }
}

fn stem<'a>(files: &Resources<'a>) -> Result<&'a str> {
    let id = std::str::from_utf8(files.documents.get("").ok_or(Error::Input)?)
        .map_err(|_| Error::Input)?;
    if id.contains(['/', '\\', '\0', ':']) {
        return Err(Error::Input);
    }
    Ok(id)
}

pub fn dependencies(data: &[u8], files: Resources<'_>, out: &mut Requests<'_>) -> Result<()> {
    let root = relaxed(data)?;
    let mut pending = None;
    let layers = layers(&root, &files, &mut pending)?;
    if let Some((full, short)) = pending {
        out.document(&full, 1)?;
        return out.document(&short, 0);
    }
    let model = Geometry::merge(layers)?;
    let id = stem(&files)?;
    if !model.bones.is_empty() && root.get("animations").is_none() {
        out.path(1, 0, &format!("{id}.animation.json"))?;
    }
    let mut names = Vec::new();
    let mut seen = HashSet::new();
    let mut sprite = false;
    for bone in &model.bones {
        let meshes = bone.list("texture_meshes")?;
        sprite |= !meshes.is_empty();
        if flag(bone, "neverRender", false) {
            continue;
        }
        for mesh in meshes {
            let name = sprite_name(mesh, id);
            if name.contains(['/', '\\', '\0', ':']) {
                return Err(Error::Input);
            }
            if seen.insert(name) {
                names.push(name);
            }
        }
    }
    out.path(if sprite { 4 } else { 3 }, 0, id)?;
    for name in names {
        out.path(5, 0, name)?;
    }
    Ok(())
}

pub fn decode(data: &[u8], files: Resources<'_>, scene: &mut Scene) -> Result<()> {
    let root = relaxed(data)?;
    let id = stem(&files)?;
    let mut pending = None;
    let model = Geometry::merge(layers(&root, &files, &mut pending)?)?;
    if pending.is_some() {
        return Err(Error::Input);
    }
    let rotations = model.build(id, &files, scene)?;
    let external;
    let doc = if root.get("animations").is_none()
        && let Some(bytes) = files.documents.get(format!("{id}.animation.json").as_str())
    {
        external = relaxed(bytes)?;
        &external
    } else {
        &root
    };
    if let Some(clips) = doc.get("animations") {
        animation::compile(clips, &model.indices, &rotations, scene)?;
    }
    Ok(())
}
