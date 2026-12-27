use super::{Paint, body, constraint, ramp, texture};
use crate::formats::binary::Reader;
use crate::formats::material::Toon;
use crate::formats::rig::Bone;
use crate::formats::scene::{Label, Scene};
use crate::formats::skinned::{self, Layout};
use crate::formats::vertices::color;
use crate::schema::{Error, MorphDelta, Result};

struct Format {
    version: f32,
    utf16: bool,
    extra: usize,
    vertex: u32,
    texture: u32,
    material: u32,
    bone: u32,
    morph: u32,
    body: u32,
}

fn skip_string(input: &mut Reader<'_>) -> Result<()> {
    let n = input.count(1)?;
    input.skip(n)
}

impl Format {
    fn read(input: &mut Reader<'_>) -> Result<Self> {
        if input.slice(4)? != b"PMX " {
            return Err(Error::Input);
        }
        let version = input.float()?;
        if !(2.0..=2.1).contains(&version) {
            return Err(Error::Input);
        }
        let size = input.byte()? as usize;
        let options = input.slice(size)?;
        let [
            charset,
            extra,
            vertex,
            texture,
            material,
            bone,
            morph,
            body,
            ..,
        ] = *options
        else {
            return Err(Error::Input);
        };
        if charset > 1 || extra > 4 || !options[2..8].iter().all(|n| matches!(n, 1 | 2 | 4)) {
            return Err(Error::Input);
        }
        for _ in 0..4 {
            skip_string(input)?;
        }
        Ok(Self {
            version,
            utf16: charset == 0,
            extra: extra as usize,
            vertex: vertex.into(),
            texture: texture.into(),
            material: material.into(),
            bone: bone.into(),
            morph: morph.into(),
            body: body.into(),
        })
    }
    fn text(&self, input: &mut Reader<'_>) -> Result<String> {
        let n = input.count(1)?;
        let data = input.slice(n)?;
        if self.utf16 {
            Ok(encoding_rs::UTF_16LE
                .decode_without_bom_handling(data)
                .0
                .into_owned())
        } else {
            Ok(String::from_utf8_lossy(data).into_owned())
        }
    }
    fn name(&self, input: &mut Reader<'_>, scene: &mut Scene) -> Result<Label> {
        let name = self.text(input)?;
        if name.is_empty() {
            scene.label(&self.text(input)?)
        } else {
            skip_string(input)?;
            scene.label(&name)
        }
    }
    fn materials(&self, input: &mut Reader<'_>, scene: &mut Scene) -> Result<Vec<i32>> {
        let count = input.count(4)?;
        let mut paths = Vec::new();
        for _ in 0..count {
            paths.push(self.text(input)?);
        }
        let image = |scene: &mut Scene, index: i32, clamp: bool, secondary: bool| {
            if index == -1 {
                return Ok(0);
            }
            let path = paths.get(index as usize).ok_or(Error::Input)?;
            texture(scene, path, clamp, secondary)
        };
        let mut parts = Vec::new();
        for _ in 0..input.count(84 + 2 * self.texture as usize)? {
            let name = scene.label(&self.text(input)?)?;
            skip_string(input)?;
            let color = color([
                input.float()?,
                input.float()?,
                input.float()?,
                input.float()?,
            ]);
            let specular = input.xyz()?.to_array();
            let shininess = input.float()?;
            let ambient = input.xyz()?.to_array();
            let double_sided = input.byte()? & 1 != 0;
            input.skip(20)?;
            let diffuse = image(scene, input.signed(self.texture)?, false, false)?;
            let id = input.signed(self.texture)?;
            let mode = u32::from(input.byte()?);
            let sphere = match mode {
                0 => 0,
                1 | 2 => image(scene, id, true, false)?,
                3 if self.extra > 0 => image(scene, id, false, true)?,
                _ => return Err(Error::Input),
            };
            let ramp = match input.byte()? {
                0 => image(scene, input.signed(self.texture)?, true, false)?,
                1 => {
                    let slot = input.byte()? as usize;
                    if slot >= 10 {
                        return Err(Error::Input);
                    }
                    texture(scene, &ramp(slot), true, false)?
                }
                _ => return Err(Error::Input),
            };
            skip_string(input)?;
            let toon = Toon {
                specular,
                shininess,
                ambient,
                ramp,
                sphere,
                mode,
            };
            parts.push(
                Paint {
                    name,
                    color,
                    diffuse,
                    double_sided,
                    toon,
                }
                .assign(scene, input.u32()?)?,
            );
        }
        Ok(parts)
    }

    fn bones(&self, input: &mut Reader<'_>, scene: &mut Scene) -> Result<()> {
        let width = self.bone as usize;
        let count = input.count(26 + 2 * width)?;
        if !(1..=65536).contains(&count) {
            return Err(Error::Input);
        }
        for _ in 0..count {
            let label = self.name(input, scene)?;
            let position = input.point()?;
            let parent = input.signed(self.bone)?;
            input.skip(4)?;
            let flags = input.u16()?;
            input.skip(if flags & 1 == 0 { 12 } else { width })?;
            if flags & 0x300 != 0 {
                input.skip(width + 4)?;
            }
            if flags & 0x400 != 0 {
                input.skip(12)?;
            }
            if flags & 0x800 != 0 {
                input.skip(24)?;
            }
            if flags & 0x2000 != 0 {
                input.skip(4)?;
            }
            if flags & 0x20 != 0 {
                input.skip(width + 8)?;
                let links = input.count(width + 1)?;
                if links > count {
                    return Err(Error::Input);
                }
                for _ in 0..links {
                    input.skip(width)?;
                    if input.byte()? != 0 {
                        input.skip(24)?;
                    }
                }
            }
            scene.rig.bones.push(Bone::at(label, parent, position));
        }
        Ok(())
    }

