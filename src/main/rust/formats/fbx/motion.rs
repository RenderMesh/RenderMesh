use super::{Graph, Node, curve, rig::Skeleton, shapes::Blend};
use crate::animation::{pivot::BLEND, sampling::Track};
use crate::formats::{clip::Clip, scene::Scene};
use crate::schema::{Error, Result};
use std::collections::{HashMap, HashSet, VecDeque};

type Tracks = HashMap<i64, [u32; 9]>;

pub(super) struct Motion {
    frequency: f64,
    targets: HashMap<i64, Vec<(i64, Option<usize>)>>,
    pub models: HashSet<i64>,
    pub blends: HashMap<i64, Vec<Blend>>,
}

impl Motion {
    pub fn new(graph: &Graph<'_>, header: Option<&Node>) -> Result<Self> {
        let definition = header
            .and_then(|v| v.get("OtherFlags"))
            .and_then(|v| v.get("TCDefinition"))
            .map(|v| v.id(0))
            .transpose()?;
        let version = header
            .and_then(|v| v.get("FBXVersion"))
            .map_or(Ok(0), |v| v.id(0))?;
        let frequency = if definition.map_or(version < 8000, |v| v == 127) {
            46186158000.
        } else {
            141120000.
        };
        let mut motion = Self {
            frequency,
            targets: HashMap::new(),
            models: HashSet::new(),
            blends: HashMap::new(),
        };
        let mut scaling = HashSet::new();
        for link in graph.links.iter().filter(|l| l.kind == "OP") {
            let channel = match link.channel {
                "Lcl Translation" => Some(0),
                "Lcl Rotation" => Some(3),
                "Lcl Scaling" => Some(6),
                "DeformPercent" => None,
                _ => continue,
            };
            let Some(target) = graph.objects.get(&link.to) else {
                continue;
            };
            if graph
                .objects
                .get(&link.from)
                .is_none_or(|v| v.name != "AnimationCurveNode")
                || if channel.is_some() {
                    target.name != "Model"
                } else {
                    target.text(2) != "BlendShapeChannel"
                }
                || !graph
                    .children(link.from)
                    .any(|(_, n)| n.name == "AnimationCurve")
            {
                continue;
            }
            motion
                .targets
                .entry(link.from)
                .or_default()
                .push((link.to, channel));
            if channel.is_some() {
                motion.models.insert(link.to);
            }
            if channel == Some(6) {
                scaling.insert(link.to);
            }
        }
        let mut queue = VecDeque::from_iter(scaling.iter().copied());
        while let Some(parent) = queue.pop_front() {
            for (id, model) in graph.children(parent).filter(|(_, n)| n.name == "Model") {
                let kind = model.scalar("InheritType", 0.)? as i32;
                if kind != 1 {
                    motion.models.insert(id);
                }
                if kind == 0 && scaling.insert(id) {
                    queue.push_back(id);
                }
            }
        }
        Ok(motion)
    }

    fn joints(&self, rig: &Skeleton, tracks: &Tracks, clip: &mut Clip) -> Result<()> {
        let mut models: Vec<_> = self.models.iter().copied().collect();
        models.sort_unstable();
        for id in models {
            let model = &rig.models[&id];
            let mut pivot = model.pivot;
            let mut animated = false;
            for axis in 0..3 {
                let start = clip.pool.len();
                for ancestor in rig.scaling(id) {
                    let key = tracks.get(&ancestor).map_or(0, |v| v[6 + axis]);
                    if key == 0 {
                        pivot.parent[axis] *= rig.models[&ancestor].pivot.scale[axis];
                    } else {
                        clip.pool.push(key);
                        animated = true;
                    }
                }
                pivot.factors[axis] = [start as u32, (clip.pool.len() - start) as u32];
            }
            if let Some(keys) = tracks.get(&id) {
                pivot.keys = *keys;
            } else if !animated {
                continue;
            }
            let at = clip.pool.len() as u32;
            clip.pool.extend_from_slice(bytemuck::cast_slice(&[pivot]));
            let index = rig.closest(Some(id)).ok_or(Error::Input)?;
            clip.joints.push(Track::pivoted(index, at, model.local)?);
        }
        Ok(())
    }

    pub fn emit(&self, g: &Graph<'_>, rig: &Skeleton, scene: &mut Scene) -> Result<()> {
        if self.targets.is_empty() {
            return Ok(());
        }
        for (id, stack) in g.nodes().filter(|(_, n)| n.name == "AnimationStack") {
            let start = stack.property("LocalStart").map_or(Ok(0), |n| n.id(4))?;
            let stop = stack.property("LocalStop").map_or(Ok(start), |n| n.id(4))?;
            let mut clip = Clip::default();
            let mut tracks = Tracks::new();
            let mut shapes = std::collections::BTreeMap::new();
            let mut cache = HashMap::new();
            for (layer, node) in g.children(id).filter(|(_, n)| n.name == "AnimationLayer") {
                if node.scalar("Mute", 0.)? == 1. || node.scalar("Weight", 100.)? == 0. {
                    continue;
                }
                for member in g.edges(layer) {
                    let Some(bindings) = self.targets.get(&member.from) else {
                        continue;
                    };
                    for link in g.edges(member.from) {
                        let axis = match link.channel.rsplit('|').next().unwrap_or_default() {
                            "X" => Some(0),
                            "Y" => Some(1),
                            "Z" => Some(2),
                            "Weight" | "DeformPercent" => None,
                            _ => continue,
                        };
                        let Some(source) = g
                            .objects
                            .get(&link.from)
                            .filter(|v| v.name == "AnimationCurve")
                        else {
                            continue;
                        };
                        let (key, end) = if let Some(&record) = cache.get(&link.from) {
                            record
                        } else {
                            let Some(record) =
                                curve::compile(source, start, self.frequency, &mut clip.pool)?
                            else {
                                continue;
                            };
                            cache.insert(link.from, record);
                            record
                        };
                        clip.duration = clip.duration.max(end);
                        for &(id, channel) in bindings {
                            match (channel, axis) {
                                (Some(c), Some(a)) => tracks.entry(id).or_default()[c + a] = key,
                                (None, _) => {
                                    shapes.insert(id, key);
                                }
                                _ => {}
                            }
                        }
                    }
                }
            }
            if stop > start {
                clip.duration = curve::seconds(stop, start, self.frequency)?;
            }
            self.joints(rig, &tracks, &mut clip)?;
            for (channel, key) in shapes {
                for blend in self.blends.get(&channel).into_iter().flatten() {
                    let width = blend.knots.len() as u32 - 1;
                    clip.morphs
                        .push([blend.first, width, BLEND | clip.pool.len() as u32]);
                    clip.pool.extend([width, blend.zero as u32, key]);
                    clip.pool.extend(blend.knots.iter().map(|f| f.to_bits()));
                }
            }
            if clip.joints.is_empty() && clip.morphs.is_empty() {
                continue;
            }
            let name = if stack.label().trim().is_empty() {
                scene.label(&format!("Take {id}"))?
            } else {
                scene.label(stack.label())?
            };
            clip.finish(scene, name)?;
        }
        Ok(())
    }
}
