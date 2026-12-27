use crate::formats::material::{Material, PACKED, Surface, Texture, UNLIT};
use crate::formats::resources::{Requests, Resources};
use crate::formats::scene::Scene;
use crate::formats::text::{self, Lines, command, decimal, take};
use crate::formats::vertices::color;
use crate::schema::Result;
use std::collections::HashMap;
use std::str::SplitAsciiWhitespace;

struct Options {
    file: String,
    clamp: bool,
    strength: f32,
    transform: [f32; 5],
}

fn filename(path: &str, key: &str, value: &str) -> Option<Options> {
    if !matches!(
        key,
        "map_Kd" | "map_Ke" | "map_Ks" | "map_Pr" | "map_Pm" | "norm" | "map_Kn"
    ) {
        return None;
    }
    let folder = path.rfind('/').map_or("", |i| &path[..=i]);
    let fields: Vec<_> = value.split_ascii_whitespace().collect();
    let mut input = fields.as_slice();
    let mut origin = [0.0; 2];
    let mut scale = [1.0; 2];
    let mut clamp = false;
    let mut strength = 1.0;
    fn component(input: &mut &[&str], fallback: f32) -> f32 {
        if input.len() > 1
            && let Ok(v) = input[0].parse::<f32>()
        {
            *input = &input[1..];
            v
        } else {
            fallback
        }
    }
    while input.len() > 1 && input[0].starts_with('-') {
        let option = input[0];
        input = &input[1..];
        match option {
            "-s" | "-o" | "-t" => {
                let default = if option == "-s" { 1.0 } else { 0.0 };
                let values = [
                    component(&mut input, default),
                    component(&mut input, default),
                ];
                component(&mut input, default);
                if option == "-s" {
                    scale = values;
                } else if option == "-o" {
                    origin = values;
                }
            }
            "-clamp" => {
                clamp = input[0].eq_ignore_ascii_case("on");
                input = &input[1..];
            }
            "-bm" => strength = component(&mut input, 1.0),
            "-mm" => input = input.get(2..)?,
            _ => input = &input[1..],
        }
    }
    if input.is_empty() {
        return None;
    }
    let file = format!("{folder}{}", super::filename(&input.join(" ")));
    Some(Options {
        file,
        clamp,
        strength,
        transform: [
            origin[0],
            1.0 - scale[1] - origin[1],
            scale[0],
            scale[1],
            0.0,
        ],
    })
}

pub fn images(path: &str, input: &[u8], requests: &mut Requests<'_>) -> Result<()> {
    let text = text::source(input)?;
    let mut offset = 0;
    let mut lines = Lines::new(&text, &mut offset);
    while let Some(line) = lines.next() {
        let (key, val) = command(line);
        if let Some(map) = filename(path, key, val) {
            requests.image(&map.file)?;
        }
    }
    Ok(())
}

#[derive(Default)]
struct Reflectance {
    shininess: Option<f32>,
    ior: Option<f32>,
    specular: Option<[f32; 3]>,
    emission: Option<[f32; 3]>,
    metallic: Option<f32>,
    roughness: Option<f32>,
    coat: f32,
    coat_roughness: f32,
    normal: u32,
    normal_scale: Option<f32>,
    metallic_map: u32,
    roughness_map: u32,
    specular_map: u32,
    emission_map: u32,
}

impl Reflectance {
    fn surface(self) -> Surface {
        let roughness = self.roughness.unwrap_or_else(|| {
            if self.roughness_map != 0 {
                1.0
            } else {
                self.shininess
                    .map_or(1.0, |v| (2.0 / (v + 2.0)).sqrt().sqrt())
            }
        });
        Surface {
            metallic: self
                .metallic
                .unwrap_or(if self.metallic_map != 0 { 1.0 } else { 0.0 }),
            roughness,
            normal_scale: self.normal_scale.unwrap_or(1.0),
            emission: self.emission.unwrap_or(if self.emission_map == 0 {
                [0.0; 3]
            } else {
                [1.0; 3]
            }),
            ior: self.ior.unwrap_or(1.5),
            specular: self.specular.unwrap_or([1.0; 3]),
            coat: self.coat,
            coat_roughness: self.coat_roughness,
            normal_map: self.normal,
            metallic_map: self.metallic_map,
            roughness_map: self.roughness_map,
            specular_map: self.specular_map,
            emission_map: self.emission_map,
        }
    }
}

struct Entry<'a> {
    name: &'a str,
    diffuse: [f32; 3],
    opacity: f32,
    unlit: bool,
    albedo: u32,
    finish: Reflectance,
}

