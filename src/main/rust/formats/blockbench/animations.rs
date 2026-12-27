use crate::formats::cuboid::{
    animation::{Animation, Frame, Handle, Mode},
    flag, number, numeric, vec3, vector,
};
use crate::formats::json::*;
use crate::formats::scene::Scene;
use crate::schema::Result;
use glam::Vec3;
use std::collections::HashMap;

fn sample(key: &Value, scale: bool) -> Option<Frame> {
    let point = |v: &Value| {
        let axis = |name: &str| {
            v.get(name)
                .map_or(Some(if scale { 1. } else { 0. }), numeric)
        };
        let x = axis("x")?;
        if scale && flag(key, "uniform", false) {
            Some(Vec3::splat(x))
        } else {
            Some(Vec3::new(x, axis("y")?, axis("z")?))
        }
    };
    let handle = |time: &str, offset: &str| {
        let Some(t) = key.get(time) else {
            return Some(Handle::default());
        };
        Some(Handle {
            time: vec3(t).ok()?,
            offset: vector(key, offset).ok()?,
        })
    };
    let samples = key.list("data_points").ok()?;
    let before = point(samples.first().unwrap_or(key))?;
    let value = if samples.len() > 1 {
        point(samples.last()?)?
    } else {
        before
    };
    Some(Frame {
        time: key.get("time").map_or(Some(0.), numeric)?,
        value,
        before,
        mode: Mode::read(key.text("interpolation")),
        left: handle("bezier_left_time", "bezier_left_value")?,
        right: handle("bezier_right_time", "bezier_right_value")?,
    })
}

pub(super) fn read(
    root: &Value,
    scene: &mut Scene,
    ids: &HashMap<&str, i32>,
    angles: &[Vec3],
) -> Result<()> {
    if angles.is_empty() {
        return Ok(());
    }
    let mut by_name = HashMap::new();
    for (id, bone) in scene.rig.bones.iter().enumerate() {
        by_name
            .entry(scene.string(bone.name)?.to_owned())
            .or_insert(id as i32);
    }
    for (index, source) in root.list("animations")?.iter().enumerate() {
        let Some(bones) = source.get("animators").and_then(|v| v.as_object()) else {
            continue;
        };
        let mut animation = Animation::new(
            number(source, "length", 0.),
            source.text("loop") == Some("loop"),
        )?;
        for (uuid, bone) in bones {
            if bone.text("type").is_some_and(|s| s != "bone") {
                continue;
            }
            let Some(&id) = ids
                .get(uuid)
                .or_else(|| by_name.get(bone.text("name").unwrap_or(uuid)))
            else {
                continue;
            };
            let keys = bone.list("keyframes")?;
            for (slot, name) in ["position", "rotation", "scale"].iter().enumerate() {
                let samples: Option<Vec<_>> = keys
                    .iter()
                    .filter(|k| k.text("channel") == Some(*name))
                    .map(|v| sample(v, slot == 2))
                    .collect();
                if let Some(frames) = samples {
                    animation.channel(id as u32, angles[id as usize], slot, frames)?;
                }
            }
        }
        let fallback;
        let name = if let Some(name) = source.text("name") {
            name
        } else {
            fallback = format!("animation_{index}");
            &fallback
        };
        animation.finish(scene, name, angles)?;
    }
    Ok(())
}
