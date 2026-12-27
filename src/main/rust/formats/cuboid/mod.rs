use crate::formats::json::*;
use crate::formats::rig::Bone;
use crate::formats::scene::{Scene, Topology};
use crate::formats::vertices::snorm;
use crate::schema::{Error, Result, Vertex};
use bytemuck::Zeroable;
use glam::{Mat4, Vec2, Vec3};
use std::collections::HashMap;

pub mod animation;
mod sprite;
pub mod transform;
use transform::{point, translate, xyz};

pub const UNIT: f32 = 1.0 / 16.0;

pub fn numeric(value: &Value) -> Option<f32> {
    value.number().ok().or_else(|| {
        value
            .as_str()?
            .parse::<f32>()
            .ok()
            .filter(|v| v.is_finite())
    })
}

pub fn number(value: &Value, key: &str, default: f32) -> f32 {
    value.get(key).and_then(numeric).unwrap_or(default)
}

pub fn flag(value: &Value, key: &str, default: bool) -> bool {
    value
        .get(key)
        .and_then(|v| v.as_bool().or_else(|| v.as_str()?.parse().ok()))
        .unwrap_or(default)
}

pub fn array<const N: usize>(value: &Value) -> Result<[f32; N]> {
    let mut result = [0.0; N];
    let values = value.values()?.get(..N).ok_or(Error::Input)?;
    for (v, item) in result.iter_mut().zip(values) {
        *v = numeric(item).ok_or(Error::Input)?;
    }
    Ok(result)
}

pub fn vec3(value: &Value) -> Result<Vec3> {
    array(value).map(Vec3::from_array)
}

pub fn vector(value: &Value, key: &str) -> Result<Vec3> {
    value.get(key).map_or(Ok(Vec3::ZERO), vec3)
}

pub fn display(scene: &mut Scene, root: &Value) -> Result<()> {
    let Some(slots) = root.get("display") else {
        return Ok(());
    };
    const NAMES: [&str; 9] = [
        "thirdperson_righthand",
        "thirdperson_lefthand",
        "firstperson_righthand",
        "firstperson_lefthand",
        "head",
        "gui",
        "ground",
        "fixed",
        "on_shelf",
    ];
    for (slot, name) in NAMES.iter().enumerate() {
        let mirrored = matches!(slot, 1 | 3);
        let Some(settings) = slots
            .get(*name)
            .or_else(|| mirrored.then(|| slots.get(NAMES[slot - 1])).flatten())
        else {
            continue;
        };
        if scene
            .document
            .as_chunks::<17>()
            .0
            .iter()
            .any(|d| d[0] == slot as u32)
        {
            continue;
        }
        let sign = if mirrored { -1.0 } else { 1.0 };
        let shift = (vector(settings, "translation")? * UNIT)
            .clamp(Vec3::splat(-5.0), Vec3::splat(5.0))
            * Vec3::new(sign, 1., 1.);
        let rot = vector(settings, "rotation")? * Vec3::new(1., sign, sign);
        let size = settings
            .get("scale")
            .map_or(Ok(Vec3::ONE), vec3)?
            .clamp(Vec3::splat(-4.), Vec3::splat(4.));
        let mut matrix = xyz(Mat4::from_translation(shift), rot);
        matrix.x_axis *= size.x;
        matrix.y_axis *= size.y;
        matrix.z_axis *= size.z;
        scene.document.push(slot as u32);
        scene.document.extend(
            translate(matrix, Vec3::splat(-0.5))
                .to_cols_array()
                .map(f32::to_bits),
        );
    }
    Ok(())
}

pub fn bone(scene: &mut Scene, name: &str, parent: i32, rest: Mat4) -> Result<i32> {
    let id = scene.rig.bones.len();
    if id > u16::MAX as usize || !rest.is_finite() {
        return Err(Error::Input);
    }
    let name = scene.label(name)?;
    scene.rig.bones.push(Bone {
        name,
        parent,
        rest: rest.to_cols_array(),
        ..Bone::zeroed()
    });
    Ok(id as i32)
}

pub fn locator(scene: &mut Scene, name: &str, joint: i32, rest: Mat4) -> Result<()> {
    let label = scene.label(name)?;
    scene
        .anchors
        .extend([label.start, label.length, u32::MAX, joint as u32]);
    scene.anchors.extend(rest.to_cols_array().map(f32::to_bits));
    Ok(())
}

