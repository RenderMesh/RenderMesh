use super::accessor::Attribute;
use super::vertices::Fields;
use crate::formats::rig::Rig;
use crate::formats::transform::{Transform, length_squared};
use crate::schema::{Error, MorphDelta, Result, pack_directions};
use glam::Vec3;

pub(super) struct Delta<'a> {
    pub position: Option<Attribute<'a>>,
    pub normal: Option<Attribute<'a>>,
    pub tangent: Option<Attribute<'a>>,
}

impl Delta<'_> {
    pub fn emit(
        &self,
        rig: &mut Rig,
        transform: &Transform,
        map: &[u32],
        mesh_start: u32,
        base: &Fields<'_>,
    ) -> Result<()> {
        if self.position.is_none() && self.normal.is_none() && self.tangent.is_none() {
            return Ok(());
        }
        let normals = self.normal.zip(base.normals);
        let tangents = self.tangent.zip(base.tangents);
        if self.normal.is_some() != normals.is_some()
            || self.tangent.is_some() != tangents.is_some()
        {
            return Err(Error::Input);
        }
        let directions = normals.is_some() || tangents.is_some();
        for (i, &vertex) in map.iter().enumerate() {
            if vertex <= mesh_start {
                continue;
            }
            let id = i as u32;
            let p = match self.position {
                Some(view) => transform.direction(view.vector(id)?),
                None => Vec3::ZERO,
            };
            let n = match normals {
                Some((view, base)) => {
                    transform.normal(view.vector(id)?)
                        * length_squared(transform.normal(base.vector(id)?))
                            .sqrt()
                            .recip()
                }
                None => Vec3::ZERO,
            };
            let t = match tangents {
                Some((view, base)) => {
                    transform.direction(view.vector(id)?)
                        * length_squared(transform.direction(base.vector(id)?))
                            .sqrt()
                            .recip()
                }
                None => Vec3::ZERO,
            };
            if length_squared(p) == 0.0 && length_squared(n) == 0.0 && length_squared(t) == 0.0 {
                continue;
            }
            if !p.is_finite() {
                return Err(Error::Input);
            }
            rig.offsets.push(MorphDelta {
                index: vertex - 1,
                position: p.to_array(),
            });
            if directions {
                if rig.directions.len() + 1 != rig.offsets.len() {
                    rig.directions.resize(rig.offsets.len() - 1, [0; 8]);
                }
                rig.directions
                    .push(pack_directions([n.x, n.y, n.z, 0.0, t.x, t.y, t.z, 0.0])?);
            }
        }
        Ok(())
    }
}
