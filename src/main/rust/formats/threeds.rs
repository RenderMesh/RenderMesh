use crate::formats::binary::Reader;
use crate::formats::scene::{Scene, TextureLookup, Topology};
use crate::formats::smoothing::Corners;
use crate::formats::vertices::color;
use crate::schema::{Error, Result, Vertex};
use std::collections::HashMap;

fn chunks<'a>(
    mut data: Reader<'a>,
    mut read: impl FnMut(u16, Reader<'a>) -> Result<()>,
) -> Result<()> {
    while data.remaining() > 0 {
        let tag = data.u16()?;
        let length = data.u32()?.checked_sub(6).ok_or(Error::Input)? as usize;
        read(tag, Reader::new(data.slice(length)?))?;
    }
    Ok(())
}

fn string(input: &mut Reader<'_>) -> Result<String> {
    Ok(encoding_rs::WINDOWS_1252
        .decode_without_bom_handling(input.terminated()?)
        .0
        .into_owned())
}

fn material(scene: &mut Scene, data: Reader<'_>) -> Result<(String, u32)> {
    let mut name = String::new();
    let mut tint = u32::MAX;
    let mut opacity = 1.0;
    let mut image = String::new();
    chunks(data, |tag, mut part| {
        match tag {
            0xa000 => name = string(&mut part)?,
            0xa020 => chunks(part, |kind, mut rgb| {
                match kind {
                    0x10 | 0x13 => tint = color([rgb.f32()?, rgb.f32()?, rgb.f32()?, 1.0]),
                    0x11 | 0x12 => {
                        let [r, g, b] = rgb.bytes()?;
                        tint = u32::from_le_bytes([r, g, b, 255]);
                    }
                    _ => (),
                }
                Ok(())
            })?,
            0xa050 => chunks(part, |kind, mut alpha| {
                opacity = 1.0
                    - if kind == 0x30 {
                        f32::from(alpha.u16()?) / 100.0
                    } else {
                        alpha.f32()?
                    };
                Ok(())
            })?,
            0xa200 => chunks(part, |kind, mut file| {
                if kind == 0xa300 {
                    image = string(&mut file)?;
                }
                Ok(())
            })?,
            _ => (),
        }
        Ok(())
    })?;
    let rgba = tint & 0x00ff_ffff | color([0.0, 0.0, 0.0, opacity]);
    let id = scene.material(rgba, rgba >> 24 < 255);
    let label = scene.label(&name)?;
    let texture = scene.label(&image)?;
    scene.name(id, label);
    scene.texture(id, texture, TextureLookup::Direct);
    Ok((name, id))
}

type Materials = HashMap<String, u32>;

struct Faces<'a> {
    values: &'a [[u8; 8]],
    materials: Vec<u32>,
    masks: Vec<u32>,
}

impl<'a> Faces<'a> {
    fn read(mut input: Reader<'a>, materials: &Materials) -> Result<Self> {
        let count = input.u16()? as usize;
        let values = input.slice(count * 8)?.as_chunks::<8>().0;
        let mut slots = vec![0; count];
        let mut masks = Vec::new();
        chunks(input, |tag, mut group| {
            match tag {
                0x4130 => {
                    let name = string(&mut group)?;
                    let id = materials.get(&name).copied().unwrap_or(0);
                    for _ in 0..group.u16()? {
                        *slots.get_mut(group.u16()? as usize).ok_or(Error::Input)? = id;
                    }
                }
                0x4150 => {
                    if group.remaining() != count * 4 {
                        return Err(Error::Input);
                    }
                    masks.clear();
                    for _ in 0..count {
                        masks.push(group.u32()?);
                    }
                }
                _ => (),
            }
            Ok(())
        })?;
        Ok(Self {
            values,
            materials: slots,
            masks,
        })
    }
}

fn geometry(
    scene: &mut Scene,
    input: Reader<'_>,
    materials: &Materials,
    name: &str,
    scale: f32,
) -> Result<()> {
    let mut points = None;
    let mut texels = &[][..];
    let mut faces = None;
    chunks(input, |tag, mut body| {
        match tag {
            0x4110 => {
                let count = body.u16()? as usize;
                points = Some(body.slice(12 * count)?.as_chunks::<12>().0);
            }
            0x4140 => {
                let count = body.u16()? as usize;
                texels = body.slice(8 * count)?.as_chunks::<8>().0;
            }
            0x4120 => faces = Some(Faces::read(body, materials)?),
            _ => (),
        }
        Ok(())
    })?;
    let points = points.ok_or(Error::Input)?;
    let faces = faces.ok_or(Error::Input)?;
    let base = scene.vertices.len() as u32;
    scene.reserve(points.len())?;
    let vertex = |i: usize| {
        let [x, y, z] =
            bytemuck::cast::<_, [[u8; 4]; 3]>(points[i]).map(|v| f32::from_le_bytes(v) * scale);
        let uv = texels.get(i).map_or([0.0; 2], |v| {
            let [u, t] = bytemuck::cast::<_, [[u8; 4]; 2]>(*v).map(f32::from_le_bytes);
            [u, 1.0 - t]
        });
        Vertex {
            position: [x, z, -y],
            uv,
            color: u32::MAX,
            normal: [0; 4],
        }
    };
    let mut corners = faces
        .masks
        .iter()
        .any(|&v| v != 0)
        .then(|| Corners::new(scene, faces.masks.iter().any(|mask| mask.count_ones() > 1)));
    if corners.is_none() {
        for i in 0..points.len() {
            scene.push(vertex(i))?;
        }
    }
    let mut active = 0;
    for (i, face) in faces.values.iter().enumerate() {
        let next = faces.materials[i];
        if active != next {
            scene.end(active, name, "")?;
            active = next;
        }
        let [a, b, c, _] =
            bytemuck::cast::<_, [[u8; 2]; 4]>(*face).map(|v| u32::from(u16::from_le_bytes(v)));
        if a.max(b).max(c) as usize >= points.len() {
            return Err(Error::Input);
        }
        if let Some(ref mut table) = corners {
            let mask = faces.masks[i];
            let mut ids = [a, b, c];
            for id in &mut ids {
                *id = table.index(scene, [*id, 0, 0, mask], || vertex(*id as usize))?;
            }
            table.face(scene, &ids, mask != 0)?;
        } else {
            scene.indexed(Topology::Triangles, &[base + a, base + b, base + c])?;
        }
    }
    if let Some(corners) = corners {
        corners.finish(scene);
    }
    scene.end(active, name, "")
}

pub fn decode(input: &[u8], offset: &mut usize, scene: &mut Scene) -> Result<()> {
    scene.material(u32::MAX, false);
    let mut materials = Materials::new();
    let mut objects = Vec::new();
    let mut scale = 1.0;
    chunks(Reader::new(input), |tag, root| {
        if tag != 0x4d4d {
            return Err(Error::Input);
        }
        chunks(root, |tag, part| {
            if tag != 0x3d3d {
                return Ok(());
            }
            chunks(part, |tag, mut body| {
                match tag {
                    0x0100 => scale = body.f32()?,
                    0xafff => {
                        let (label, id) = material(scene, body)?;
                        materials.insert(label, id);
                    }
                    0x4000 => {
                        let name = string(&mut body)?;
                        chunks(body, |tag, obj| {
                            if tag == 0x4100 {
                                objects.push((name.clone(), obj));
                            }
                            Ok(())
                        })?;
                    }
                    _ => (),
                }
                Ok(())
            })
        })
    })?;
    for (name, obj) in objects {
        *offset = obj.position_in(input);
        geometry(scene, obj, &materials, &name, scale)?;
    }
    Ok(())
}
