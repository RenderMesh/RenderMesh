use crate::formats::cuboid::{
    animation::{Animation, Frame, Mode},
    flag, number, numeric, vec3,
};
use crate::formats::json::*;
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::Vec3;
use std::collections::HashMap;

fn value(point: &Value) -> Option<Vec3> {
    let point = point.get("vector").unwrap_or(point);
    if point.as_array().is_some_and(|a| a.len() == 3) {
        vec3(point).ok()
    } else {
        numeric(point).map(Vec3::splat)
    }
}

fn frame(time: f32, key: &Value) -> Option<Frame> {
    let pre = key.get("pre");
    let after = value(key.get("post").or(pre).unwrap_or(key))?;
    Some(Frame {
        time,
        value: after,
        before: if let Some(pre) = pre {
            value(pre)?
        } else {
            after
        },
        mode: Mode::read(key.text("lerp_mode")),
        left: Default::default(),
        right: Default::default(),
    })
}

fn frames(channel: &Value) -> Option<Vec<Frame>> {
    if let Some(keys) = channel.as_object()
        && channel.get("vector").is_none()
    {
        keys.iter()
            .map(|(time, key)| frame(time.parse().ok()?, key))
            .collect()
    } else {
        Some(vec![frame(0., channel)?])
    }
}

pub fn compile(
    clips: &Value,
    indices: &HashMap<String, usize>,
    rotations: &[Vec3],
    scene: &mut Scene,
) -> Result<()> {
    for (name, clip) in clips.as_object().ok_or(Error::Input)? {
        let mut animation = Animation::new(
            number(clip, "animation_length", 0.),
            flag(clip, "loop", false),
        )?;
        if let Some(bones) = clip.get("bones") {
            for (bone, definition) in bones.as_object().ok_or(Error::Input)? {
                let Some(&index) = indices.get(&bone.to_lowercase()) else {
                    continue;
                };
                for (key, channel) in definition.as_object().ok_or(Error::Input)? {
                    let kind = match key {
                        "position" => 0,
                        "rotation" => 1,
                        "scale" => 2,
                        _ => continue,
                    };
                    if let Some(keys) = frames(channel) {
                        animation.channel(index as u32, rotations[index], kind, keys)?;
                    }
                }
            }
        }
        animation.finish(scene, name, rotations)?;
    }
    Ok(())
}
