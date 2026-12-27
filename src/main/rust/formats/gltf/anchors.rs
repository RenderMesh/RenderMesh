use crate::formats::json::*;
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::Mat4;

const LIGHTS: &str = "KHR_lights_punctual";

fn header(scene: &mut Scene, name: &str, kind: u32, world: Mat4, joint: i32) -> Result<()> {
    let label = scene.label(name)?;
    scene
        .anchors
        .extend([label.start, label.length, kind, joint as u32]);
    scene
        .anchors
        .extend(world.to_cols_array().map(f32::to_bits));
    Ok(())
}

pub(super) fn attach(
    root: &Value,
    scene: &mut Scene,
    node: &Value,
    world: Mat4,
    joint: i32,
) -> Result<()> {
    if let Some(id) = node.index_of("camera")? {
        let camera = root.entry("cameras", id)?;
        let name = camera.text("name").or_else(|| node.text("name"));
        let fallback;
        let label = match name {
            Some(name) => name,
            None => {
                fallback = format!("camera_{id}");
                &fallback
            }
        };
        let kind = camera.text("type").ok_or(Error::Input)?;
        let lens = camera.required(kind)?;
        let near = lens.required("znear")?.number()?;
        let far = lens.float("zfar", f32::INFINITY)?;
        match kind {
            "perspective" => {
                header(scene, label, 0, world, joint)?;
                let fov = lens
                    .required("yfov")?
                    .as_f64()
                    .filter(|n| n.is_finite())
                    .ok_or(Error::Input)?;
                scene.anchors.extend([
                    near.to_bits(),
                    far.to_bits(),
                    fov.to_bits() as u32,
                    (fov.to_bits() >> 32) as u32,
                    lens.float("aspectRatio", f32::NAN)?.to_bits(),
                ]);
            }
            "orthographic" => {
                header(scene, label, 1, world, joint)?;
                scene.anchors.extend(
                    [
                        near,
                        far,
                        2.0 * lens.required("xmag")?.number()?,
                        2.0 * lens.required("ymag")?.number()?,
                    ]
                    .map(f32::to_bits),
                );
            }
            _ => return Err(Error::Input),
        }
    }
    if let Some(ext) = node.extension(LIGHTS) {
        let id = ext.id("light")?;
        let item = root
            .extension(LIGHTS)
            .ok_or(Error::Input)?
            .entry("lights", id)?;
        let kind = match item.text("type") {
            Some("directional") => 2,
            Some("point") => 3,
            Some("spot") => 4,
            _ => return Err(Error::Input),
        };
        let name = item.text("name").or_else(|| node.text("name"));
        let fallback;
        let label = match name {
            Some(name) => name,
            None => {
                fallback = format!("light_{id}");
                &fallback
            }
        };
        header(scene, label, kind, world, joint)?;
        let spot = item.get("spot");
        let inner = spot.map_or(Ok(0.0), |s| s.float("innerConeAngle", 0.0))?;
        let outer = spot.map_or(Ok(std::f32::consts::FRAC_PI_4), |s| {
            s.float("outerConeAngle", std::f32::consts::FRAC_PI_4)
        })?;
        scene
            .anchors
            .extend(item.vec_or("color", [1.0; 3])?.map(f32::to_bits));
        scene.anchors.extend(
            [
                item.float("intensity", 1.0)?,
                item.float("range", f32::INFINITY)?,
                inner,
                outer,
            ]
            .map(f32::to_bits),
        );
    }
    Ok(())
}
