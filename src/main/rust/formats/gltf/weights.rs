use super::accessor::{Attribute, FLOAT, UNSIGNED_BYTE, UNSIGNED_SHORT};
use super::geometry::Source;
use crate::formats::json::*;
use crate::formats::rig::Rig;
use crate::formats::weights::{Influence, pack};
use crate::schema::{Error, Result};

#[derive(Clone, Copy)]
pub(super) struct Binding {
    pub start: u32,
    pub size: u32,
}

struct Set<'a> {
    joints: Attribute<'a>,
    weights: Attribute<'a>,
}

impl Set<'_> {
    fn read(&self, id: u32, binding: Binding) -> Result<[Influence; 4]> {
        let joints = self.joints.vector::<4>(id)?;
        let weights = self.weights.vector::<4>(id)?;
        if joints.iter().any(|&j| j as u32 >= binding.size) || weights.iter().any(|&w| w < 0.0) {
            return Err(Error::Input);
        }
        Ok(std::array::from_fn(|i| Influence {
            joint: binding.start + joints[i] as u32,
            weight: weights[i],
        }))
    }
}

pub(super) struct Weights<'a> {
    binding: Binding,
    sets: Vec<Set<'a>>,
}

impl<'a> Weights<'a> {
    pub fn load(source: &Source<'a, '_>, binding: Binding) -> Result<Self> {
        if binding.start >= 65536 || binding.size > 65536 - binding.start {
            return Err(Error::Input);
        }
        let mut sets = Vec::new();
        if binding.size > 0 {
            let fields = source.attributes.as_object().ok_or(Error::Input)?;
            let count = fields
                .iter()
                .filter(|(name, _)| name.starts_with("JOINTS_"))
                .count();
            if count == 0
                || count
                    != fields
                        .iter()
                        .filter(|(name, _)| name.starts_with("WEIGHTS_"))
                        .count()
            {
                return Err(Error::Input);
            }
            for n in 0..count {
                let joints = source
                    .attribute(&format!("JOINTS_{n}"), 4..=4)?
                    .ok_or(Error::Input)?;
                let weights = source
                    .attribute(&format!("WEIGHTS_{n}"), 4..=4)?
                    .ok_or(Error::Input)?;
                if !matches!(joints.layout.kind, UNSIGNED_BYTE | UNSIGNED_SHORT)
                    || joints.layout.normalized != 0
                    || !matches!(
                        (weights.layout.kind, weights.layout.normalized),
                        (UNSIGNED_BYTE | UNSIGNED_SHORT, 1) | (FLOAT, 0)
                    )
                {
                    return Err(Error::Input);
                }
                sets.push(Set { joints, weights });
            }
        }
        Ok(Self { binding, sets })
    }

    pub fn emit(&self, rig: &mut Rig, first: usize, ids: &[u32]) -> Result<()> {
        rig.bounds[0] = rig.bounds[0].max(self.binding.start + self.binding.size.saturating_sub(1));
        rig.weights.resize(first, [0; 4]);
        rig.weights.reserve(ids.len());
        match self.sets.as_slice() {
            [] => rig.weights.resize(
                first + ids.len(),
                [self.binding.start | 0xffff0000, 0, 0, 0],
            ),
            [set] => {
                for &id in ids {
                    rig.weights.push(pack(set.read(id, self.binding)?)?);
                }
            }
            sets => {
                let mut entries = Vec::with_capacity(4 * sets.len());
                for &id in ids {
                    entries.clear();
                    for set in sets {
                        entries.extend(
                            set.read(id, self.binding)?
                                .into_iter()
                                .filter(|v| v.weight > 0.0),
                        );
                    }
                    let vertex = rig.weights.len() as u32;
                    let packed =
                        crate::formats::weights::combine(&entries, vertex, &mut rig.additional)?;
                    rig.weights.push(packed);
                }
            }
        }
        Ok(())
    }
}
