pub mod bounds;
mod curve;
pub mod deform;
pub mod pivot;
pub mod sampling;

use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::{Affine3A, Mat4, Quat, Vec3, Vec4};

type Matrix = [f32; 16];

use crate::schema::Bone;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Sphere {
    center: [f32; 3],
    radius: f32,
    spherical_margin: f32,
    extended: u32,
}

pub fn compose(a: Mat4, b: Mat4) -> Mat4 {
    let axis = |v: Vec4| a.x_axis * v.x + (a.y_axis * v.y + a.z_axis * v.z);
    let t = b.w_axis;
    let shift = a.x_axis * t.x + (a.y_axis * t.y + (a.z_axis * t.z + a.w_axis));
    Mat4::from_cols(axis(b.x_axis), axis(b.y_axis), axis(b.z_axis), shift)
}

pub fn solve(layout: &[u8], deltas: &[u8], targets: &mut [u8], output: &mut [u8]) -> Result<usize> {
    let bones = read::<Bone>(layout)?;
    let local = read::<Matrix>(deltas)?;
    let output = write::<Matrix>(output)?;
    let count = bones.len();
    if !(1..=65536).contains(&count) || local.len() != count || output.len() != count * 2 {
        return Err(Error::Layout);
    }
    let overrides = if targets.is_empty() {
        &mut [][..]
    } else if targets.len() == deltas.len() {
        write::<Matrix>(targets)?
    } else {
        return Err(Error::Layout);
    };
    let (world, palette) = output.split_at_mut(count);
    let mut active = false;
    let mut modified = 0;
    for (slot, bone) in bones.iter().enumerate() {
        let i = bone.index as usize;
        if i >= count || bone.parent < -1 || bone.parent >= slot as i32 {
            return Err(Error::Input);
        }
        let parent = if bone.parent == -1 {
            Mat4::IDENTITY
        } else {
            Mat4::from_cols_array(&world[bones[bone.parent as usize].index as usize])
        };
        let mut delta = local[i];
        if let Some(target) = overrides.get_mut(i) {
            if target[15] != 0.0 {
                let base = Affine3A::from_mat4(compose(parent, Mat4::from_cols_array(&bone.rest)));
                if base.matrix3.determinant() == 0.0 {
                    return Err(Error::Input);
                }
                let transform = compose(Mat4::from(base.inverse()), Mat4::from_cols_array(target));
                delta = if transform == Mat4::IDENTITY {
                    [0.0; 16]
                } else {
                    transform.to_cols_array()
                };
            }
            *target = delta;
        }
        let transform = if delta[15] == 0.0 {
            parent
        } else {
            modified += 1;
            let base = compose(parent, Mat4::from_cols_array(&bone.rest));
            let moved = compose(base, Mat4::from_cols_array(&delta));
            compose(moved, Mat4::from_cols_array(&bone.inverse))
        };
        let skin = if bone.bound == 0 {
            transform
        } else {
            compose(transform, Mat4::from_cols_array(&bone.binding))
        };
        if !skin.is_finite() {
            return Err(Error::Input);
        }
        world[i] = transform.to_cols_array();
        palette[i] = skin.to_cols_array();
        active |= !skin.abs_diff_eq(Mat4::IDENTITY, 1e-6);
    }
    Ok((modified << 1) | usize::from(active))
}

fn stretch(m: Mat4) -> f32 {
    let x = m.x_axis.truncate();
    let y = m.y_axis.truncate();
    let z = m.z_axis.truncate();
    let xy = x.dot(y).abs();
    let xz = x.dot(z).abs();
    let yz = y.dot(z).abs();
    (x.length_squared() + xy + xz)
        .max(y.length_squared() + xy + yz)
        .max(z.length_squared() + xz + yz)
        .sqrt()
}

pub fn bounds(palette: &[u8], source: &[u8], boxes: &[u8], output: &mut [u8]) -> Result<usize> {
    let [sphere] = read::<Sphere>(source)? else {
        return Err(Error::Layout);
    };
    let origin = Vec3::from_array(sphere.center);
    let radius = sphere.radius;
    let mut scale = 1.0_f32;
    let mut extent = radius;
    let mut translation = 0.0_f32;
    let matrices = read::<Matrix>(palette)?;
    if !boxes.is_empty() {
        bounds::transform(matrices, boxes, output)?;
    }
    for matrix in matrices {
        let m = Mat4::from_cols_array(matrix);
        if m == Mat4::IDENTITY {
            continue;
        }
        if sphere.extended != 0 {
            translation = translation.max(m.w_axis.truncate().length_squared());
        }
        let s = stretch(m);
        scale = scale.max(s);
        extent = extent.max(m.transform_point3(origin).distance(origin) + radius * s);
    }
    if sphere.extended != 0 {
        let shift = translation.sqrt();
        extent =
            extent.max(radius + 2.0 * origin.length() + shift + shift.max(sphere.spherical_margin));
    }
    if !scale.is_finite() || !extent.is_finite() {
        return Err(Error::Input);
    }
    Ok(((scale.to_bits() as usize) << 32) | (extent - radius).to_bits() as usize)
}

fn rotation(matrix: Mat4, output: &mut [f32]) {
    let real = Quat::from_mat4(&matrix).normalize();
    let translation = matrix.w_axis.truncate();
    if !real.is_finite()
        || !Mat4::from_rotation_translation(real, translation).abs_diff_eq(matrix, 1e-4)
    {
        output.fill(0.0);
        return;
    }
    let dual = Quat::from_vec4((translation * 0.5).extend(0.0)) * real;
    output[..4].copy_from_slice(&real.to_array());
    output[4..].copy_from_slice(&dual.to_array());
}

pub fn pack(palette: &[u8], _: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let matrices = read::<Matrix>(palette)?;
    let rows = write::<f32>(output)?;
    if matrices.is_empty() || !rows.len().is_multiple_of(matrices.len()) {
        return Err(Error::Layout);
    }
    let stride = rows.len() / matrices.len();
    if !matches!(stride, 8 | 12 | 20) {
        return Err(Error::Layout);
    }
    for (source, row) in matrices.iter().zip(rows.chunks_exact_mut(stride)) {
        let m = Mat4::from_cols_array(source);
        if stride >= 12 {
            row[..12].copy_from_slice(&m.transpose().to_cols_array()[..12]);
        }
        if stride != 12 {
            rotation(m, &mut row[stride - 8..]);
        }
    }
    Ok(output.len())
}

const _: () = assert!(size_of::<Bone>() == 208);
const _: () = assert!(size_of::<Sphere>() == 24);
