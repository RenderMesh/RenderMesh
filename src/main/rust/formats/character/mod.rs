mod fixed;
mod variable;

use crate::formats::binary::Reader;
use crate::formats::material::{Material, SINGLE_SIDED, TOON, Texture, Toon};
use crate::formats::rig::{Body, Constraint};
use crate::formats::scene::{Label, Scene};
use crate::schema::{Error, Result};
use glam::Vec3;

pub fn decode(format: u32, input: &[u8], offset: &mut usize, scene: &mut Scene) -> Result<()> {
    let mut reader = Reader::new(input);
    let result = if format == 6 {
        fixed::decode(&mut reader, scene)
    } else {
        variable::decode(&mut reader, scene)
    };
    *offset = reader.offset;
    result
}

fn ramp(slot: usize) -> String {
    format!("toon{:02}.bmp", slot + 1)
}

fn texture(scene: &mut Scene, path: &str, clamp: bool, secondary: bool) -> Result<u32> {
    if path.is_empty() {
        return Ok(0);
    }
    let mut map = Texture::direct(scene.label(path)?);
    map.sampler = u32::from(clamp);
    map.uv = u32::from(secondary);
    scene.textures.push(map);
    Ok(scene.textures.len() as u32)
}

struct Paint {
    name: Label,
    color: u32,
    diffuse: u32,
    double_sided: bool,
    toon: Toon,
}

impl Paint {
    fn assign(self, scene: &mut Scene, count: u32) -> Result<i32> {
        let mut material = Material::tint(self.color, self.color >> 24 < 255);
        material.name = self.name;
        material.texture = self.diffuse;
        if material.alpha == 0 && self.diffuse != 0 {
            material.alpha = 1;
        }
        material.flags = TOON | if self.double_sided { 0 } else { SINGLE_SIDED };
        scene.toon.push(self.toon);
        material.surface = scene.toon.len() as u32;
        let id = scene.materials.len() as u32;
        scene.materials.push(material);
        scene.assign(id, count)
    }
}

fn rotation(reader: &mut Reader<'_>) -> Result<Vec3> {
    let v = reader.xyz()?;
    Ok(Vec3::new(-v.x, -v.y, v.z))
}

fn body(
    input: &mut Reader<'_>,
    scene: &mut Scene,
    name: Label,
    bone: i32,
    relative: bool,
) -> Result<()> {
    if bone < -1 || bone >= scene.rig.bones.len() as i32 {
        return Err(Error::Input);
    }
    let group = u32::from(input.byte()?);
    let excluded = u32::from(!input.u16()?);
    let shape = u32::from(input.byte()?);
    let size = input.xyz()?.to_array();
    let mut position = input.point()?;
    if relative && bone >= 0 {
        let rest = &scene.rig.bones[bone as usize].rest;
        position += Vec3::from_slice(&rest[12..]);
    }
    let body = Body {
        name,
        bone,
        group,
        excluded,
        shape,
        size,
        position: position.to_array(),
        rotation: rotation(input)?.to_array(),
        mass: input.float()?,
        damping: input.float()?,
        angular_damping: input.float()?,
        rebound: input.float()?,
        friction: input.float()?,
        mode: u32::from(input.byte()?),
    };
    if group > 15 || shape > 2 || body.mode > 2 || body.mass < 0.0 {
        return Err(Error::Input);
    }
    scene.rig.bodies.push(body);
    Ok(())
}

fn constraint(
    input: &mut Reader<'_>,
    scene: &mut Scene,
    name: Label,
    kind: u32,
    first: i32,
    second: i32,
) -> Result<()> {
    let n = scene.rig.bodies.len() as i32;
    if kind > 5 || first < -1 || second < -1 || first >= n || second >= n {
        return Err(Error::Input);
    }
    let position = input.point()?.to_array();
    let angles = rotation(input)?.to_array();
    let mut min_travel = input.point()?;
    let mut max_travel = input.point()?;
    let mut min_angle = rotation(input)?;
    let mut max_angle = rotation(input)?;
    std::mem::swap(&mut min_travel.z, &mut max_travel.z);
    std::mem::swap(&mut min_angle.x, &mut max_angle.x);
    std::mem::swap(&mut min_angle.y, &mut max_angle.y);
    scene.rig.constraints.push(Constraint {
        name,
        kind,
        first,
        second,
        position,
        rotation: angles,
        min_travel: min_travel.to_array(),
        max_travel: max_travel.to_array(),
        min_angle: min_angle.to_array(),
        max_angle: max_angle.to_array(),
        linear: input.xyz()?.to_array(),
        angular: input.xyz()?.to_array(),
    });
    Ok(())
}