fn components(mut words: SplitAsciiWhitespace<'_>, scene: &mut Scene) -> Result<[f32; 3]> {
    let r = decimal(take(&mut words)?, scene)?.max(0.0);
    let Some(g) = words.next() else {
        return Ok([r; 3]);
    };
    Ok([
        r,
        decimal(g, scene)?.max(0.0),
        decimal(take(&mut words)?, scene)?.max(0.0),
    ])
}

impl Entry<'_> {
    fn read(
        &mut self,
        key: &str,
        value: &str,
        path: &str,
        scene: &mut Scene,
        resources: &Resources<'_>,
    ) -> Result<()> {
        let mut words = value.split_ascii_whitespace();
        let mut scalar = || decimal(take(&mut words)?, scene);
        let f = &mut self.finish;
        match key {
            "Kd" => self.diffuse = components(words, scene)?,
            "Tr" => self.opacity = 1.0 - scalar()?,
            "d" => {
                let first = take(&mut words)?;
                self.opacity = decimal(
                    if first == "-halo" {
                        take(&mut words)?
                    } else {
                        first
                    },
                    scene,
                )?;
            }
            "illum" => self.unlit = scalar()? == 0.0,
            "Ns" => f.shininess = Some(scalar()?.max(0.0)),
            "Ni" => f.ior = Some(scalar()?.max(1.0)),
            "Ks" => f.specular = Some(components(words, scene)?),
            "Ke" => f.emission = Some(components(words, scene)?),
            "Pm" => f.metallic = Some(scalar()?.clamp(0.0, 1.0)),
            "Pr" => f.roughness = Some(scalar()?.clamp(0.0, 1.0)),
            "Pc" => f.coat = scalar()?.clamp(0.0, 1.0),
            "Pcr" => f.coat_roughness = scalar()?.clamp(0.0, 1.0),
            _ => {
                if let Some(options) = filename(path, key, value)
                    && resources.images.contains(options.file.as_str())
                {
                    let mut map = Texture::direct(scene.label(&options.file)?);
                    map.transform = options.transform;
                    map.sampler = u32::from(options.clamp);
                    scene.textures.push(map);
                    let index = scene.textures.len() as u32;
                    match key {
                        "map_Kd" => self.albedo = index,
                        "map_Ke" => f.emission_map = index,
                        "map_Ks" => f.specular_map = index,
                        "map_Pr" => f.roughness_map = index,
                        "map_Pm" => f.metallic_map = index,
                        _ => {
                            f.normal = index;
                            f.normal_scale = Some(options.strength);
                        }
                    }
                }
            }
        }
        Ok(())
    }

    fn build(self, scene: &mut Scene, materials: &mut HashMap<String, u32>) -> Result<()> {
        if self.name.is_empty() {
            return Ok(());
        }
        let [r, g, b] = self.diffuse;
        let mut mat = Material::tint(color([r, g, b, self.opacity]), self.opacity < 1.0);
        mat.name = scene.label(self.name)?;
        mat.texture = self.albedo;
        if mat.alpha == 0 && self.albedo != 0 {
            mat.alpha = 1;
        }
        if self.unlit {
            mat.flags = UNLIT;
        } else {
            let f = self.finish;
            let explicit = f.metallic.is_some()
                || f.roughness.is_some()
                || f.coat > 0.0
                || f.metallic_map != 0
                || f.roughness_map != 0
                || f.normal != 0
                || f.specular_map != 0
                || f.emission_map != 0;
            if !explicit && self.albedo != 0 {
                mat.flags |= PACKED;
            }
            if explicit
                || f.shininess.is_some()
                || f.ior.is_some()
                || f.specular.is_some()
                || f.emission.is_some()
            {
                scene.surfaces.push(f.surface());
                mat.surface = scene.surfaces.len() as u32;
            }
        }
        let id = scene.materials.len() as u32;
        scene.materials.push(mat);
        materials.insert(self.name.to_owned(), id);
        Ok(())
    }
}

pub fn read(
    path: &str,
    input: &[u8],
    scene: &mut Scene,
    resources: &Resources<'_>,
    materials: &mut HashMap<String, u32>,
) -> Result<()> {
    let text = text::source(input)?;
    let mut offset = 0;
    let mut lines = Lines::new(&text, &mut offset);
    let mut current: Option<Entry<'_>> = None;
    while let Some(line) = lines.next() {
        let (key, val) = command(line);
        if key == "newmtl" {
            if let Some(entry) = current.take() {
                entry.build(scene, materials)?;
            }
            current = Some(Entry {
                name: val,
                diffuse: [1.0; 3],
                opacity: 1.0,
                unlit: false,
                albedo: 0,
                finish: Reflectance::default(),
            });
        } else if let Some(ref mut entry) = current {
            entry.read(key, val, path, scene, resources)?;
        }
    }
    if let Some(entry) = current {
        entry.build(scene, materials)?;
    }
    Ok(())
}