pub fn vertex(
    scene: &mut Scene,
    position: Vec3,
    uv: Vec2,
    normal: [i8; 4],
    joint: i32,
) -> Result<u32> {
    let id = scene.push(Vertex {
        position: position.to_array(),
        uv: uv.to_array(),
        color: u32::MAX,
        normal,
    })?;
    if joint >= 0 {
        scene.rig.weights.resize(id as usize, [0; 4]);
        scene.rig.weights.push([joint as u32 | 0xffff0000, 0, 0, 0]);
        scene.rig.bounds[0] = scene.rig.bounds[0].max(joint as u32);
    }
    Ok(id)
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Face {
    North,
    South,
    West,
    East,
    Up,
    Down,
}
use Face::*;

impl Face {
    pub const ALL: [Self; 6] = [North, South, West, East, Up, Down];
    pub fn key(self) -> &'static str {
        ["north", "south", "west", "east", "up", "down"][self as usize]
    }
    fn corners(self) -> [usize; 4] {
        [
            [3, 1, 0, 2],
            [6, 4, 5, 7],
            [2, 0, 4, 6],
            [7, 5, 1, 3],
            [2, 6, 7, 3],
            [4, 0, 1, 5],
        ][self as usize]
    }
}

pub struct Uv {
    pub material: u32,
    pub rect: [f32; 4],
    pub rotation: i32,
}

impl Uv {
    pub fn atlas(
        material: u32,
        face: Face,
        start: Vec2,
        size: Vec3,
        extent: Vec2,
        mirror: bool,
    ) -> Self {
        let side = match (mirror, face) {
            (true, West) => East,
            (true, East) => West,
            _ => face,
        };
        let left = start.x
            + match side {
                East => 0.,
                North | Up => size.z,
                West | Down => size.z + size.x,
                South => size.z * 2. + size.x,
            };
        let right = left
            + if matches!(side, West | East) {
                size.z
            } else {
                size.x
            };
        let top = if side == Up {
            start.y
        } else {
            start.y + size.z
        };
        let bottom = match side {
            Up => start.y + size.z,
            Down => start.y,
            _ => top + size.y,
        };
        let (u, v) = if mirror { (right, left) } else { (left, right) };
        Self {
            material,
            rect: [
                u / extent.x,
                top / extent.y,
                v / extent.x,
                bottom / extent.y,
            ],
            rotation: 0,
        }
    }
}

#[derive(Default)]
pub struct Boxes {
    lookup: HashMap<u32, usize>,
    groups: Vec<(u32, Vec<u32>)>,
}

impl Boxes {
    pub fn push(
        &mut self,
        scene: &mut Scene,
        transform: Mat4,
        from: Vec3,
        to: Vec3,
        joint: i32,
        mut face_uv: impl FnMut(Face, &mut Scene) -> Result<Option<Uv>>,
    ) -> Result<()> {
        let a = transform.x_axis.truncate();
        let b = transform.y_axis.truncate();
        let c = transform.z_axis.truncate();
        let z = a.cross(b);
        let det = z.z * c.z + z.y * c.y + z.x * c.x;
        let axes = [b.cross(c), c.cross(a), z];
        let corners: [Vec3; 8] = std::array::from_fn(|i| {
            point(
                transform,
                Vec3::new(
                    if i & 1 == 0 { from.x } else { to.x },
                    if i & 2 == 0 { from.y } else { to.y },
                    if i & 4 == 0 { from.z } else { to.z },
                ),
            )
        });
        for face in Face::ALL {
            let Some(uv) = face_uv(face, scene)? else {
                continue;
            };
            if uv.rotation % 90 != 0 || det == 0. {
                return Err(Error::Input);
            }
            let (axis, sign) = match face {
                North => (2, -1.),
                South => (2, 1.),
                West => (0, -1.),
                East => (0, 1.),
                Up => (1, 1.),
                Down => (1, -1.),
            };
            let n = axes[axis] * (sign * det.recip());
            let normal = snorm(n * (n.x * n.x + (n.y * n.y + n.z * n.z)).sqrt().recip(), 0.);
            let first = scene.vertices.len() as u32;
            for (i, idx) in face.corners().into_iter().enumerate() {
                let tex = (i as i32 + uv.rotation / 90) & 3;
                let [u0, v0, u1, v1] = uv.rect;
                let coord = Vec2::new(
                    if tex < 2 { u0 } else { u1 },
                    if tex == 0 || tex == 3 { v0 } else { v1 },
                );
                vertex(scene, corners[idx], coord, normal, joint)?;
            }
            let group = *self.lookup.entry(uv.material).or_insert_with(|| {
                self.groups.push((uv.material, Vec::new()));
                self.groups.len() - 1
            });
            let i = if det < 0. { 3 } else { 1 };
            self.groups[group].1.extend([
                first,
                first + i,
                first + 2,
                first,
                first + 2,
                first + 4 - i,
            ]);
        }
        Ok(())
    }

    pub fn finish(self, scene: &mut Scene) -> Result<()> {
        if !scene.rig.weights.is_empty() {
            scene.rig.weights.resize(scene.vertices.len(), [0; 4]);
        }
        for (material, indices) in self.groups {
            scene.indexed(Topology::Triangles, &indices)?;
            scene.end(material, "", "")?;
        }
        Ok(())
    }
}
