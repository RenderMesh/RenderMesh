use super::{
    Matrix, compose,
    curve::Interval,
    pivot::{Pivot, Scales},
};
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::{Mat4, Quat, Vec3, Vec4};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Track {
    index: u32,
    translation: u32,
    rotation: u32,
    scale: u32,
    offset: [f32; 3],
    orientation: [f32; 4],
    stretch: [f32; 3],
    inverse: Matrix,
}

impl Track {
    pub fn new(
        index: u32,
        keys: [u32; 3],
        offset: [f32; 3],
        orientation: [f32; 4],
        stretch: [f32; 3],
    ) -> Result<Self> {
        let [x, y, z, w] = orientation;
        let inv = (x * x + (y * y + (z * z + w * w))).sqrt().recip();
        let q = Quat::from_array(orientation.map(|v| v * inv));
        let local = affine(Vec3::from_array(stretch), q, Vec3::from_array(offset));
        let inverse = inverse_affine(local);
        if !inverse.is_finite() || keys == [0; 3] {
            return Err(Error::Input);
        }
        let [translation, rotation, scale] = keys;
        Ok(Self {
            index,
            translation,
            rotation,
            scale,
            offset,
            orientation: q.to_array(),
            stretch,
            inverse: inverse.to_cols_array(),
        })
    }

    pub fn pivoted(index: u32, at: u32, local: Mat4) -> Result<Self> {
        let inverse = inverse_affine(local);
        if !inverse.is_finite() {
            return Err(Error::Input);
        }
        Ok(Self {
            index,
            translation: at,
            rotation: u32::MAX,
            inverse: inverse.to_cols_array(),
            ..Self::zeroed()
        })
    }

    pub fn index(&self) -> u32 {
        self.index
    }

    fn sample(&self, pool: &[f32], time: f32, scales: &mut Scales) -> Result<Matrix> {
        let local = if self.rotation == u32::MAX {
            Pivot::sample(pool, self.translation, time, scales)?
        } else {
            let vector = |key, default| {
                if key == 0 {
                    Ok(Vec3::from_array(default))
                } else {
                    Interval::select(pool, key, time)?.vector()
                }
            };
            let rotation = if self.rotation == 0 {
                Quat::from_array(self.orientation)
            } else {
                Interval::select(pool, self.rotation, time)?.rotation()?
            };
            affine(
                vector(self.scale, self.stretch)?,
                rotation,
                vector(self.translation, self.offset)?,
            )
        };
        let delta = compose(Mat4::from_cols_array(&self.inverse), local);
        if !delta.is_finite() {
            return Err(Error::Input);
        }
        Ok(if delta == Mat4::IDENTITY {
            [0.0; 16]
        } else {
            delta.to_cols_array()
        })
    }
}

pub fn inverse_affine(matrix: Mat4) -> Mat4 {
    let [a, b, c, t] = matrix.to_cols_array_2d().map(|v| Vec3::from_slice(&v));
    let z = a.cross(b);
    let inv = (z.z * c.z + z.y * c.y + z.x * c.x).recip();
    let minor = |u: Vec3, v: Vec3| {
        (u.x * v.z * t.y - u.x * v.y * t.z + u.y * v.x * t.z - u.y * v.z * t.x + u.z * v.y * t.x
            - u.z * v.x * t.y)
            * inv
    };
    let shift = Vec3::new(
        minor(b, c),
        minor(c, a),
        (a.z * b.y * t.x - a.y * b.z * t.x + a.x * b.z * t.y - a.z * b.x * t.y + a.y * b.x * t.z
            - a.x * b.y * t.z)
            * inv,
    );
    let basis = glam::Mat3::from_cols(b.cross(c), c.cross(a), z).transpose() * inv;
    Mat4::from_mat3_translation(basis, shift)
}

fn affine(scale: Vec3, q: Quat, shift: Vec3) -> Mat4 {
    let [x, y, z, w] = q.to_array();
    let (xx, yy, zz) = (2.0 * x * x, 2.0 * y * y, 2.0 * z * z);
    let (xy, xz, yz) = (2.0 * x * y, 2.0 * x * z, 2.0 * y * z);
    let (wx, wy, wz) = (2.0 * w * x, 2.0 * w * y, 2.0 * w * z);
    let [sx, sy, sz] = scale.to_array();
    Mat4::from_cols(
        Vec4::new(sx - (yy + zz) * sx, (xy + wz) * sx, (xz - wy) * sx, 0.0),
        Vec4::new((xy - wz) * sy, sy - (xx + zz) * sy, (yz + wx) * sy, 0.0),
        Vec4::new((xz + wy) * sz, (yz - wx) * sz, sz - (xx + yy) * sz, 0.0),
        shift.extend(1.0),
    )
}

pub fn sample(layout: &[u8], curves: &[u8], frame: &mut [u8], output: &mut [u8]) -> Result<usize> {
    let (header, records) = layout.split_at_checked(8).ok_or(Error::Layout)?;
    let [joints, weights] = read::<u32>(header)? else {
        return Err(Error::Layout);
    };
    let (joints, weights) = (*joints as usize, *weights as usize);
    let (tracks, shapes) = records
        .split_at_checked(joints * size_of::<Track>())
        .ok_or(Error::Layout)?;
    let tracks = read::<Track>(tracks)?;
    let shapes = read::<u32>(shapes)?;
    let pool = read::<f32>(curves)?;
    let deltas = write::<Matrix>(output)?;
    if joints > deltas.len() || deltas.len() > 65536 || (tracks.is_empty() && shapes.is_empty()) {
        return Err(Error::Layout);
    }
    let (values, temporary) = frame
        .split_at_mut_checked((weights + 1) * 4)
        .ok_or(Error::Capacity)?;
    let [time, values @ ..] = write::<f32>(values)? else {
        return Err(Error::Layout);
    };
    let time = *time;
    if !time.is_finite() {
        return Err(Error::Input);
    }
    let matrices = temporary
        .get_mut(..joints * size_of::<Matrix>())
        .ok_or(Error::Capacity)?;
    let matrices = write::<Matrix>(matrices)?;
    let mut scales = Scales::default();
    for (track, matrix) in tracks.iter().zip(matrices.iter_mut()) {
        if track.index as usize >= deltas.len() {
            return Err(Error::Input);
        }
        *matrix = track.sample(pool, time, &mut scales)?;
    }
    let mut remaining = values;
    for &key in shapes {
        let (slice, tail) = if key & super::pivot::BLEND != 0 {
            super::pivot::weights(pool, key, time, remaining)?
        } else {
            let segment = Interval::select(pool, key, time)?;
            let (slice, tail) = remaining
                .split_at_mut_checked(segment.width())
                .ok_or(Error::Layout)?;
            segment.blend(slice)?;
            (slice, tail)
        };
        if slice.iter().any(|v| !v.is_finite()) {
            return Err(Error::Input);
        }
        remaining = tail;
    }
    if !remaining.is_empty() {
        return Err(Error::Layout);
    }
    let mut changed = 0usize;
    let mut modified = 0i32;
    for (track, next) in tracks.iter().zip(matrices) {
        let current = &mut deltas[track.index as usize];
        if current != next {
            modified += i32::from(next[15] != 0.0) - i32::from(current[15] != 0.0);
            *current = *next;
            changed += 1;
        }
    }
    Ok((changed << 32) | modified as u32 as usize)
}

const _: () = assert!(size_of::<Track>() == 120);
