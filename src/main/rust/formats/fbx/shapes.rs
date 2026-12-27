use super::{Graph, Node, motion::Motion};
use crate::animation::pivot::blend;
use crate::formats::{
    scene::Scene,
    transform::{Transform, length_squared},
};
use crate::schema::{Error, MorphDelta, Result, pack_directions};

pub(super) struct Blend {
    pub first: u32,
    pub knots: Vec<f32>,
    pub zero: usize,
}

struct Channel<'a> {
    id: i64,
    blend: Blend,
    initial: f32,
    targets: Vec<&'a Node>,
}

pub(super) struct Shapes<'a> {
    channels: Vec<Channel<'a>>,
    first: u32,
    heads: Vec<u32>,
    links: Vec<(u32, f32)>,
}

impl<'a> Shapes<'a> {
    pub fn new(graph: &Graph<'a>, id: i64, points: usize, scene: &Scene) -> Result<Self> {
        let mut first = scene.rig.targets.len() as u32;
        let mut channels = Vec::new();
        for (deformer, _) in graph
            .children(id)
            .filter(|(_, n)| n.text(2) == "BlendShape")
        {
            for (id, channel) in graph
                .children(deformer)
                .filter(|(_, n)| n.text(2) == "BlendShapeChannel")
            {
                let full = channel
                    .get("FullWeights")
                    .map(Node::floats)
                    .transpose()?
                    .unwrap_or_default();
                let mut targets: Vec<_> = graph
                    .children(id)
                    .filter(|(_, n)| n.text(2) == "Shape")
                    .map(|(_, v)| v)
                    .collect();
                if targets.is_empty() {
                    continue;
                }
                let count = targets.len();
                let mut keys: Vec<_> = targets
                    .drain(..)
                    .enumerate()
                    .map(|(i, n)| {
                        let level = full
                            .get(i)
                            .copied()
                            .filter(|&v| v != 0.)
                            .unwrap_or((i + 1) as f32 * 100. / count as f32);
                        (level, n)
                    })
                    .collect();
                keys.sort_by(|a, b| a.0.total_cmp(&b.0));
                let mut knots = Vec::with_capacity(count + 1);
                for (level, target) in keys {
                    knots.push(level);
                    targets.push(target);
                }
                let zero = knots.partition_point(|&k| k < 0.);
                knots.insert(zero, 0.);
                if !knots.iter().all(|v| v.is_finite()) || knots.windows(2).any(|v| v[0] >= v[1]) {
                    return Err(Error::Input);
                }
                let initial = if let Some(v) = channel.property("DeformPercent") {
                    v.number(4)?
                } else {
                    channel
                        .get("DeformPercent")
                        .map_or(Ok(0.), |n| n.number(0))?
                };
                channels.push(Channel {
                    id,
                    initial,
                    targets,
                    blend: Blend { first, knots, zero },
                });
                first = first.checked_add(count as u32).ok_or(Error::Capacity)?;
            }
        }
        Ok(Self {
            first: scene.vertices.len() as u32,
            heads: if channels.is_empty() {
                Vec::new()
            } else {
                vec![0; points]
            },
            links: Vec::new(),
            channels,
        })
    }

    pub fn vertex(&mut self, point: usize, scale: f32) {
        if let Some(head) = self.heads.get_mut(point) {
            self.links.push((*head, scale));
            *head = self.links.len() as u32;
        }
    }

    pub fn emit(self, scene: &mut Scene, motion: &mut Motion, world: Transform) -> Result<()> {
        for channel in self.channels {
            let mut initial = vec![0.; channel.targets.len()];
            blend(
                &channel.blend.knots,
                channel.blend.zero,
                channel.initial,
                &mut initial,
            )?;
            for (shape, weight) in channel.targets.into_iter().zip(initial) {
                let points = shape.get("Indexes").map(Node::ints).transpose()?;
                let deltas = shape.get("Vertices").map(Node::floats).transpose()?;
                let normals = shape.get("Normals").map(Node::floats).transpose()?;
                let count = points.as_ref().map_or_else(
                    || {
                        if deltas.is_some() {
                            self.heads.len()
                        } else {
                            0
                        }
                    },
                    |v| v.len(),
                );
                let deltas = deltas.unwrap_or_default();
                if count != 0 && deltas.len() != count * 3
                    || normals.as_ref().is_some_and(|v| v.len() != count * 3)
                {
                    return Err(Error::Input);
                }
                for (j, &xyz) in deltas.as_chunks::<3>().0.iter().take(count).enumerate() {
                    let point = points.as_ref().map_or(j, |v| v[j] as usize);
                    let mut local = *self.heads.get(point).ok_or(Error::Input)?;
                    let p = world.direction(xyz);
                    let normal = normals
                        .as_ref()
                        .map(|v| world.normal(v.as_chunks::<3>().0[j]))
                        .filter(|v| length_squared(*v) > 0.);
                    if normal.is_none() && length_squared(p) == 0. {
                        continue;
                    }
                    while local != 0 {
                        let (next, scale) = self.links[local as usize - 1];
                        let rig = &mut scene.rig;
                        if let Some(n) = normal {
                            let n = n * scale;
                            rig.directions.resize(rig.offsets.len(), [0; 8]);
                            rig.directions
                                .push(pack_directions([n.x, n.y, n.z, 0., 0., 0., 0., 0.])?);
                        }
                        rig.offsets.push(MorphDelta {
                            index: self.first + local - 1,
                            position: p.to_array(),
                        });
                        local = next;
                    }
                }
                let name = scene.label(shape.label())?;
                scene.rig.end(name, weight);
            }
            motion
                .blends
                .entry(channel.id)
                .or_default()
                .push(channel.blend);
        }
        Ok(())
    }
}
