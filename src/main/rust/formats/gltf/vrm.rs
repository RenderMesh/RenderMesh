use super::materials::MTOON;
use super::textures::Maps;
use crate::formats::json::*;
use crate::formats::material::{Material, SINGLE_SIDED, UNLIT};
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use std::collections::HashMap;
use std::ops::Range;

impl Maps<'_, '_> {
    pub fn legacy(&mut self, info: &Value, properties: &Value) -> Result<Option<Material>> {
        let shader = properties.text("shader");
        let unlit = match shader {
            Some("VRM/MToon") => false,
            Some(
                "VRM/UnlitTexture"
                | "VRM/UnlitCutout"
                | "VRM/UnlitTransparent"
                | "VRM/UnlitTransparentZWrite",
            ) => true,
            _ => return Ok(None),
        };
        let empty = Value::new_null();
        let vectors = properties.get("vectorProperties").unwrap_or(&empty);
        let floats = properties.get("floatProperties").unwrap_or(&empty);
        let textures = properties.get("textureProperties").unwrap_or(&empty);
        let keywords = properties.get("keywordMap").unwrap_or(&empty);
        let [u, v, s, t] = vectors.vec_or("_MainTex", [0.0, 0.0, 1.0, 1.0])?;
        let mut map = |name: &str| -> Result<u32> {
            let Some(index) = textures
                .get(name)
                .and_then(|v| v.as_i64())
                .filter(|n| *n >= 0)
            else {
                return Ok(0);
            };
            let transform = if name == "_SphereAdd" {
                [0.0, 0.0, 1.0, 1.0, 0.0]
            } else {
                self.usage.include(0)?;
                [u, 1.0 - t - v, s, t, 0.0]
            };
            self.texture(index as usize, 0, transform)
        };
        let enabled = |name| keywords.get(name).and_then(|v| v.as_bool()) == Some(true);
        let linear = |name, mut rgb: [f32; 3]| -> Result<[f32; 3]> {
            if let Some(value) = vectors.get(name) {
                let values = value.values()?;
                for (channel, v) in rgb.iter_mut().zip(values.get(..3).ok_or(Error::Input)?) {
                    *channel = v.number()?;
                }
            }
            Ok(rgb.map(|v| f64::from(v.max(0.0)).powf(f64::from(2.2f32)) as f32))
        };
        let blend = floats.float("_BlendMode", 0.0)? as i32;
        let alpha = if matches!(
            shader,
            Some("VRM/UnlitTransparent" | "VRM/UnlitTransparentZWrite")
        ) || enabled("_ALPHABLEND_ON")
            || (2..=3).contains(&blend)
        {
            2
        } else if shader == Some("VRM/UnlitCutout") || enabled("_ALPHATEST_ON") || blend == 1 {
            1
        } else {
            0
        };
        let mut color = vectors.vec_or("_Color", [1.0; 4])?;
        let texture = map("_MainTex")?;
        let mut flags = if floats.float("_CullMode", 2.0)? == 0.0 {
            0
        } else {
            SINGLE_SIDED
        };
        let surface = if unlit {
            flags |= UNLIT;
            0
        } else {
            flags |= MTOON;
            color[..3].copy_from_slice(&linear("_Color", [1.0; 3])?);
            let shift = floats.float("_ShadeShift", 0.0)?.clamp(-1.0, 1.0);
            let width =
                0.5 * (1.0 - shift) * (1.0 - floats.float("_ShadeToony", 0.9)?.clamp(0.0, 1.0));
            let mut data = Vec::with_capacity(28);
            data.extend(linear("_ShadeColor", [0.97, 0.81, 0.86])?.map(f32::to_bits));
            data.extend([
                map("_ShadeTexture")?,
                (-shift - width).to_bits(),
                0,
                1.0f32.to_bits(),
                (1.0 - width).to_bits(),
                (1.0 - floats
                    .float("_IndirectLightIntensity", 0.1)?
                    .clamp(0.0, 1.0))
                .to_bits(),
                map("_BumpMap")?,
                floats.float("_BumpScale", 1.0)?.to_bits(),
            ]);
            data.extend(linear("_EmissionColor", [0.0; 3])?.map(f32::to_bits));
            data.push(map("_EmissionMap")?);
            let cap = map("_SphereAdd")?;
            let rim = linear("_RimColor", [0.0; 3])?;
            let active = cap != 0 || rim != [0.0; 3];
            data.push(u32::from(active));
            if active {
                data.extend(rim.map(f32::to_bits));
                data.extend([
                    floats.float("_RimFresnelPower", 1.0)?.to_bits(),
                    floats.float("_RimLift", 0.0)?.to_bits(),
                    map("_RimTexture")?,
                    floats.float("_RimLightingMix", 0.0)?.to_bits(),
                    cap,
                ]);
                data.extend([1.0f32.to_bits(); 3]);
            }
            self.layer(&data)
        };
        let label = info
            .text("name")
            .or_else(|| properties.text("name"))
            .unwrap_or_default();
        Ok(Some(Material {
            color: crate::formats::vertices::color(color),
            texture,
            alpha,
            flags,
            surface,
            name: self.scene.label(label)?,
            cutoff: floats.float("_Cutoff", 0.5)?,
        }))
    }
}

