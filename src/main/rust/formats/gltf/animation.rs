use super::document::Document;
use super::nodes::Nodes;
use crate::animation::sampling::Track;
use crate::formats::clip::Clip;
use crate::formats::json::*;
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use std::collections::{BTreeMap, HashMap};
use std::ops::Range;

type Channels = BTreeMap<usize, [Option<usize>; 4]>;

pub(super) struct Animations {
    pub active: Vec<bool>,
    clips: Vec<Channels>,
}

impl Animations {
    pub fn load(root: &Value) -> Result<Self> {
        let mut active = vec![false; root.list("nodes")?.len()];
        let mut clips = Vec::new();
        for animation in root.list("animations")? {
            let mut channels = Channels::new();
            for channel in animation.list("channels")? {
                let target = channel.required("target")?;
                let Some(node) = target.index_of("node")? else {
                    continue;
                };
                let flag = active.get_mut(node).ok_or(Error::Input)?;
                let slot = match target.text("path") {
                    Some("translation") => 0,
                    Some("rotation") => 1,
                    Some("scale") => 2,
                    Some("weights") => 3,
                    _ => continue,
                };
                *flag |= slot != 3;
                if channels.entry(node).or_default()[slot]
                    .replace(channel.id("sampler")?)
                    .is_some()
                {
                    return Err(Error::Input);
                }
            }
            clips.push(channels);
        }
        Ok(Self { active, clips })
    }

    pub fn emit(
        self,
        doc: &Document<'_>,
        scene: &mut Scene,
        nodes: &Nodes,
        morphs: &[Range<u32>],
    ) -> Result<()> {
        for (i, channels) in self.clips.into_iter().enumerate() {
            let animation = doc.root.entry("animations", i)?;
            let mut clip = Clip::default();
            let mut curves = HashMap::new();
            for (node, [translation, rotation, scale, weights]) in channels {
                let mut curve =
                    |clip: &mut Clip, id: Option<usize>, width: u32, scalar: bool| -> Result<u32> {
                        let Some(id) = id else { return Ok(0) };
                        if let Some(&(offset, stored, packed)) = curves.get(&id) {
                            if width != stored || packed != scalar {
                                return Err(Error::Input);
                            }
                            return Ok(offset);
                        }
                        let sampler = animation.entry("samplers", id)?;
                        let offset = read(doc, clip, sampler, width, scalar)?;
                        curves.insert(id, (offset, width, scalar));
                        Ok(offset)
                    };
                let range = &morphs[node];
                if weights.is_some() && !range.is_empty() {
                    let width = range.end - range.start;
                    let offset = curve(&mut clip, weights, width, true)?;
                    clip.morphs.push([range.start, width, offset]);
                }
                if nodes.targets[node].is_empty()
                    || (translation.is_none() && rotation.is_none() && scale.is_none())
                {
                    continue;
                }
                let source = doc.root.entry("nodes", node)?;
                if source.get("matrix").is_some() {
                    return Err(Error::Input);
                }
                let keys = [
                    curve(&mut clip, translation, 3, false)?,
                    curve(&mut clip, rotation, 4, false)?,
                    curve(&mut clip, scale, 3, false)?,
                ];
                let offset = source.vec_or("translation", [0.0; 3])?;
                let orientation = source.vec_or("rotation", [0.0, 0.0, 0.0, 1.0])?;
                let stretch = source.vec_or("scale", [1.0; 3])?;
                for &id in &nodes.targets[node] {
                    clip.joints
                        .push(Track::new(id, keys, offset, orientation, stretch)?);
                }
            }
            let name = match animation.text("name") {
                Some(s) => scene.label(s)?,
                None => scene.label(&format!("animation_{i}"))?,
            };
            clip.finish(scene, name)?;
        }
        Ok(())
    }
}

fn read(
    doc: &Document<'_>,
    clip: &mut Clip,
    sampler: &Value,
    width: u32,
    scalar: bool,
) -> Result<u32> {
    let input = doc.accessor(sampler.id("input")?)?;
    let output = doc.accessor(sampler.id("output")?)?;
    let mode = match sampler.text("interpolation") {
        Some("STEP") => 0,
        Some("LINEAR") | None => 1,
        Some("CUBICSPLINE") => 2,
        _ => return Err(Error::Input),
    };
    let count = input.layout.count;
    let rows = u64::from(count) * if mode == 2 { 3 } else { 1 };
    if input.width() != 1
        || (mode == 2 && count == 1)
        || output.width() != if scalar { 1 } else { width }
        || rows.checked_mul(u64::from(width))
            != Some(u64::from(output.layout.count) * u64::from(output.width()))
    {
        return Err(Error::Input);
    }
    let start = clip.pool.len();
    let n = 4 + count as usize + output.layout.count as usize * output.width() as usize;
    if start + n > i32::MAX as usize / 4 {
        return Err(Error::Capacity);
    }
    clip.pool.try_reserve(n).map_err(|_| Error::Capacity)?;
    clip.pool.extend([count, width, mode, 0]);
    let mut last = -1.0;
    for i in 0..count {
        let [t] = input.vector(i)?;
        if t < 0.0 || t <= last {
            return Err(Error::Input);
        }
        last = t;
        clip.pool.push(t.to_bits());
    }
    clip.duration = clip.duration.max(last);
    for i in 0..output.layout.count {
        match output.width() {
            1 => clip.pool.push(output.vector::<1>(i)?[0].to_bits()),
            3 => clip.pool.extend(output.vector::<3>(i)?.map(f32::to_bits)),
            4 => clip.pool.extend(output.vector::<4>(i)?.map(f32::to_bits)),
            _ => return Err(Error::Input),
        }
    }
    Ok(start as u32 + 1)
}
