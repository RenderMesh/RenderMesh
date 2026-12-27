use super::Matrix;
use crate::schema::{Error, Result, Vertex, read, write};
use bytemuck::{Pod, Zeroable};
use glam::{Mat4, Vec3};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Bounds {
    min: Vec3,
    max: Vec3,
}

impl Bounds {
    const EMPTY: Self = Self {
        min: Vec3::INFINITY,
        max: Vec3::NEG_INFINITY,
    };

    fn include(&mut self, point: Vec3) {
        self.min = self.min.min(point);
        self.max = self.max.max(point);
    }
}

pub fn build(vertices: &[u8], influences: &[u8], _: &[u8], out: &mut [u8]) -> Result<usize> {
    let vertices = read::<Vertex>(vertices)?;
    let weights = read::<[u32; 4]>(influences)?;
    let boxes = write::<Bounds>(out)?;
    if vertices.len() != weights.len() || boxes.len() < 2 {
        return Err(Error::Layout);
    }
    boxes.fill(Bounds::EMPTY);
    let (rest, joints) = boxes.split_last_mut().ok_or(Error::Layout)?;
    for (v, links) in vertices.iter().zip(weights) {
        let p = Vec3::from_array(v.position);
        if !p.is_finite() {
            return Err(Error::Input);
        }
        let mut weighted = false;
        for &link in links {
            if link >> 16 != 0 {
                joints
                    .get_mut((link & 65535) as usize)
                    .ok_or(Error::Input)?
                    .include(p);
                weighted = true;
            }
        }
        if !weighted {
            rest.include(p);
        }
    }
    Ok(vertices.len())
}

pub(super) fn transform(matrices: &[Matrix], input: &[u8], out: &mut [u8]) -> Result<()> {
    let (rest, joints) = read::<Bounds>(input)?.split_last().ok_or(Error::Layout)?;
    let [result] = write::<Bounds>(out)? else {
        return Err(Error::Layout);
    };
    if joints.len() != matrices.len() {
        return Err(Error::Layout);
    }
    let mut bounds = *rest;
    for (b, matrix) in joints.iter().zip(matrices) {
        if b.min.x > b.max.x {
            continue;
        }
        let m = Mat4::from_cols_array(matrix);
        let c = m.transform_point3((b.min + b.max) * 0.5);
        let h = (b.max - b.min) * 0.5;
        let radius = m.x_axis.truncate().abs() * h.x
            + m.y_axis.truncate().abs() * h.y
            + m.z_axis.truncate().abs() * h.z;
        bounds.include(c - radius);
        bounds.include(c + radius);
    }
    let pad = (bounds.min.abs().max(bounds.max.abs()) + Vec3::ONE) * 0.0001;
    *result = Bounds {
        min: bounds.min - pad,
        max: bounds.max + pad,
    };
    Ok(())
}
