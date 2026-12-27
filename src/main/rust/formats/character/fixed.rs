use super::{Paint, body, constraint, ramp, texture};
use crate::formats::binary::Reader;
use crate::formats::material::Toon;
use crate::formats::rig::Bone;
use crate::formats::scene::Scene;
use crate::formats::skinned::{self, Layout};
use crate::formats::vertices::color;
use crate::schema::{Error, MorphDelta, Result};
use std::borrow::Cow;

fn text<'a>(source: &mut Reader<'a>, size: usize) -> Result<Cow<'a, str>> {
    let bytes = source.slice(size)?;
    let end = bytes.iter().position(|&c| c == 0).unwrap_or(bytes.len());
    Ok(encoding_rs::SHIFT_JIS
        .decode_without_bom_handling(&bytes[..end])
        .0)
}

fn bone_index(source: &mut Reader<'_>) -> Result<i32> {
    let raw = source.u16()?;
    Ok(if raw == u16::MAX { -1 } else { i32::from(raw) })
}

fn morphs(input: &mut Reader<'_>, scene: &mut Scene) -> Result<usize> {
    if input.remaining() == 0 {
        return Ok(0);
    }
    for _ in 0..input.u16()? {
        input.skip(4)?;
        let links = input.byte()? as usize;
        input.skip(6 + 2 * links)?;
    }
    if input.remaining() == 0 {
        return Ok(0);
    }
    let count = input.u16()? as usize;
    let mut base = &[][..];
    for i in 0..count {
        let name = text(input, 20)?;
        let n = input.count(16)?;
        let kind = input.byte()?;
        if i == 0 {
            if kind != 0 {
                return Err(Error::Input);
            }
            base = input.slice(n * 16)?.as_chunks::<16>().0;
        } else {
            for _ in 0..n {
                let point = base.get(input.u32()? as usize).ok_or(Error::Input)?;
                let index = u32::from_le_bytes(point[..4].try_into().unwrap());
                scene.rig.offsets.push(MorphDelta {
                    index,
                    position: input.point()?.to_array(),
                });
            }
            let label = scene.label(&name)?;
            scene.rig.end(label, 0.0);
        }
    }
    Ok(count)
}

fn ramps(input: &mut Reader<'_>, bones: usize, morphs: usize) -> Result<[String; 10]> {
    let mut names = std::array::from_fn(ramp);
    if input.remaining() < 1000 {
        return Ok(names);
    }
    let displayed = input.byte()? as usize;
    input.skip(displayed * 2)?;
    let groups = input.byte()? as usize;
    input.skip(groups * 50)?;
    let links = input.count(3)?;
    input.skip(links * 3)?;
    if input.remaining() == 0 {
        return Ok(names);
    }
    if input.byte()? == 1 {
        input.skip(276 + 20 * bones + 20 * morphs.saturating_sub(1) + 50 * groups)?;
    }
    if input.remaining() == 0 {
        return Ok(names);
    }
    for name in &mut names {
        let value = text(input, 100)?;
        if !value.is_empty() {
            *name = value.into_owned();
        }
    }
    Ok(names)
}

fn materials(mut reader: Reader<'_>, scene: &mut Scene, ramps: &[String; 10]) -> Result<()> {
    while reader.remaining() > 0 {
        let color = color([
            reader.float()?,
            reader.float()?,
            reader.float()?,
            reader.float()?,
        ]);
        let shininess = reader.float()?;
        let specular = reader.xyz()?.to_array();
        let ambient = reader.xyz()?.to_array();
        let index = reader.byte()? as usize;
        reader.skip(1)?;
        let count = reader.u32()?;
        let path = text(&mut reader, 20)?;
        let mut diffuse = 0;
        let mut sphere = 0;
        let mut mode = 0;
        for file in path.split('*').filter(|f| !f.is_empty()) {
            let suffix = file.rsplit('.').next().unwrap_or_default();
            if suffix.eq_ignore_ascii_case("sph") || suffix.eq_ignore_ascii_case("spa") {
                sphere = texture(scene, file, true, false)?;
                mode = if suffix.eq_ignore_ascii_case("spa") {
                    2
                } else {
                    1
                };
            } else {
                diffuse = texture(scene, file, false, false)?;
            }
        }
        let ramp = if let Some(name) = ramps.get(index) {
            texture(scene, name, true, false)?
        } else {
            0
        };
        let name = scene.label(&path)?;
        let toon = Toon {
            specular,
            shininess,
            ambient,
            ramp,
            sphere,
            mode,
        };
        Paint {
            name,
            color,
            diffuse,
            double_sided: true,
            toon,
        }
        .assign(scene, count)?;
    }
    Ok(())
}

pub fn decode(input: &mut Reader<'_>, scene: &mut Scene) -> Result<()> {
    if input.slice(3)? != b"Pmd" || input.float()? != 1.0 {
        return Err(Error::Input);
    }
    input.skip(276)?;
    skinned::read(input, scene, Layout::Fixed)?;
    let count = input.count(70)?;
    let records = Reader::new(input.slice(count * 70)?);
    let bones = input.u16()? as usize;
    if bones == 0 || bones > input.remaining() / 39 {
        return Err(Error::Input);
    }
    for _ in 0..bones {
        let name = scene.label(&text(input, 20)?)?;
        let parent = bone_index(input)?;
        input.skip(5)?;
        scene.rig.bones.push(Bone::at(name, parent, input.point()?));
    }
    let targets = morphs(input, scene)?;
    let start = input.offset;
    let names = ramps(input, bones, targets)?;
    if input.offset > start && input.remaining() > 0 {
        for _ in 0..input.count(83)? {
            let name = scene.label(&text(input, 20)?)?;
            let bone = bone_index(input)?;
            body(input, scene, name, bone, true)?;
        }
        for _ in 0..input.count(124)? {
            let name = scene.label(&text(input, 20)?)?;
            let first = input.signed(4)?;
            let second = input.signed(4)?;
            constraint(input, scene, name, 0, first, second)?;
        }
    }
    materials(records, scene, &names)
}
