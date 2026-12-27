use crate::formats::json::*;
use crate::formats::resources::Requests;
use crate::schema::{Error, Result};
use std::collections::HashSet;

pub fn index(data: &[u8], out: &mut Requests<'_>) -> Result<()> {
    let doc = relaxed(data)?;
    let mut ids = Vec::new();
    for (key, _) in doc.as_object().ok_or(Error::Input)? {
        if key.starts_with("geometry.") {
            ids.push(key.split(':').next().ok_or(Error::Input)?);
        }
    }
    for model in doc.list("minecraft:geometry")? {
        if let Some(id) = model.get("description").and_then(|v| v.text("identifier")) {
            ids.push(id);
        }
    }
    out.count(ids.len())?;
    for id in ids {
        out.string(id)?;
    }
    let description = doc
        .get("minecraft:client_entity")
        .or_else(|| doc.get("minecraft:attachable"))
        .and_then(|v| v.get("description"));
    let Some(description) = description else {
        return out.count(0);
    };
    let Some(textures) = description.get("textures").and_then(Value::as_object) else {
        return out.count(0);
    };
    let entries: Vec<_> = textures
        .iter()
        .filter_map(|(key, path)| {
            let path = path.as_str()?;
            (path.starts_with("textures/")
                && !path.contains(['\\', ':', '\0'])
                && !path.split('/').any(|p| p == ".."))
            .then_some((key, path))
        })
        .collect();
    out.count(entries.len())?;
    if entries.is_empty() {
        return Ok(());
    }
    let mut names = HashSet::new();
    for &(key, path) in &entries {
        names.insert(key);
        out.string(key)?;
        out.string(path)?;
    }
    let primary = if names.contains("default") {
        "default"
    } else {
        entries[0].0
    };
    out.string(primary)?;
    if let Some(geometry) = description.get("geometry").and_then(Value::as_object) {
        for (key, v) in geometry {
            let Some(id) = v.as_str() else { continue };
            let prefix = format!("{key}_");
            let default = format!("{prefix}default");
            let chosen = if names.contains(key) {
                key
            } else if names.contains(default.as_str()) {
                default.as_str()
            } else {
                entries
                    .iter()
                    .find(|e| e.0.starts_with(&prefix))
                    .map_or(primary, |e| e.0)
            };
            out.string(id)?;
            out.string(chosen)?;
        }
    }
    Ok(())
}

fn byte(v: &Value) -> Result<u8> {
    if let Some(s) = v.as_str() {
        s.parse().map_err(|_| Error::Input)
    } else {
        v.unsigned()?.try_into().map_err(|_| Error::Input)
    }
}

fn layer(out: &mut Requests<'_>, value: Option<&Value>, channels: usize) -> Result<()> {
    let Some(v) = value else { return out.count(0) };
    let mut bytes = [0, 0, 0, 255];
    if let Some(text) = v.as_str() {
        let Some(hex) = text.strip_prefix('#') else {
            out.count(1)?;
            return out.string(text);
        };
        if !hex.is_ascii() || hex.len() != 2 * channels {
            return Err(Error::Input);
        }
        for (i, slot) in bytes[..channels].iter_mut().enumerate() {
            *slot = u8::from_str_radix(&hex[2 * i..2 * i + 2], 16).map_err(|_| Error::Input)?;
        }
        if channels == 4 {
            bytes.rotate_left(1);
        }
    } else if let Some(list) = v.as_array() {
        if list.len() != channels {
            return Err(Error::Input);
        }
        for (slot, n) in bytes.iter_mut().zip(list) {
            *slot = byte(n)?;
        }
    } else if channels == 1 {
        bytes[0] = byte(v)?;
    } else {
        return Err(Error::Input);
    }
    if channels == 1 {
        bytes[1] = bytes[0];
        bytes[2] = bytes[0];
    }
    out.count(2)?;
    out.append(&bytes)
}

pub fn texture_set(data: &[u8], out: &mut Requests<'_>) -> Result<()> {
    let root = relaxed(data)?;
    let Some(set) = root.get("minecraft:texture_set") else {
        return Ok(());
    };
    if set.as_object().is_none() {
        return Err(Error::Input);
    }
    let mer = set.get("metalness_emissive_roughness");
    let mers = set.get("metalness_emissive_roughness_subsurface");
    let normal = set.get("normal");
    let height = set.get("heightmap");
    if (mer.is_some() && mers.is_some()) || (normal.is_some() && height.is_some()) {
        return Err(Error::Input);
    }
    out.count(usize::from(mers.is_some()) | (usize::from(height.is_some()) << 1))?;
    layer(out, set.get("color"), 4)?;
    layer(out, mers.or(mer), if mers.is_some() { 4 } else { 3 })?;
    layer(out, normal.or(height), if height.is_some() { 1 } else { 3 })
}