pub(super) fn roles(root: &Value) -> Result<HashMap<usize, &str>> {
    let avatar = root
        .extension("VRMC_vrm")
        .or_else(|| root.extension("VRM"))
        .ok_or(Error::Input)?;
    let bones = avatar.required("humanoid")?.required("humanBones")?;
    let mut out = HashMap::new();
    let mut register = |role, bone: &Value| -> Result<()> {
        let id = bone.required("node")?.as_i64().ok_or(Error::Input)?;
        if id >= 0 && out.insert(id as usize, role).is_some() {
            return Err(Error::Input);
        }
        Ok(())
    };
    if let Some(map) = bones.as_object() {
        for (role, bone) in map {
            register(role, bone)?;
        }
    } else {
        for bone in bones.values()? {
            register(bone.text("bone").ok_or(Error::Input)?, bone)?;
        }
    }
    if !out.values().any(|&v| v == "hips") {
        return Err(Error::Input);
    }
    Ok(out)
}

fn group(name: &str) -> u32 {
    match name {
        "blink" | "blinkLeft" | "blinkRight" | "blink_l" | "blink_r" => 1,
        "aa" | "ih" | "ou" | "ee" | "oh" | "a" | "i" | "u" | "e" | "o" => 2,
        "lookUp" | "lookDown" | "lookLeft" | "lookRight" | "lookup" | "lookdown" | "lookleft"
        | "lookright" => 3,
        _ => 0,
    }
}

fn expression(
    scene: &mut Scene,
    name: &str,
    item: &Value,
    preset: bool,
    legacy: bool,
    ranges: &HashMap<usize, Vec<Range<u32>>>,
) -> Result<()> {
    let label = scene.label(name)?;
    let mode = |key| match item.text(key) {
        Some("block") => 1u32,
        Some("blend") => 2,
        _ => 0,
    };
    let mut flags = u32::from(item.get("isBinary").and_then(|v| v.as_bool()) == Some(true)) << 1;
    if preset {
        flags |= group(name) << 2;
    }
    if !legacy {
        flags |= (mode("overrideBlink") << 4)
            | (mode("overrideMouth") << 6)
            | (mode("overrideLookAt") << 8);
    }
    let out = &mut scene.rig.expressions;
    out.extend([label.start, label.length, flags, 0]);
    let start = out.len();
    let (list, key, scale) = if legacy {
        ("binds", "mesh", 100.0)
    } else {
        ("morphTargetBinds", "node", 1.0)
    };
    for link in item.list(list)? {
        let Some(values) = link.index_of(key)?.and_then(|i| ranges.get(&i)) else {
            continue;
        };
        let offset = link.required("index")?.unsigned()?;
        let weight = (link.float("weight", scale)? / scale).clamp(0.0, 1.0);
        for range in values {
            if offset >= range.end - range.start {
                return Err(Error::Input);
            }
            out.extend([range.start + offset, weight.to_bits()]);
        }
    }
    out[start - 1] = ((out.len() - start) / 2) as u32;
    Ok(())
}

pub(super) fn expressions(root: &Value, scene: &mut Scene, morphs: &[Range<u32>]) -> Result<()> {
    let definitions = root
        .extension("VRMC_vrm")
        .and_then(|v| v.get("expressions"));
    let mut ranges = HashMap::<usize, Vec<Range<u32>>>::new();
    for (i, range) in morphs.iter().enumerate() {
        if !range.is_empty() {
            let key = if definitions.is_some() {
                i
            } else {
                root.entry("nodes", i)?.id("mesh")?
            };
            ranges.entry(key).or_default().push(range.clone());
        }
    }
    if let Some(definitions) = definitions {
        for kind in ["preset", "custom"] {
            if let Some(entries) = definitions.get(kind).and_then(|v| v.as_object()) {
                for (name, item) in entries {
                    expression(scene, name, item, kind == "preset", false, &ranges)?;
                }
            }
        }
    } else if let Some(master) = root
        .extension("VRM")
        .and_then(|v| v.get("blendShapeMaster"))
    {
        for item in master.list("blendShapeGroups")? {
            let preset = item
                .text("presetName")
                .filter(|s| !s.trim().is_empty() && *s != "unknown");
            if let Some(name) = preset.or_else(|| item.text("name")) {
                expression(scene, name, item, preset.is_some(), true, &ranges)?;
            }
        }
    }
    Ok(())
}
