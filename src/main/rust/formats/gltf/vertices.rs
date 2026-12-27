use super::accessor::Attribute;
use crate::formats::scene::Scene;
use crate::formats::transform::{Transform, length_squared};
use crate::formats::vertices::{color, snorm};
use crate::schema::{Error, Result, Vertex};
use glam::Vec3;

pub(super) struct Fields<'a> {
    pub positions: Attribute<'a>,
    pub uv: Option<Attribute<'a>>,
    pub normals: Option<Attribute<'a>>,
    pub colors: Option<Attribute<'a>>,
    pub tangents: Option<Attribute<'a>>,
    pub secondary: Option<Attribute<'a>>,
}

fn rgba(colors: &Attribute<'_>, id: u32) -> Result<u32> {
    let components = if colors.width() == 4 {
        colors.vector(id)?
    } else {
        let [r, g, b] = colors.vector(id)?;
        [r, g, b, 1.0]
    };
    Ok(color(components))
}

fn unit(v: Vec3) -> Result<Vec3> {
    let result = v * length_squared(v).sqrt().recip();
    if result.is_finite() {
        Ok(result)
    } else {
        Err(Error::Input)
    }
}

impl Fields<'_> {
    pub fn emit(&self, scene: &mut Scene, transform: &Transform, ids: &[u32]) -> Result<()> {
        scene.reserve(ids.len())?;
        let first = scene.vertices.len();
        let rig = &mut scene.rig;
        if self.tangents.is_some() {
            rig.tangents.resize(first, [0; 4]);
            rig.tangents.reserve(ids.len());
        }
        if self.secondary.is_some() {
            rig.uv.resize(first, [0.0; 2]);
            rig.uv.reserve(ids.len());
        }
        for &id in ids {
            let p = transform.point(self.positions.vector(id)?);
            if !p.is_finite() {
                return Err(Error::Input);
            }
            let normal = match self.normals {
                Some(view) => snorm(unit(transform.normal(view.vector(id)?))?, 0.0),
                None => [0; 4],
            };
            let color = match &self.colors {
                Some(view) => rgba(view, id)?,
                None => u32::MAX,
            };
            let uv = match self.uv {
                Some(view) => view.vector(id)?,
                None => [0.0; 2],
            };
            scene.summary.include(p, color, normal);
            scene.vertices.push(Vertex {
                position: p.to_array(),
                uv,
                color,
                normal,
            });
            if let Some(view) = self.tangents {
                let [x, y, z, sign] = view.vector(id)?;
                let t = transform.direction([x, y, z]);
                rig.tangents.push(if length_squared(t) == 0.0 {
                    [0; 4]
                } else {
                    if sign.abs() != 1.0 {
                        return Err(Error::Input);
                    }
                    snorm(unit(t)?, if transform.mirrored { -sign } else { sign })
                });
            }
            if let Some(view) = self.secondary {
                rig.uv.push(view.vector(id)?);
            }
        }
        Ok(())
    }
}
