use crate::formats::binary::Reader;
use crate::formats::scene::{Scene, Topology};
use crate::formats::vertices::snorm;
use crate::formats::weights::{Influence, pack};
use crate::schema::{Error, Result, Vertex};
use bytemuck::Zeroable;
use glam::Vec3;

impl Reader<'_> {
    fn joint(&mut self, width: u32) -> Result<u32> {
        Ok(self.signed(width)? as u32)
    }

    fn uv(&mut self) -> Result<[f32; 2]> {
        Ok([self.float()?, self.float()?])
    }

    fn fixed(&mut self) -> Result<[u32; 4]> {
        let a = self.index(2)?;
        let b = self.index(2)?;
        let factor = f32::from(self.byte()?) / 100.0;
        self.skip(1)?;
        pair(a, b, factor)
    }

    fn variable(&mut self, width: u32, vertex: usize, modes: &mut Modes<'_>) -> Result<[u32; 4]> {
        let method = self.byte()?;
        let weights = match method {
            0 => {
                let bone = self.joint(width)?;
                if bone > 65535 {
                    return Err(Error::Input);
                }
                [bone | 0xffff_0000, 0, 0, 0]
            }
            1 | 3 => {
                let weights = pair(self.joint(width)?, self.joint(width)?, self.float()?)?;
                if method == 3 {
                    modes.spherical(vertex, self.point()?, self.point()?, self.point()?)?;
                }
                weights
            }
            2 | 4 => {
                let mut set = [Influence::zeroed(); 4];
                for entry in &mut set {
                    entry.joint = self.joint(width)?;
                }
                for entry in &mut set {
                    entry.weight = self.float()?;
                    if entry.weight < 0.0 || (entry.weight > 0.0 && entry.joint > 65535) {
                        return Err(Error::Input);
                    }
                }
                if method == 4 {
                    modes.set(vertex, u32::MAX)?;
                }
                pack(set)?
            }
            _ => return Err(Error::Input),
        };
        self.skip(4)?;
        Ok(weights)
    }
}

fn pair(a: u32, b: u32, factor: f32) -> Result<[u32; 4]> {
    if !(0.0..=1.0).contains(&factor) || (factor > 0.0 && a > 65535) || (factor < 1.0 && b > 65535)
    {
        return Err(Error::Input);
    }
    pack([
        Influence {
            joint: a,
            weight: factor,
        },
        Influence {
            joint: b,
            weight: 1.0 - factor,
        },
        Influence::zeroed(),
        Influence::zeroed(),
    ])
}

struct Modes<'a> {
    table: &'a mut Vec<u32>,
    count: usize,
    margin: f32,
}

impl Modes<'_> {
    fn set(&mut self, vertex: usize, mode: u32) -> Result<()> {
        if self.table.is_empty() {
            self.table.resize(self.count + 1, 0);
            self.table[0] = self.count as u32;
        }
        *self.table.get_mut(1 + vertex).ok_or(Error::Capacity)? = mode;
        Ok(())
    }

    fn spherical(&mut self, vertex: usize, center: Vec3, a: Vec3, b: Vec3) -> Result<()> {
        let offset = (a - b) * 0.5;
        let extension = 2.0 * center.length() + offset.length();
        if !extension.is_finite() {
            return Err(Error::Input);
        }
        let first = self.table.len().saturating_sub(self.count + 1);
        if first + 6 + self.count + 1 > i32::MAX as usize / 4 {
            return Err(Error::Capacity);
        }
        self.set(vertex, first as u32 + 1)?;
        self.table.extend(center.to_array().map(f32::to_bits));
        self.table.extend(offset.to_array().map(f32::to_bits));
        self.margin = self.margin.max(extension);
        Ok(())
    }
}

pub enum Layout {
    Fixed,
    Variable {
        bone: u32,
        index: u32,
        extra_uv: usize,
    },
}

pub fn read(source: &mut Reader<'_>, scene: &mut Scene, layout: Layout) -> Result<()> {
    let (stride, index, extra) = match layout {
        Layout::Fixed => (38, 2, 0),
        Layout::Variable {
            bone,
            index,
            extra_uv,
        } => (37 + bone as usize + extra_uv * 16, index, extra_uv),
    };
    let count = source.count(stride)?;
    if count == 0 {
        return if matches!(layout, Layout::Fixed) && source.u32()? == 0 {
            Ok(())
        } else {
            Err(Error::Input)
        };
    }
    scene.reserve(count)?;
    scene
        .rig
        .weights
        .try_reserve_exact(count)
        .map_err(|_| Error::Capacity)?;
    if extra > 0 {
        scene
            .rig
            .uv
            .try_reserve_exact(count)
            .map_err(|_| Error::Capacity)?;
    }
    let mut modes = Modes {
        table: &mut scene.rig.modes,
        count,
        margin: 0.0,
    };
    let mut max_joint = 0;
    for i in 0..count {
        let p = source.point()?;
        let normal = snorm(source.point()?, 0.0);
        scene.vertices.push(Vertex {
            position: p.to_array(),
            uv: source.uv()?,
            color: u32::MAX,
            normal,
        });
        scene.summary.include(p, u32::MAX, normal);
        if extra > 0 {
            scene.rig.uv.push(source.uv()?);
            source.skip(extra * 16 - 8)?;
        }
        let weights = match layout {
            Layout::Fixed => source.fixed()?,
            Layout::Variable { bone, .. } => source.variable(bone, i, &mut modes)?,
        };
        for joint in weights {
            max_joint = max_joint.max(joint & 0xffff);
        }
        scene.rig.weights.push(weights);
    }
    scene.rig.bounds = [max_joint, modes.margin.to_bits()];
    let corners = source.count(index as usize)?;
    if corners == 0 || !corners.is_multiple_of(3) {
        return Err(Error::Input);
    }
    for _ in 0..corners / 3 {
        let a = source.index(index)?;
        let b = source.index(index)?;
        let c = source.index(index)?;
        scene.indexed(Topology::Triangles, &[a, c, b])?;
    }
    Ok(())
}
