use bytemuck::{Pod, Zeroable};
use glam::{DMat3, DMat4, DVec3, DVec4, Mat4};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Instance {
    pub columns: [[f64; 3]; 4],
    pub tint: [f32; 3],
    pub light: i32,
    pub index: u32,
    pub flags: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Camera {
    pub clip: [f32; 16],
    pub origin: [f64; 3],
    pub fog: f64,
    pub shadow_distance: f64,
    pub entity_pass: u32,
    pub zero_to_one: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Batch {
    pub center: [f32; 3],
    pub radius: f32,
    pub count: u32,
    pub flags: u32,
}

impl Batch {
    pub fn sorted(&self) -> bool {
        self.flags & 1 != 0
    }

    pub fn casts_shadow(&self) -> bool {
        self.flags & 4 != 0
    }

    pub fn emits(&self) -> bool {
        self.flags & 2 != 0
    }
}

pub struct Placement {
    pub axes: DMat3,
    pub offset: DVec3,
    pub center: DVec3,
    pub radius: f64,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Rows(pub [[f32; 4]; 4]);

pub struct View {
    planes: [DVec4; 6],
    eye: DVec3,
    fog: f64,
    shadow_distance: f64,
}

pub struct Visible {
    pub rows: Rows,
    pub distance_squared: f64,
    pub clipped: bool,
    pub fogged: bool,
}

impl Instance {
    const CASTS_SHADOW: u32 = 1;
    const ORTHONORMAL: u32 = 2;

    pub fn casts_shadow(&self) -> bool {
        self.flags & Self::CASTS_SHADOW != 0
    }

    fn stretch(&self, x: DVec3, y: DVec3, z: DVec3) -> f64 {
        if self.flags & Self::ORTHONORMAL != 0 {
            return 1.0;
        }
        let xy = x.dot(y).abs();
        let xz = x.dot(z).abs();
        let yz = y.dot(z).abs();
        (x.length_squared() + xy + xz)
            .max(y.length_squared() + xy + yz)
            .max(z.length_squared() + xz + yz)
            .sqrt()
    }
}

impl View {
    pub fn new(camera: &Camera) -> Self {
        let m: DMat4 = Mat4::from_cols_array(&camera.clip).as_dmat4().transpose();
        let near = if camera.zero_to_one == 0 {
            m.w_axis + m.z_axis
        } else {
            m.z_axis
        };
        let planes = [
            m.w_axis + m.x_axis,
            m.w_axis - m.x_axis,
            m.w_axis + m.y_axis,
            m.w_axis - m.y_axis,
            near,
            m.w_axis - m.z_axis,
        ]
        .map(|p| {
            let length = p.truncate().length();
            if length > 0.0 { p / length } else { DVec4::W }
        });
        Self {
            planes,
            eye: DVec3::from_array(camera.origin),
            fog: camera.fog,
            shadow_distance: camera.shadow_distance,
        }
    }

    pub fn place(&self, batch: &Batch, instance: &Instance) -> Placement {
        let [x, y, z, translation] = instance.columns.map(DVec3::from_array);
        let offset = translation - self.eye;
        let [a, b, c] = batch.center.map(f64::from);
        Placement {
            axes: DMat3::from_cols(x, y, z),
            offset,
            center: offset + x * a + y * b + z * c,
            radius: f64::from(batch.radius) * instance.stretch(x, y, z),
        }
    }

    pub fn intersects(&self, center: DVec3, radius: f64) -> bool {
        let point = center.extend(1.0);
        self.planes.iter().all(|plane| plane.dot(point) >= -radius)
    }

    pub fn intersects_box(&self, bounds: &[f32; 6], instance: &Instance) -> bool {
        let [x, y, z, translation] = instance.columns.map(DVec3::from_array);
        let axes = DMat3::from_cols(x, y, z);
        let [a, b, c, d, e, f] = bounds.map(f64::from);
        let min = DVec3::new(a, b, c);
        let max = DVec3::new(d, e, f);
        if !min.is_finite() || !max.is_finite() || !min.cmple(max).all() {
            return true;
        }
        let center = (translation - self.eye + axes * ((min + max) * 0.5)).extend(1.0);
        let half = (max - min) * 0.5;
        self.planes.iter().all(|plane| {
            let extent = (axes.transpose() * plane.truncate()).abs().dot(half);
            plane.dot(center) >= -extent
        })
    }

    pub fn visible(&self, batch: &Batch, instance: &Instance) -> Option<Visible> {
        let Placement {
            axes,
            offset,
            center,
            radius,
        } = self.place(batch, instance);
        let center = center.extend(1.0);
        if !center.is_finite() || !radius.is_finite() || radius < 0.0 {
            return None;
        }
        let distance_squared = center.truncate().length_squared();
        let mut clipped = false;
        for plane in self.planes {
            let d = plane.dot(center);
            if d < -radius {
                let reach = radius + self.shadow_distance;
                if self.shadow_distance <= 0.0
                    || !instance.casts_shadow()
                    || distance_squared > reach * reach
                {
                    return None;
                }
                clipped = true;
                break;
            }
            clipped |= d < radius;
        }
        let remaining = self.fog - radius;
        let fogged = remaining <= 0.0 || distance_squared >= remaining * remaining;
        let [r, g, b] = instance.tint;
        let row = |i| axes.row(i).extend(offset[i]).as_vec4().to_array();
        Some(Visible {
            rows: Rows([row(0), row(1), row(2), [r, g, b, instance.light as f32]]),
            distance_squared,
            clipped,
            fogged,
        })
    }
}

const _: () = assert!(size_of::<Instance>() == 120);
const _: () = assert!(size_of::<Camera>() == 112);
const _: () = assert!(size_of::<Batch>() == 24);
const _: () = assert!(size_of::<Rows>() == 64);