    fn morphs(&self, input: &mut Reader<'_>, scene: &mut Scene) -> Result<()> {
        let count = input.count(14)?;
        let mut slots = Vec::with_capacity(count.min(65536));
        let mut controllers = Vec::new();
        for _ in 0..count {
            let name = self.name(input, scene)?;
            input.skip(1)?;
            let kind = input.byte()?;
            let stride = match kind {
                0 | 9 => self.morph + 4,
                1 => self.vertex + 12,
                2 => self.bone + 28,
                3..=7 => self.vertex + 16,
                8 => self.material + 113,
                10 => self.body + 25,
                _ => return Err(Error::Input),
            } as usize;
            let n = input.count(stride)?;
            match kind {
                0 | 9 => {
                    slots.push(!(controllers.len() as i32));
                    controllers.push((name, kind == 9, input.slice(stride * n)?));
                }
                1 => {
                    slots.push(scene.rig.targets.len() as i32);
                    for _ in 0..n {
                        let index = input.index(self.vertex)?;
                        let position = input.point()?.to_array();
                        scene.rig.offsets.push(MorphDelta { index, position });
                    }
                    scene.rig.end(name, 0.0);
                }
                _ => {
                    slots.push(i32::MIN);
                    input.skip(stride * n)?;
                }
            }
        }
        let out = &mut scene.rig.expressions;
        for &(label, flip, bytes) in &controllers {
            out.extend([label.start, label.length, u32::from(flip), 0]);
            let count = out.len() - 1;
            let mut cursor = Reader::new(bytes);
            while cursor.remaining() > 0 {
                let id = cursor.signed(self.morph)?;
                let slot = slots.get(id as usize).copied().unwrap_or(i32::MIN);
                let strength = cursor.float()?;
                if flip || slot >= 0 || (slot != i32::MIN && controllers[!slot as usize].1) {
                    out.extend([slot as u32, strength.to_bits()]);
                    out[count] += 1;
                }
            }
        }
        Ok(())
    }

    fn dynamics(&self, input: &mut Reader<'_>, scene: &mut Scene, parts: &[i32]) -> Result<()> {
        for _ in 0..input.count(13)? {
            skip_string(input)?;
            skip_string(input)?;
            input.skip(1)?;
            for _ in 0..input.count(2)? {
                let size = match input.byte()? {
                    0 => self.bone,
                    1 => self.morph,
                    _ => return Err(Error::Input),
                };
                input.skip(size as usize)?;
            }
        }
        if input.remaining() == 0 {
            return Ok(());
        }
        for _ in 0..input.count(69 + self.bone as usize)? {
            let name = self.name(input, scene)?;
            let bone = input.signed(self.bone)?;
            body(input, scene, name, bone, false)?;
        }
        for _ in 0..input.count(105 + 2 * self.body as usize)? {
            let name = self.name(input, scene)?;
            let kind = u32::from(input.byte()?);
            let first = input.signed(self.body)?;
            let second = input.signed(self.body)?;
            constraint(input, scene, name, kind, first, second)?;
        }
        if self.version >= 2.1 && input.remaining() > 0 {
            for _ in 0..input.count(141 + self.material as usize)? {
                self.cloth(input, scene, parts)?;
            }
        }
        Ok(())
    }

    fn cloth(&self, input: &mut Reader<'_>, scene: &mut Scene, parts: &[i32]) -> Result<()> {
        let name = self.name(input, scene)?;
        let shape = input.byte()?;
        let material = *parts
            .get(input.signed(self.material)? as usize)
            .ok_or(Error::Input)?;
        if shape > 1 || material < 0 {
            return Err(Error::Input);
        }
        let group = input.byte()?;
        let excluded = !input.u16()?;
        let out = &mut scene.rig.cloth;
        out.extend([
            name.start,
            name.length,
            material as u32,
            shape.into(),
            group.into(),
            excluded.into(),
        ]);
        input.skip(9)?;
        out.extend([input.float()?.to_bits(), input.float()?.to_bits()]);
        input.skip(8)?;
        for _ in 0..3 {
            out.push(input.float()?.to_bits());
        }
        input.skip(8)?;
        out.push(input.float()?.to_bits());
        input.skip(48)?;
        out.push(input.u32()?);
        input.skip(8)?;
        out.extend([input.float()?.to_bits(), input.float()?.to_bits()]);
        input.skip(4)?;
        let point = |input: &mut Reader<'_>| {
            let id = input.index(self.vertex)?;
            if id as usize >= scene.vertices.len() {
                return Err(Error::Input);
            }
            Ok(id)
        };
        let n = input.count((self.body + self.vertex + 1) as usize)?;
        out.push(n as u32);
        for _ in 0..n {
            let body = input.signed(self.body)? as usize;
            if body >= scene.rig.bodies.len() {
                return Err(Error::Input);
            }
            out.extend([body as u32, point(input)?, input.byte()?.into()]);
        }
        let pins = input.count(self.vertex as usize)?;
        out.push(pins as u32);
        for _ in 0..pins {
            out.push(point(input)?);
        }
        Ok(())
    }
}

pub fn decode(input: &mut Reader<'_>, scene: &mut Scene) -> Result<()> {
    let format = Format::read(input)?;
    let layout = Layout::Variable {
        bone: format.bone,
        index: format.vertex,
        extra_uv: format.extra,
    };
    skinned::read(input, scene, layout)?;
    let parts = format.materials(input, scene)?;
    format.bones(input, scene)?;
    if input.remaining() > 0 {
        format.morphs(input, scene)?;
    }
    if input.remaining() > 0 {
        format.dynamics(input, scene, &parts)?;
    }
    Ok(())
}
