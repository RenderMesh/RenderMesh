use crate::plan::Scene;
use crate::plan::light_grid::{self, Texel};
use crate::plan::lighting::CUBE_AXES;
use crate::plan::view::View;
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::camera::rh::{
    proj::{directx, opengl},
    view::look_to_mat4,
};
use glam::{Mat4, Vec3};

const PROFILE_TEXELS: usize = 12;
const SHARED_THRESHOLD: usize = 32;
const HISTORY_THRESHOLD: usize = 48;

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct State {
    limit: u32,
    profiles: u32,
    texels: u32,
    flags: u32,
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Profile {
    batch: u32,
    zero_to_one: u32,
    center: [f32; 3],
    radius: f32,
}

pub fn prepare(input: &[u8], frame: &[u8], state: &mut [u8], target: &mut [u8]) -> Result<usize> {
    let scene = Scene::read(input, frame)?;
    let (header, state) = state
        .split_at_mut_checked(size_of::<State>())
        .ok_or(Error::Layout)?;
    let [header] = write::<State>(header)? else {
        return Err(Error::Layout);
    };
    let profiles = write::<Profile>(state)?;
    let mut candidates = 0;
    for batch in scene.batches {
        if batch.emits() {
            candidates += batch.count as usize;
        }
    }
    let limit = (header.limit as usize).min(i32::MAX as usize / 16);
    let required = limit.min(1 + candidates * 4 + light_grid::capacity(candidates));
    let output = write::<Texel>(target)?;
    if output.len() < required {
        return Ok(required * 16);
    }
    let output = &mut output[..required];
    let previous = header.texels as usize;
    let mut changed = previous == 0 || previous > output.len();
    let mut reference = [[0.0; 4]; 3];
    let mut shared = true;
    let mut active = 0;
    let mut written = 0;
    let view = View::new(scene.camera);
    for (index, (batch, instances)) in scene.groups().enumerate() {
        if !batch.emits() || batch.radius <= 0.0 || !batch.radius.is_finite() {
            continue;
        }
        let start = written;
        let offset = active * PROFILE_TEXELS;
        for instance in instances {
            let placement = view.place(batch, instance);
            let reach = placement.radius as f32 * 12.0;
            let reach_squared = reach * reach;
            if reach <= 1e-6
                || !reach_squared.is_finite()
                || !view.intersects(placement.center, f64::from(reach))
            {
                continue;
            }
            let position = placement.center.as_vec3();
            if !position.is_finite() {
                continue;
            }
            let i = 1 + written * 4;
            let record = output.get_mut(i..i + 4).ok_or(Error::Capacity)?;
            let axes = placement.axes * f64::from(batch.radius);
            let side = if axes.determinant() < 0.0 { -1.0 } else { 1.0 };
            let orientation = [
                axes.x_axis.as_vec3().extend(offset as f32).to_array(),
                axes.y_axis.as_vec3().extend(side).to_array(),
                axes.z_axis.as_vec3().extend(0.0).to_array(),
            ];
            if written == 0 {
                reference = orientation;
            } else if shared {
                shared = orientation == reference;
            }
            let next = [
                position.extend(reach_squared).to_array(),
                orientation[0],
                orientation[1],
                orientation[2],
            ];
            if record != next {
                changed = true;
                record.copy_from_slice(&next);
            }
            written += 1;
        }
        if written != start {
            if offset + PROFILE_TEXELS > limit.min(1 << f32::MANTISSA_DIGITS) {
                return Err(Error::Capacity);
            }
            *profiles.get_mut(active).ok_or(Error::Capacity)? = Profile {
                batch: index as u32,
                zero_to_one: scene.camera.zero_to_one,
                center: batch.center,
                radius: batch.radius,
            };
            active += 1;
        }
    }
    header.profiles = active as u32;
    if written == 0 {
        header.texels = 0;
        header.flags = 0;
        return Ok(0);
    }
    changed |= output[0][0].abs() != written as f32 || previous < 1 + 4 * written;
    header.flags = u32::from(changed)
        | (u32::from(shared && written >= SHARED_THRESHOLD) << 1)
        | (u32::from(written >= HISTORY_THRESHOLD) << 2);
    if changed {
        output[0] = [0.0; 4];
        header.texels = light_grid::index(output, written, 0, true) as u32;
    }
    Ok(header.texels as usize * size_of::<Texel>())
}

pub fn views(input: &[u8], _: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let [profile] = read::<Profile>(input)? else {
        return Err(Error::Layout);
    };
    let faces = write::<[f32; 16]>(output)?;
    if faces.len() < CUBE_AXES.len() {
        return Err(Error::Capacity);
    }
    let r = profile.radius;
    let center = Vec3::from_array(profile.center);
    if !r.is_finite() || r <= 0.0 || !center.is_finite() {
        return Err(Error::Input);
    }
    let ortho = if profile.zero_to_one == 0 {
        opengl::orthographic
    } else {
        directx::orthographic
    };
    let clip = ortho(-r, r, -r, r, 0.0, 2.0 * r);
    for (face, axis) in faces.iter_mut().zip(CUBE_AXES) {
        let up = if axis.y == 0.0 { Vec3::Y } else { Vec3::Z };
        let view = look_to_mat4(Vec3::ZERO, -axis, up);
        *face = (clip * view * Mat4::from_translation(-center - axis * r)).to_cols_array();
    }
    Ok(CUBE_AXES.len() * size_of::<[f32; 16]>())
}

const _: () = assert!(size_of::<Profile>() == 24);
