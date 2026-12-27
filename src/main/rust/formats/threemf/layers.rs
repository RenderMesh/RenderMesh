use super::{
    materials::Group,
    xml::{Node, numbers},
};
use crate::formats::material::Texture;
use crate::formats::scene::Scene;
use crate::formats::texture::{self, blend};
use crate::schema::{Error, Result};
use std::collections::HashMap;

#[derive(Clone, Copy, PartialEq, Eq, Hash)]
struct Layer {
    material: u32,
    color: u32,
    mode: u32,
}

struct Image {
    width: u32,
    height: u32,
    rgba: Vec<u8>,
}

#[derive(Default)]
struct Canvas {
    images: HashMap<u32, Image>,
    decoded: usize,
    pixels: Vec<[f32; 4]>,
}

impl Canvas {
    fn image(&mut self, scene: &Scene, texture: u32) -> Result<&Image> {
        let data = scene.textures[(texture - 1) as usize].bytes;
        let entry = self.images.entry(data.start);
        Ok(match entry {
            std::collections::hash_map::Entry::Occupied(e) => e.into_mut(),
            std::collections::hash_map::Entry::Vacant(e) => {
                let start = data.start as usize;
                let bytes = &scene.images[start..start + data.length as usize];
                let extent = texture::dimensions(bytes, &[], &[], &mut [])?;
                let (width, height) = (extent as u32, (extent >> 32) as u32);
                let size = width as usize * height as usize * 4;
                if size == 0 || size + self.decoded > 256 << 20 {
                    return Err(Error::Capacity);
                }
                self.decoded += size;
                let mut rgba = vec![0; size];
                texture::decode(bytes, &[], &[], &mut rgba)?;
                e.insert(Image {
                    width,
                    height,
                    rgba,
                })
            }
        })
    }

    fn blend(
        &mut self,
        layers: &[Layer],
        base: bool,
        scene: &mut Scene,
        budget: &mut usize,
    ) -> Result<u32> {
        let first = layers.first().ok_or(Error::Input)?;
        let mut result = scene.materials[first.material as usize];
        if layers.len() == 1 {
            result.color = first.color;
        } else {
            let (mut w, mut h) = (1, 1);
            let mut sampler = None;
            for layer in layers {
                let tex = scene.materials[layer.material as usize].texture;
                if tex == 0 {
                    continue;
                }
                sampler.get_or_insert(scene.textures[(tex - 1) as usize].sampler);
                let image = self.image(scene, tex)?;
                w = w.max(image.width);
                h = h.max(image.height);
            }
            let size = w as usize * h as usize;
            if size > 1 << 24 || w > 65535 || h > 65535 {
                return Err(Error::Capacity);
            }
            let bytes = size * 4 + 18;
            *budget = budget.checked_sub(bytes).ok_or(Error::Capacity)?;
            self.pixels.resize(size, [0.; 4]);
            let out = bytemuck::cast_slice_mut(&mut self.pixels);
            for layer in &layers[usize::from(base)..] {
                let tex = scene.materials[layer.material as usize].texture;
                let (sw, sh, pixels) = if tex == 0 {
                    (0, 0, &[][..])
                } else {
                    let key = scene.textures[(tex - 1) as usize].bytes.start;
                    let image = self.images.get(&key).ok_or(Error::Input)?;
                    (image.width, image.height, image.rgba.as_slice())
                };
                blend::composite(
                    pixels,
                    &[],
                    bytemuck::cast_slice(&[w, h, sw, sh, layer.color, layer.mode]),
                    out,
                )?;
            }
            let bg = if base { first.color } else { u32::MAX };
            let mut output = vec![0; bytes];
            blend::finish(out, &[], bytemuck::cast_slice(&[w, h, bg]), &mut output)?;
            if let Some(sampler) = sampler {
                let mut map = Texture::direct(Default::default());
                map.sampler = sampler;
                map.external = 2;
                map.bytes = scene.embed(output.into())?;
                scene.textures.push(map);
                result.texture = scene.textures.len() as u32;
                result.color = u32::MAX;
            } else {
                result.color = u32::from_le_bytes([output[20], output[19], output[18], output[21]]);
            }
        }
        let index = scene.materials.len() as u32;
        scene.materials.push(result);
        Ok(index)
    }
}

pub(super) fn compose(
    node: &Node,
    groups: &HashMap<i32, Group>,
    scene: &mut Scene,
    budget: &mut usize,
) -> Result<Group> {
    let sources = numbers::<i32>(node.attr("pids"))
        .map(|id| groups.get(&id?).ok_or(Error::Input))
        .collect::<Result<Vec<_>>>()?;
    let modes = node
        .attr("blendmethods")
        .split_ascii_whitespace()
        .collect::<Vec<_>>();
    if modes.len() >= sources.len() {
        return Err(Error::Input);
    }
    let base = sources[0].base;
    let mut uv = sources.iter().any(|s| s.uv.is_some()).then(Vec::new);
    let mut palette = Vec::new();
    let mut cache = HashMap::new();
    let mut canvas = Canvas::default();
    let mut layers = Vec::with_capacity(sources.len());
    for row in node.all("multi") {
        let mut indices = numbers::<i32>(row.attr("pindices"));
        let mut coord = None;
        layers.clear();
        for (i, &source) in sources.iter().enumerate() {
            let slot = indices.next().ok_or(Error::Input)??;
            if slot < 0 {
                return Err(Error::Input);
            }
            let material = Group::material(Some(source), slot)?;
            let color = Group::color(Some(source), slot, scene.materials[material as usize].color)?;
            let mode = if i == 0 {
                1
            } else if i == 1 && base {
                0
            } else if modes.get(i - 1) == Some(&"multiply") {
                3
            } else {
                2
            };
            layers.push(Layer {
                material,
                color,
                mode,
            });
            if let Some(st) = Group::uv(Some(source), slot)?
                && *coord.get_or_insert(st) != st
            {
                scene.report(
                    1,
                    &format!(
                        "3MF property {} has independent texture coordinates",
                        node.attr("id")
                    ),
                )?;
            }
        }
        if indices.next().is_some() {
            return Err(Error::Input);
        }
        if let Some(uv) = &mut uv {
            uv.push(coord.ok_or(Error::Input)?);
        }
        let index = if let Some(&i) = cache.get(&layers) {
            i
        } else {
            let i = canvas.blend(&layers, base, scene, budget)?;
            cache.insert(layers.clone(), i);
            i
        };
        palette.push(index);
    }
    Ok(Group {
        palette: Some(palette),
        uv,
        ..Group::default()
    })
}
