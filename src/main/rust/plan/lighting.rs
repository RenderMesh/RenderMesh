use crate::plan::light_grid::{self, Texel};
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::camera::rh::{
    proj::{directx as zero_to_one, opengl},
    view::look_to_mat4,
};
use glam::{DVec3, Mat4, Vec3};
use std::f32::consts::{FRAC_PI_2, PI};

pub(super) const CUBE_AXES: [Vec3; 6] = [
    Vec3::X,
    Vec3::NEG_X,
    Vec3::Y,
    Vec3::NEG_Y,
    Vec3::Z,
    Vec3::NEG_Z,
];

const DIRECTIONAL: u32 = 0;
const POINT: u32 = 1;
const SPOT: u32 = 2;
const CELESTIAL: u32 = 4;
const SHADOW: u32 = 8;

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
pub(super) struct Light {
    position: [f64; 3],
    direction: [f32; 3],
    range: f32,
    color: [f32; 3],
    intensity: f32,
    radius: f32,
    inner: f32,
    outer: f32,
    flags: u32,
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Camera {
    eye: [f64; 3],
    distance: f32,
    zero_to_one: u32,
    resolution: u32,
    limit: u32,
    texels: u32,
    reserved: u32,
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
pub(super) struct Face {
    pub origin: [f64; 3],
    pub clip: [f32; 16],
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Atlas {
    count: u32,
    resolution: u32,
    columns: u32,
    changed: u32,
    receivers: u32,
    reserved: [u32; 3],
    faces: [Face; 16],
}

impl Light {
    pub(super) fn celestial(
        origin: DVec3,
        axis: Vec3,
        range: f32,
        color: Vec3,
        intensity: f32,
        radius: f32,
        shadows: bool,
    ) -> Self {
        Self {
            position: origin.to_array(),
            direction: axis.to_array(),
            range,
            color: color.to_array(),
            intensity,
            radius,
            inner: 0.0,
            outer: 0.0,
            flags: DIRECTIONAL | CELESTIAL | if shadows { SHADOW } else { 0 },
        }
    }

    fn kind(&self) -> u32 {
        self.flags & 3
    }

    fn near(&self) -> f32 {
        (self.range * 0.005).min(0.05)
    }

    fn axis(&self) -> Result<Vec3> {
        match self.kind() {
            POINT => Ok(Vec3::ZERO),
            SPOT | DIRECTIONAL => {
                let direction = Vec3::from_array(self.direction);
                if direction.length_squared() <= 1e-20 {
                    return Err(Error::Input);
                }
                direction.try_normalize().ok_or(Error::Input)
            }
            _ => Err(Error::Input),
        }
    }

    fn projection(&self, direction: Vec3, zero_to_one: bool) -> Mat4 {
        let up = if direction.y.abs() > 0.99 {
            Vec3::Z
        } else {
            Vec3::Y
        };
        let view = look_to_mat4(Vec3::ZERO, direction, up);
        let r = self.range;
        if self.kind() == DIRECTIONAL {
            let ortho = if zero_to_one {
                zero_to_one::orthographic
            } else {
                opengl::orthographic
            };
            return ortho(-r, r, -r, r, 0.0, 4.0 * r)
                * view
                * Mat4::from_translation(direction * (2.0 * r));
        }
        let angle = if self.kind() == POINT {
            FRAC_PI_2
        } else {
            self.outer * 2.0
        };
        let perspective = if zero_to_one {
            zero_to_one::perspective
        } else {
            opengl::perspective
        };
        perspective(angle, 1.0, self.near(), r) * view
    }

    fn pack(&self, target: &mut [Texel], p: Vec3, axis: Vec3, tile: f32) {
        let spot = self.kind() == SPOT;
        let outer = if spot {
            self.outer.cos()
        } else if self.flags & CELESTIAL != 0 {
            -3.0
        } else {
            -2.0
        };
        let scale = if spot {
            (self.inner.cos() - outer).max(1e-6).recip()
        } else if self.kind() == POINT && tile < 0.0 {
            -(self.radius * self.radius).max(1e-6)
        } else {
            0.0
        };
        let radiance = Vec3::from_array(self.color) * (self.intensity / PI);
        let range = if self.kind() == DIRECTIONAL {
            -self.range
        } else {
            self.range
        };
        target[0] = p.extend(range).to_array();
        target[1] = (-axis).extend(outer).to_array();
        target[2] = radiance.extend(scale).to_array();
        target[3] = [
            tile,
            self.radius,
            if spot { self.outer.tan() } else { 1.0 },
            self.near(),
        ];
    }
}

impl Atlas {
    fn add(&mut self, light: &Light, axis: Vec3, zero_to_one: bool) -> f32 {
        let n = if light.kind() == POINT { 6 } else { 1 };
        let first = self.count as usize;
        if light.flags & SHADOW == 0 || first + n > self.faces.len() {
            return -1.0;
        }
        let tolerance = if light.flags & CELESTIAL != 0 {
            0.25 / (light.range * self.resolution.max(1) as f32)
        } else {
            0.0
        };
        for (i, face) in self.faces[first..first + n].iter_mut().enumerate() {
            let dir = if n == 1 { axis } else { CUBE_AXES[i] };
            let clip = light.projection(dir, zero_to_one);
            if face.origin != light.position
                || !clip.abs_diff_eq(Mat4::from_cols_array(&face.clip), tolerance)
            {
                face.origin = light.position;
                face.clip = clip.to_cols_array();
                self.changed = 1;
            }
        }
        self.count += n as u32;
        first as f32
    }

    fn finish(&mut self, camera: &Camera, output: &mut [Texel]) {
        self.columns = self.count.isqrt().max(1);
        if self.columns * self.columns < self.count {
            self.columns += 1;
        }
        self.resolution = if self.count == 0 {
            1
        } else {
            let per_face = camera.limit.min(4096) / self.columns;
            camera.resolution.min(1 << per_face.ilog2())
        };
        for (face, result) in self.faces[..self.count as usize]
            .iter()
            .zip(output.as_chunks_mut::<4>().0)
        {
            result.copy_from_slice(face.clip.as_chunks::<4>().0);
        }
    }
}

pub fn prepare(source: &[u8], view: &[u8], memory: &mut [u8], target: &mut [u8]) -> Result<usize> {
    let lights = read::<Light>(source)?;
    let [camera] = read::<Camera>(view)? else {
        return Err(Error::Layout);
    };
    let [atlas] = write::<Atlas>(memory)? else {
        return Err(Error::Layout);
    };
    let eye = DVec3::from_array(camera.eye);
    if !eye.is_finite()
        || camera.distance.is_nan()
        || camera.distance <= 0.0
        || camera.limit < 4
        || !camera.resolution.is_power_of_two()
        || lights.len() > (1 << 24)
    {
        return Err(Error::Input);
    }
    let limit = (camera.texels as usize).min(i32::MAX as usize / 16);
    let slots = 1 + (lights.len() + atlas.faces.len()) * 4;
    let requested = limit.min(slots + light_grid::capacity(lights.len()));
    let output = write::<Texel>(target)?;
    if output.len() < requested {
        return Ok(requested * 16);
    }
    let output = &mut output[..requested];
    let previous = atlas.count;
    atlas.count = 0;
    atlas.changed = 0;
    atlas.receivers = 0;
    let mut count = 0;
    for source in lights {
        if source.intensity == 0.0 {
            continue;
        }
        let offset = DVec3::from_array(source.position) - eye;
        let color = Vec3::from_array(source.color);
        if !offset.is_finite()
            || !color.is_finite()
            || color.min_element() < 0.0
            || !(source.range > 0.0 && source.range.is_finite())
            || !(source.intensity > 0.0 && source.intensity.is_finite())
            || !(source.radius >= 0.0 && source.radius.is_finite())
            || source.kind() == SPOT
                && !(source.inner >= 0.0 && source.inner < source.outer && source.outer < FRAC_PI_2)
        {
            return Err(Error::Input);
        }
        let axis = source.axis()?;
        let distance = f64::from(source.range) + f64::from(camera.distance);
        if source.kind() != DIRECTIONAL && offset.length_squared() > distance * distance {
            continue;
        }
        let tile = atlas.add(source, axis, camera.zero_to_one != 0);
        if source.flags & CELESTIAL == 0 || tile >= 0.0 {
            atlas.receivers = 1;
        }
        let at = 1 + 4 * count;
        source.pack(
            output.get_mut(at..at + 4).ok_or(Error::Capacity)?,
            offset.as_vec3(),
            axis,
            tile,
        );
        count += 1;
    }
    if count == 0 {
        return Ok(0);
    }
    let faces = atlas.count as usize;
    if 1 + (count + faces) * 4 > output.len() {
        return Err(Error::Capacity);
    }
    atlas.changed |= u32::from(previous != atlas.count);
    atlas.finish(camera, &mut output[1 + count * 4..]);
    output[0] = [
        0.0,
        atlas.resolution as f32,
        atlas.columns as f32,
        if camera.zero_to_one != 0 { 1.0 } else { 0.5 },
    ];
    Ok(light_grid::index(output, count, faces, false) * 16)
}

const _: () = assert!(size_of::<Light>() == 72);
const _: () = assert!(size_of::<Camera>() == 48);
const _: () = assert!(size_of::<Face>() == 88);
const _: () = assert!(size_of::<Atlas>() == 1440);
