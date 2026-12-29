use super::{
    archive::Archive,
    layers,
    xml::{Node, Rows, vector},
};
use crate::formats::material::{Material, Texture, layers as pbr};
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use std::collections::HashMap;

#[derive(Default)]
pub(super) struct Group {
    pub material: u32,
    pub palette: Option<Vec<u32>>,
    pub colors: Option<Vec<u32>>,
    pub uv: Option<Vec<[f32; 2]>>,
    pub base: bool,
}

impl Group {
    fn sample<T: Copy>(values: Option<&[T]>, slot: i32) -> Result<Option<T>> {
        values
            .map(|v| v.get(slot as usize).copied().ok_or(Error::Input))
            .transpose()
    }
    pub fn material(g: Option<&Self>, i: i32) -> Result<u32> {
        Ok(Self::sample(g.and_then(|s| s.palette.as_deref()), i)?
            .unwrap_or_else(|| g.map_or(0, |s| s.material)))
    }
    pub fn color(g: Option<&Self>, i: i32, default: u32) -> Result<u32> {
        Ok(Self::sample(g.and_then(|s| s.colors.as_deref()), i)?.unwrap_or(default))
    }
    pub fn uv(g: Option<&Self>, i: i32) -> Result<Option<[f32; 2]>> {
        Self::sample(g.and_then(|s| s.uv.as_deref()), i)
    }
}

fn color(text: &str) -> Result<u32> {
    let s = text.strip_prefix('#').unwrap_or(text);
    if !matches!(s.len(), 6 | 8) || !s.bytes().all(|c| c.is_ascii_hexdigit()) {
        return Err(Error::Input);
    }
    let rgb = u32::from_str_radix(s, 16).map_err(|_| Error::Input)?;
    Ok(if s.len() == 6 { (rgb << 8) | 255 } else { rgb }.swap_bytes())
}

fn finish(
    scene: &mut Scene,
    mat: &mut Material,
    metal: f32,
    rough: f32,
    display: &Node,
    maps: Option<[u32; 2]>,
) -> Result<()> {
    let mut ior = 1.5;
    let mut tint = [1.; 3];
    let mut depth = 0.;
    let mut attenuation = [1.; 3];
    if &*display.tag == "translucent" {
        let absorption = vector::<3>(display.attr("attenuation"))?;
        let indices = match display.attr("refractiveindex") {
            "" => [1.; 3],
            text => vector(text)?,
        };
        if absorption.iter().any(|&x| x < 0.) || indices.iter().any(|&x| x < 1.) {
            return Err(Error::Input);
        }
        ior = indices.into_iter().fold(1., f32::max);
        if ior != 1. {
            let peak = (ior - 1.) / (ior + 1.);
            tint = indices.map(|v| {
                let r = ((v - 1.) / (v + 1.)) / peak;
                r * r
            });
        }
        depth = absorption.into_iter().fold(1., f32::max).recip();
        attenuation = absorption.map(|v| f64::from(-v * depth).exp() as f32);
    }
    let mut shared = 0;
    let mut separate = [0; 2];
    mat.flags |= 16;
    if let Some([m, r]) = maps {
        mat.flags |= 128;
        if m == r {
            shared = m
        } else {
            separate = [m, r]
        }
    }
    mat.surface = u32::try_from(scene.layers.len() + 1).map_err(|_| Error::Capacity)?;
    let f = f32::to_bits;
    scene.layers.extend([
        shared,
        0,
        f(1.),
        0,
        f(1.),
        0,
        0,
        0,
        0,
        f(metal),
        f(rough),
        f(ior),
        f(1.),
    ]);
    scene.layers.extend(tint.map(f));
    scene.layers.extend([0; 2]);
    if depth > 0. {
        scene
            .layers
            .extend([pbr::TRANSMISSION | pbr::VOLUME, f(1.), 0, 0, f(depth), 0]);
        scene.layers.extend(attenuation.map(f));
        scene.layers.push(f(depth));
    } else {
        scene.layers.push(0);
    }
    if maps.is_some() {
        scene.layers.extend(separate);
    }
    Ok(())
}

type Definitions<'a> = HashMap<i32, &'a Node>;

fn display<'a>(group: &Node, displays: &Definitions<'a>) -> Option<&'a Node> {
    displays
        .get(&group.attr("displaypropertiesid").parse::<i32>().ok()?)
        .copied()
}

