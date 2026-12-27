use crate::formats::cuboid::{array, numeric, vec3};
use crate::formats::json::*;
use crate::formats::resources::Requests;
use crate::schema::{Error, Result};
use glam::{Mat4, Quat, Vec3};
use std::borrow::Cow;
use std::collections::BTreeSet;

impl Requests<'_> {
    pub(crate) fn count(&mut self, n: usize) -> Result<()> {
        self.append(&u32::try_from(n).map_err(|_| Error::Capacity)?.to_le_bytes())
    }

    pub(crate) fn string(&mut self, s: &str) -> Result<()> {
        self.count(s.len())?;
        self.append(s.as_bytes())
    }

    fn parameters(&mut self, node: &Value, exclude: &str) -> Result<()> {
        let mut entries = Vec::new();
        for (key, value) in node.as_object().ok_or(Error::Input)? {
            if key != "type"
                && key != exclude
                && let Some(text) = scalar(value)
            {
                entries.push((key, text));
            }
        }
        self.count(entries.len())?;
        for (key, value) in entries {
            self.string(key)?;
            self.string(&value)?;
        }
        Ok(())
    }
}

fn scalar(value: &Value) -> Option<Cow<'_, str>> {
    if let Some(s) = value.as_str() {
        Some(Cow::Borrowed(s))
    } else if value.is_boolean() || value.is_number() || value.is_null() {
        Some(Cow::Owned(value.to_string()))
    } else {
        None
    }
}

fn rotation(data: Option<&Value>) -> Result<Mat4> {
    let Some(value) = data.filter(|v| v.as_array().is_some_and(|a| a.len() == 4)) else {
        return Ok(Mat4::IDENTITY);
    };
    let q = Quat::from_array(array(value)?);
    if !q.is_finite() || q.length_squared() == 0. || !q.length_squared().is_finite() {
        return Err(Error::Input);
    }
    Ok(Mat4::from_quat(q.normalize()))
}

fn matrix(data: Option<&Value>) -> Result<Mat4> {
    let Some(obj) = data else {
        return Ok(Mat4::IDENTITY);
    };
    if obj.as_array().is_some_and(|a| a.len() == 16) {
        return Ok(Mat4::from_cols_array(&array(obj)?).transpose());
    }
    let mut m = rotation(obj.get("left_rotation").or_else(|| obj.get("rotation")))?;
    if let Some(t) = obj
        .get("translation")
        .filter(|v| v.as_array().is_some_and(|a| a.len() == 3))
    {
        m.w_axis = vec3(t)?.extend(1.0);
    }
    if let Some(s) = obj.get("scale") {
        let scale = if let Some(n) = numeric(s) {
            Vec3::splat(n)
        } else if s.as_array().is_some_and(|a| a.len() == 3) {
            vec3(s)?
        } else {
            Vec3::ONE
        };
        m.x_axis *= scale.x;
        m.y_axis *= scale.y;
        m.z_axis *= scale.z;
    }
    let result = m * rotation(obj.get("right_rotation"))?;
    if !result.is_finite() {
        return Err(Error::Input);
    }
    Ok(result)
}

struct Condition<'a> {
    node: &'a Value,
    values: BTreeSet<Cow<'a, str>>,
    inverted: bool,
}

fn visit<'a>(
    node: &'a Value,
    conditions: &mut Vec<Condition<'a>>,
    out: &mut Requests<'_>,
    depth: usize,
) -> Result<()> {
    if depth > 64 {
        return Ok(());
    }
    let kind = node.text("type").unwrap_or_default();
    match kind.strip_prefix("minecraft:").unwrap_or(kind) {
        "special" => {
            let (Some(base), Some(model)) = (node.text("base"), node.get("model")) else {
                return Ok(());
            };
            let Some(id) = model.text("type") else {
                return Ok(());
            };
            if base.contains(':') {
                out.string(base)?
            } else {
                out.string(&format!("minecraft:{base}"))?
            }
            out.string(id)?;
            out.parameters(model, "")?;
            out.append(bytemuck::bytes_of(
                &matrix(node.get("transformation"))?.to_cols_array(),
            ))?;
            out.count(conditions.len())?;
            for c in conditions.iter() {
                out.string(c.node.text("property").ok_or(Error::Input)?)?;
                out.parameters(c.node, "property")?;
                out.count(c.inverted as usize)?;
                out.count(c.values.len())?;
                for value in &c.values {
                    out.string(value)?;
                }
            }
        }
        "composite" => {
            for child in node.list("models")? {
                visit(child, conditions, out, depth + 1)?;
            }
        }
        "condition" | "select" => {
            let mut branch = |child: Option<&'a Value>,
                              values: BTreeSet<Cow<'a, str>>,
                              inverted: bool|
             -> Result<()> {
                if let Some(child) = child {
                    conditions.push(Condition {
                        node,
                        values,
                        inverted,
                    });
                    visit(child, conditions, out, depth + 1)?;
                    conditions.pop();
                }
                Ok(())
            };
            if kind.ends_with("condition") {
                for (name, inverted) in [("on_true", false), ("on_false", true)] {
                    branch(
                        node.get(name),
                        BTreeSet::from([Cow::Borrowed("true")]),
                        inverted,
                    )?;
                }
            } else {
                let mut all = BTreeSet::new();
                for case in node.list("cases")? {
                    let Some(value) = case.get("when") else {
                        continue;
                    };
                    let values: BTreeSet<_> = if let Some(list) = value.as_array() {
                        list.iter()
                            .filter(|v| !v.is_null())
                            .filter_map(scalar)
                            .collect()
                    } else if let Some(text) = scalar(value) {
                        BTreeSet::from([text])
                    } else {
                        continue;
                    };
                    all.extend(values.iter().cloned());
                    branch(case.get("model"), values, false)?;
                }
                branch(node.get("fallback"), all, true)?;
            }
        }
        _ => (),
    }
    Ok(())
}

pub fn items(data: &[u8], out: &mut Requests<'_>) -> Result<()> {
    if let Some(model) = parse(data)?.get("model") {
        visit(model, &mut Vec::new(), out, 0)?;
    }
    Ok(())
}

pub fn atlas(data: &[u8], out: &mut Requests<'_>) -> Result<()> {
    let root = parse(data)?;
    for rule in root.list("sources")? {
        if rule.text("type").and_then(|s| s.rsplit(':').next()) != Some("paletted_permutations") {
            continue;
        }
        let key = rule.text("palette_key").ok_or(Error::Input)?;
        let separator = rule.text("separator").unwrap_or("_");
        let choices = rule
            .required("permutations")?
            .as_object()
            .ok_or(Error::Input)?;
        for value in rule.required("textures")?.values()? {
            let id = value.as_str().ok_or(Error::Input)?;
            for (suffix, color) in choices {
                out.string(&format!("{id}{separator}{suffix}"))?;
                out.string(id)?;
                out.string(key)?;
                out.string(color.as_str().ok_or(Error::Input)?)?;
            }
        }
    }
    Ok(())
}
