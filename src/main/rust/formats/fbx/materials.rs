use super::{Graph, Node, node::Value};
use crate::formats::{
    material::Texture,
    scene::{Scene, TextureLookup},
    vertices::color,
};
use crate::schema::{Error, Result};
use std::{borrow::Cow, collections::HashMap};

pub(super) struct Materials {
    ids: HashMap<i64, u32>,
    embedded: HashMap<i64, u32>,
}

fn filename(node: &Node) -> Option<String> {
    let relative = node
        .get("RelativeFilename")
        .filter(|v| !v.text(0).trim().is_empty());
    let name = relative
        .or_else(|| node.get("FileName"))
        .or_else(|| node.get("Filename"))?
        .text(0);
    (!name.trim().is_empty()).then(|| name.replace('\\', "/"))
}

fn content(node: &Node) -> Option<&Node> {
    node.get("Content").filter(|n| {
        n.values.iter().any(|v| match v {
            Value::Bytes(b) => !b.is_empty(),
            Value::Text(s) => !s.trim().is_empty(),
            _ => false,
        })
    })
}

impl Materials {
    pub fn new(scene: &mut Scene) -> Self {
        scene.material(u32::MAX, false);
        Self {
            ids: HashMap::new(),
            embedded: HashMap::new(),
        }
    }
    pub fn palette(
        &mut self,
        g: &Graph<'_>,
        model: Option<i64>,
        scene: &mut Scene,
    ) -> Result<Vec<u32>> {
        let mut palette = Vec::new();
        let Some(id) = model else { return Ok(palette) };
        for (id, node) in g.children(id).filter(|(_, v)| v.name == "Material") {
            if let Some(&slot) = self.ids.get(&id) {
                palette.push(slot);
                continue;
            }
            let diffuse = node
                .property("DiffuseColor")
                .or_else(|| node.property("Diffuse"));
            let alpha = if let Some(v) = node.property("Opacity") {
                v.number(4)?
            } else {
                1. - node.scalar("TransparencyFactor", 0.)?
            };
            let channel = |i| diffuse.map_or(Ok(1.), |n| n.number(i));
            let rgba = color([channel(4)?, channel(5)?, channel(6)?, alpha]);
            let slot = scene.material(rgba, rgba >> 24 != 255);
            let label = scene.label(node.label())?;
            scene.name(slot, label);
            self.texture(g, id, scene, slot)?;
            self.ids.insert(id, slot);
            palette.push(slot);
        }
        Ok(palette)
    }

    fn texture(&mut self, g: &Graph<'_>, id: i64, scene: &mut Scene, slot: u32) -> Result<()> {
        let Some(link) = g
            .edges(id)
            .find(|link| matches!(link.channel, "DiffuseColor" | "Diffuse" | "BaseColor"))
        else {
            return Ok(());
        };
        let Some(texture) = g.objects.get(&link.from) else {
            return Ok(());
        };
        let video = g.children(link.from).find(|(_, v)| v.name == "Video");
        let path = video
            .and_then(|(_, v)| filename(v))
            .or_else(|| filename(texture));
        let media = video
            .and_then(|(id, v)| Some((id, content(v)?)))
            .or_else(|| {
                let key = path.as_ref()?;
                let mut clips = g
                    .nodes()
                    .filter(|(_, v)| v.name == "Video" && filename(v).as_ref() == Some(key))
                    .filter_map(|(id, v)| Some((id, content(v)?)));
                let first = clips.next()?;
                clips.next().is_none().then_some(first)
            });
        if let Some((id, media)) = media {
            let index = if let Some(&n) = self.embedded.get(&id) {
                n
            } else {
                let data = match media.values.as_slice() {
                    [Value::Bytes(bytes)] => Cow::Borrowed(bytes.as_slice()),
                    values => Cow::Owned(decode_fragments(values)?),
                };
                let bytes = scene.embed(data)?;
                scene.textures.push(Texture {
                    external: 2,
                    bytes,
                    ..Texture::direct(Default::default())
                });
                let n = scene.textures.len() as u32;
                self.embedded.insert(id, n);
                n
            };
            scene.materials[slot as usize].texture = index;
        } else if let Some(path) = path {
            let label = scene.label(&path)?;
            scene.texture(slot, label, TextureLookup::External);
        }
        Ok(())
    }
}

fn decode_fragments(values: &[Value]) -> Result<Vec<u8>> {
    let mut output = Vec::new();
    let mut pending = String::new();
    for fragment in values {
        let Value::Text(raw) = fragment else {
            return Err(Error::Input);
        };
        if raw.is_empty() {
            continue;
        }
        let source = if pending.is_empty()
            && raw.len().is_multiple_of(4)
            && !raw.bytes().any(|v| v.is_ascii_whitespace())
        {
            raw.as_str()
        } else {
            pending.extend(raw.chars().filter(|v| !v.is_ascii_whitespace()));
            if !pending.len().is_multiple_of(4) {
                continue;
            }
            pending.as_str()
        };
        base64_simd::STANDARD
            .decode_append(source, &mut output)
            .map_err(|_| Error::Input)?;
        pending.clear();
    }
    if !pending.is_empty() {
        base64_simd::STANDARD_NO_PAD
            .decode_append(pending, &mut output)
            .map_err(|_| Error::Input)?;
    }
    Ok(output)
}
