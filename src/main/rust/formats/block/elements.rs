use super::Definition;
use crate::formats::cuboid::{
    Boxes, Face, UNIT, Uv, array, flag, number,
    transform::{around, rotate, translate},
    vector,
};
use crate::formats::json::*;
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::{Mat4, Vec3};

fn transform(element: &Value) -> Result<Mat4> {
    let base = Mat4::from_scale(Vec3::splat(UNIT));
    let Some(settings) = element.get("rotation") else {
        return Ok(base);
    };
    let origin = vector(settings, "origin")?;
    let Some(axis) = settings.text("axis") else {
        let angles = Vec3::new(
            number(settings, "x", 0.),
            number(settings, "y", 0.),
            number(settings, "z", 0.),
        );
        return Ok(around(base, origin, angles));
    };
    let axis = match axis {
        "x" => 0,
        "y" => 1,
        "z" => 2,
        _ => return Err(Error::Input),
    };
    let angle = f64::from(number(settings, "angle", 0.)).to_radians() as f32;
    let mut transform = rotate(translate(base, origin), axis, angle);
    if flag(settings, "rescale", false) {
        let scale = (f64::from(angle).cos() as f32).recip();
        for i in 0..3 {
            if i != axis {
                *transform.col_mut(i) *= scale;
            }
        }
    }
    Ok(translate(transform, -origin))
}

fn auto(side: Face, from: Vec3, to: Vec3) -> [f32; 4] {
    match side {
        Face::Down => [from.x, 16. - to.z, to.x, 16. - from.z],
        Face::Up => [from.x, from.z, to.x, to.z],
        Face::North => [16. - to.x, 16. - to.y, 16. - from.x, 16. - from.y],
        Face::South => [from.x, 16. - to.y, to.x, 16. - from.y],
        Face::West => [from.z, 16. - to.y, to.z, 16. - from.y],
        Face::East => [16. - to.z, 16. - to.y, 16. - from.z, 16. - from.y],
    }
}

pub(super) fn read(
    elements: &Value,
    model: &mut Definition,
    scene: &mut Scene,
    boxes: &mut Boxes,
) -> Result<()> {
    for el in elements.values()? {
        let from = vector(el, "from")?;
        let to = vector(el, "to")?;
        let transform = transform(el)?;
        let faces = el.required("faces")?;
        boxes.push(scene, transform, from, to, -1, |side, scene| {
            let Some(face) = faces.get(side.key()) else {
                return Ok(None);
            };
            let material = model.material(scene, face.text("texture").ok_or(Error::Input)?)?;
            let uv = face
                .get("uv")
                .map_or_else(|| Ok(auto(side, from, to)), array)?;
            Ok(Some(Uv {
                material,
                rect: uv.map(|x| x * UNIT),
                rotation: number(face, "rotation", 0.) as i32,
            }))
        })?;
    }
    Ok(())
}
