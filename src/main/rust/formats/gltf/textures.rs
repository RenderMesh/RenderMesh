use super::document::Document;
use super::materials::Usage;
use crate::formats::json::*;
use crate::formats::material::Texture;
use crate::formats::scene::{Label, Scene};
use crate::schema::{Error, Result};
use std::borrow::Cow;
use std::collections::HashMap;

#[derive(Default)]
pub(super) struct Images {
    images: HashMap<usize, Label>,
    textures: HashMap<(usize, u32, [u32; 5]), u32>,
}

pub(super) struct Maps<'a, 'src> {
    pub doc: &'a Document<'src>,
    pub scene: &'a mut Scene,
    pub cache: &'a mut Images,
    pub usage: Usage,
    pub volume_offset: Option<usize>,
}

fn sampler(info: &Value) -> Result<u32> {
    let wrap = |name| match info.uint(name, 10497)? {
        10497 => Ok(0u32),
        33071 => Ok(1),
        33648 => Ok(2),
        _ => Err(Error::Input),
    };
    let mag = match info.uint("magFilter", 9729)? {
        9728 => 0,
        9729 => 1,
        _ => return Err(Error::Input),
    };
    let (min, mip) = match info.uint("minFilter", 9987)? {
        9728 => (0, 0),
        9729 => (1, 0),
        9984 => (0, 1),
        9985 => (1, 1),
        9986 => (0, 2),
        9987 => (1, 2),
        _ => return Err(Error::Input),
    };
    Ok(256 | wrap("wrapS")? | (wrap("wrapT")? << 2) | (min << 4) | (mag << 5) | (mip << 6))
}

impl Maps<'_, '_> {
    fn image(&mut self, id: usize) -> Result<Label> {
        if let Some(&label) = self.cache.images.get(&id) {
            return Ok(label);
        }
        let image = self.doc.root.entry("images", id)?;
        let data = match image.text("uri") {
            Some(uri) => self.doc.resolve(uri)?,
            None => Cow::Borrowed(self.doc.view(image.id("bufferView")?)?),
        };
        let label = self.scene.embed(data)?;
        self.cache.images.insert(id, label);
        Ok(label)
    }

    pub fn texture(&mut self, index: usize, uv: u32, transform: [f32; 5]) -> Result<u32> {
        let key = (index, uv, transform.map(f32::to_bits));
        if let Some(&id) = self.cache.textures.get(&key) {
            return Ok(id);
        }
        let texture = self.doc.root.entry("textures", index)?;
        let source = texture
            .extension("KHR_texture_basisu")
            .or_else(|| texture.extension("EXT_texture_webp"))
            .unwrap_or(texture);
        let bytes = self.image(source.id("source")?)?;
        let sampler = match texture.index_of("sampler")? {
            Some(id) => sampler(self.doc.root.entry("samplers", id)?)?,
            None => 0,
        };
        self.scene.textures.push(Texture {
            path: Label::default(),
            bytes,
            external: 2,
            sampler,
            uv,
            transform,
        });
        let id = self.scene.textures.len() as u32;
        self.cache.textures.insert(key, id);
        Ok(id)
    }

    pub fn map(&mut self, info: &Value, name: &str) -> Result<u32> {
        let Some(value) = info.get(name) else {
            return Ok(0);
        };
        self.read(value, true)
    }

    pub fn read(&mut self, value: &Value, track: bool) -> Result<u32> {
        let mut uv = value.uint("texCoord", 0)?;
        let mut transform = [0.0, 0.0, 1.0, 1.0, 0.0];
        if let Some(ext) = value.extension("KHR_texture_transform") {
            uv = ext.uint("texCoord", uv)?;
            let [u, v] = ext.vec_or("offset", [0.0; 2])?;
            let [su, sv] = ext.vec_or("scale", [1.0; 2])?;
            transform = [u, v, su, sv, ext.float("rotation", 0.0)?];
        }
        if track {
            self.usage.include(uv)?;
        }
        self.texture(value.id("index")?, uv, transform)
    }
}