fn colors(scene: &mut Scene, group: &Node, displays: &Definitions<'_>) -> Result<Group> {
    let base = &*group.tag == "basematerials";
    let layers = display(group, displays).map_or(&[][..], |v| v.children.as_slice());
    let mut palette = (base || !layers.is_empty()).then(Vec::new);
    let mut colors = (!base).then(Vec::new);
    let mut alpha = false;
    for (i, item) in group.all(if base { "base" } else { "color" }).enumerate() {
        let value = color(item.attr(if base { "displaycolor" } else { "color" }))?;
        alpha |= value >> 24 != 255;
        if let Some(colors) = &mut colors {
            colors.push(value);
        }
        if let Some(values) = &mut palette {
            let layer = display(item, displays)
                .and_then(|n| n.children.first())
                .or_else(|| layers.get(i));
            let name = match item.attr("name") {
                "" => layer.map_or("", |n| n.attr("name")),
                s => s,
            };
            let mut material = Material::tint(
                if base { value } else { u32::MAX },
                base && value >> 24 != 255,
            );
            material.name = scene.label(name)?;
            if let Some(d) = layer {
                match &*d.tag {
                    "pbmetallic" => finish(
                        scene,
                        &mut material,
                        d.float("metallicness", 0.)?,
                        d.float("roughness", 1.)?,
                        d,
                        None,
                    )?,
                    "translucent" => {
                        finish(scene, &mut material, 0., d.float("roughness", 0.)?, d, None)?
                    }
                    _ => {}
                }
            }
            values.push(scene.materials.len() as u32);
            scene.materials.push(material);
        }
    }
    let mut material = 0;
    if alpha && !base {
        if let Some(values) = &palette {
            for &index in values {
                scene.materials[index as usize].alpha = 2;
            }
        } else {
            material = scene.material(u32::MAX, true);
        }
    }
    Ok(Group {
        material,
        palette,
        colors,
        base,
        uv: None,
    })
}

fn sampler(node: &Node) -> u32 {
    let wrap = |s| match node.attr(s) {
        "clamp" | "none" => 1,
        "mirror" => 2,
        _ => 0,
    };
    let linear = u32::from(node.attr("filter") != "nearest");
    256 | wrap("tilestyleu")
        | (wrap("tilestylev") << 2)
        | (linear << 4)
        | (linear << 5)
        | ((linear + 1) << 6)
}

struct Images<'a, 'b> {
    archive: &'a mut Archive<'b>,
    path: &'a str,
    definitions: Definitions<'a>,
    loaded: HashMap<(i32, u32), u32>,
}

impl Images<'_, '_> {
    fn map(&mut self, scene: &mut Scene, id: i32, sampler: u32) -> Result<u32> {
        if let Some(&index) = self.loaded.get(&(id, sampler)) {
            return Ok(index);
        }
        let node = self.definitions.get(&id).ok_or(Error::Input)?;
        let path = self.archive.resolve(self.path, node.attr("path"))?;
        let bytes = self.archive.image(&path, scene)?;
        let mut entry = Texture::direct(scene.label(&path)?);
        entry.external = 2;
        entry.sampler = sampler;
        entry.bytes = bytes;
        scene.textures.push(entry);
        let index = scene.textures.len() as u32;
        self.loaded.insert((id, sampler), index);
        Ok(index)
    }

    fn textured(
        &mut self,
        scene: &mut Scene,
        node: &Node,
        display: Option<&Node>,
    ) -> Result<Group> {
        let id = node.id("texid")?;
        let &base = self.definitions.get(&id).ok_or(Error::Input)?;
        let wrap = sampler(base);
        let texture = self.map(scene, id, wrap)?;
        let mut mat = Material::tint(u32::MAX, false);
        mat.texture = texture;
        if let Some(pbr) = display.filter(|v| &*v.tag == "pbmetallictexturedisplayproperties") {
            mat.name = scene.label(pbr.attr("name"))?;
            if !pbr.attr("basecolorfactor").is_empty() {
                mat.color = color(pbr.attr("basecolorfactor"))?;
                if mat.color >> 24 != 255 {
                    mat.alpha = 2;
                }
            }
            let maps = [
                self.map(scene, pbr.id("metallictextureid")?, wrap)?,
                self.map(scene, pbr.id("roughnesstextureid")?, wrap)?,
            ];
            finish(
                scene,
                &mut mat,
                pbr.float("metallicfactor", 1.)?,
                pbr.float("roughnessfactor", 1.)?,
                pbr,
                Some(maps),
            )?;
        } else {
            mat.name = scene.label(base.attr("path"))?;
        }
        let Rows::Texture(rows) = &node.rows else {
            return Err(Error::Input);
        };
        let material = scene.materials.len() as u32;
        scene.materials.push(mat);
        Ok(Group {
            material,
            uv: Some(rows.clone()),
            ..Group::default()
        })
    }
}

pub(super) fn read(
    resources: &Node,
    archive: &mut Archive<'_>,
    path: &str,
    scene: &mut Scene,
) -> Result<HashMap<i32, Group>> {
    let mut groups = HashMap::new();
    let mut displays = HashMap::new();
    let mut images = Images {
        archive,
        path,
        definitions: HashMap::new(),
        loaded: HashMap::new(),
    };
    for node in &resources.children {
        if node.tag.ends_with("displayproperties") {
            displays.insert(node.id("id")?, node);
        }
        if &*node.tag == "texture2d" {
            images.definitions.insert(node.id("id")?, node);
        }
    }
    for node in &resources.children {
        let group = match &*node.tag {
            "basematerials" | "colorgroup" => colors(scene, node, &displays)?,
            "texture2dgroup" => images.textured(scene, node, display(node, &displays))?,
            _ => continue,
        };
        groups.insert(node.id("id")?, group);
    }
    let mut budget = 128 << 20;
    for node in resources.all("multiproperties") {
        let group = layers::compose(node, &groups, scene, &mut budget)?;
        groups.insert(node.id("id")?, group);
    }
    Ok(groups)
}
