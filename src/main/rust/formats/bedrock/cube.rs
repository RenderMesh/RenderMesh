use crate::formats::cuboid::{Boxes, Face, Uv, array, flag, number, transform::around, vector};
use crate::formats::json::*;
use crate::formats::scene::Scene;
use crate::schema::Result;
use glam::{Mat4, Vec2, Vec3};

pub fn draw(
    boxes: &mut Boxes,
    scene: &mut Scene,
    extent: Vec2,
    bone: &Value,
    cube: &Value,
    joint: i32,
    world: Mat4,
) -> Result<()> {
    let matrix = around(world, vector(cube, "pivot")?, vector(cube, "rotation")?);
    let inflate = Vec3::splat(number(cube, "inflate", number(bone, "inflate", 0.)));
    let origin = vector(cube, "origin")?;
    let size = vector(cube, "size")?;
    let mirror = flag(cube, "mirror", flag(bone, "mirror", false));
    let uv = cube.get("uv");
    let start = match uv {
        Some(v) if !v.is_object() => Vec2::from_array(array(v)?),
        _ => Vec2::ZERO,
    };
    boxes.push(
        scene,
        matrix,
        origin - inflate,
        origin + size + inflate,
        joint,
        |face, _| {
            let Some(faces) = uv.filter(|v| v.is_object()) else {
                return Ok(Some(Uv::atlas(0, face, start, size, extent, mirror)));
            };
            let Some(definition) = faces.get(face.key()) else {
                return Ok(None);
            };
            let [u, v] = array(definition.get("uv").ok_or(crate::schema::Error::Input)?)?;
            let [du, dv] = match definition.get("uv_size") {
                Some(span) => array(span)?,
                None => match face {
                    Face::West | Face::East => [size.z, size.y],
                    Face::Up | Face::Down => [size.x, size.z],
                    _ => [size.x, size.y],
                },
            };
            Ok(Some(Uv {
                material: 0,
                rect: [
                    u / extent.x,
                    v / extent.y,
                    (u + du) / extent.x,
                    (v + dv) / extent.y,
                ],
                rotation: number(definition, "uv_rotation", 0.) as i32,
            }))
        },
    )
}
