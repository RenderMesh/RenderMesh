use crate::physics::volume::Volume;
use crate::physics::{dot, squared};
use crate::schema::{Error, Result};
use bytemuck::{Pod, Zeroable};
use glam::{DAffine3, DMat3, DMat4, DQuat, DVec3, EulerRot, Mat4};

pub(super) type Matrix = [f32; 16];

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Definition {
    group: u32,
    excluded: u32,
    mode: u32,
    shape: u32,
    bone: i32,
    mass: f32,
    damping: f32,
    angular: f32,
    rebound: f32,
    friction: f32,
    size: [f32; 3],
    position: [f32; 3],
    rotation: [f32; 3],
    bind: Matrix,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Binding {
    pub rest: DAffine3,
    pub inverse: DAffine3,
    pub bind: DAffine3,
    pub resistance: f64,
    pub angular: f64,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Goal {
    pub position: DVec3,
    pub rotation: DQuat,
    pub drag: f64,
    pub angular: f64,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Motion {
    pub rotation: DQuat,
    pub previous_rotation: DQuat,
    pub previous: DVec3,
    pub velocity: DVec3,
    pub spin: DVec3,
    pub inertia: DVec3,
    pub weight: f64,
    pub rebound: f64,
    pub friction: f64,
    pub active: u32,
    pub bone: i32,
}

pub(super) struct Body<'a> {
    pub volume: &'a mut Volume,
    pub motion: &'a mut Motion,
}

pub(super) struct Bodies<'a> {
    pub volumes: &'a mut [Volume],
    pub motion: &'a mut [Motion],
}

impl Bodies<'_> {
    pub fn get(&mut self, index: usize) -> Body<'_> {
        Body {
            volume: &mut self.volumes[index],
            motion: &mut self.motion[index],
        }
    }

    pub fn pair(&mut self, a: usize, b: usize) -> Result<(Body<'_>, Body<'_>)> {
        let [x, y] = self
            .volumes
            .get_disjoint_mut([a, b])
            .map_err(|_| Error::Layout)?;
        let [m, n] = self
            .motion
            .get_disjoint_mut([a, b])
            .map_err(|_| Error::Layout)?;
        Ok((
            Body {
                volume: x,
                motion: m,
            },
            Body {
                volume: y,
                motion: n,
            },
        ))
    }
}

pub(super) fn vector(value: [f32; 3]) -> DVec3 {
    DVec3::from_array(value.map(f64::from))
}

pub(super) fn orientation(value: [f32; 3]) -> DQuat {
    let [x, y, z] = value.map(f64::from);
    DQuat::from_euler(EulerRot::YXZ, y, x, z)
}

fn affine(matrix: &Matrix) -> DAffine3 {
    DAffine3::from_mat4(Mat4::from_cols_array(matrix).as_dmat4())
}

impl Definition {
    pub fn initialize(&self, scale: f64, body: Body<'_>, binding: &mut Binding) -> Result<()> {
        let size = vector(self.size).abs() * scale;
        let position = vector(self.position);
        let rotation = orientation(self.rotation);
        let bind = affine(&self.bind);
        let factors = [
            self.mass,
            self.damping,
            self.angular,
            self.rebound,
            self.friction,
        ];
        if self.mode > 2
            || self.group > 15
            || self.excluded > 65535
            || self.bone < -1
            || self.mass < 0.0
            || !factors.iter().all(|x| x.is_finite())
            || !size.is_finite()
            || !position.is_finite()
            || !rotation.is_finite()
            || !bind.is_finite()
        {
            return Err(Error::Input);
        }
        let (half, radius) = match self.shape {
            0 => (DVec3::ZERO, size.x),
            1 => (size, 0.0),
            2 => (DVec3::new(0.0, size.y * 0.5, 0.0), size.x),
            _ => return Err(Error::Input),
        };
        *body.volume = Volume {
            center: DVec3::ZERO,
            radius,
            half,
            reach: squared(half).sqrt() + radius,
            axes: DMat3::IDENTITY,
            group: 1 << self.group,
            excluded: self.excluded,
        };
        let active = self.mode != 0 && self.mass > 0.0;
        let inverse_mass = if active {
            f64::from(self.mass).recip()
        } else {
            0.0
        };
        let inertia = if self.shape == 0 {
            DVec3::splat(2.5 * inverse_mass / (radius * radius).max(1e-10))
        } else {
            let sides = half + DVec3::splat(radius);
            let [x, y, z] = (sides * sides).to_array();
            DVec3::splat(3.0 * inverse_mass)
                / DVec3::new(y + z, z + x, x + y).max(DVec3::splat(1e-10))
        };
        *body.motion = Motion {
            rotation: DQuat::IDENTITY,
            previous_rotation: DQuat::IDENTITY,
            inertia,
            weight: if self.mode == 2 { 0.0 } else { inverse_mass },
            rebound: f64::from(self.rebound.clamp(0.0, 1.0)),
            friction: self.friction.into(),
            active: u32::from(active),
            bone: self.bone,
            ..Motion::zeroed()
        };
        let rest = DAffine3::from_rotation_translation(rotation, position);
        *binding = Binding {
            rest,
            inverse: rest.inverse(),
            bind,
            resistance: 1.0 - f64::from(self.damping.clamp(0.0, 1.0)),
            angular: 1.0 - f64::from(self.angular.clamp(0.0, 1.0)),
        };
        Ok(())
    }
}

impl Binding {
    pub fn anchor() -> Self {
        Self {
            rest: DAffine3::IDENTITY,
            inverse: DAffine3::IDENTITY,
            bind: DAffine3::IDENTITY,
            resistance: 1.0,
            angular: 1.0,
        }
    }

    pub fn target(
        &self,
        world: DAffine3,
        motion: &Motion,
        palette: &[Matrix],
        dt: f64,
        reset: bool,
    ) -> Result<Goal> {
        let mut goal = Goal {
            position: DVec3::ZERO,
            rotation: DQuat::IDENTITY,
            drag: 1.0,
            angular: 1.0,
        };
        if motion.active != 0 {
            goal.angular = self.angular.powf(dt);
            if motion.weight > 0.0 {
                goal.drag = self.resistance.powf(dt);
            }
        }
        let bone = motion.bone;
        if !reset && motion.weight > 0.0 {
            return Ok(goal);
        }
        let pose = if bone < 0 {
            world
        } else {
            world * affine(palette.get(bone as usize).ok_or(Error::Input)?)
        };
        let target = pose * self.rest;
        goal.position = target.translation;
        if !goal.position.is_finite() {
            return Err(Error::Input);
        }
        if !reset && motion.active != 0 {
            return Ok(goal);
        }
        let basis = target.matrix3;
        let normalized = DMat3::from_cols(
            basis.x_axis.normalize(),
            basis.y_axis.normalize(),
            basis.z_axis.normalize(),
        );
        goal.rotation = DQuat::from_mat3(&normalized).normalize();
        if !goal.rotation.is_finite() {
            return Err(Error::Input);
        }
        Ok(goal)
    }

    pub fn write(&self, transform: DAffine3, inverse: DAffine3, out: &mut Matrix) -> Result<()> {
        let world = DMat4::from(inverse * transform * self.bind).as_mat4();
        if !world.is_finite() {
            return Err(Error::Input);
        }
        *out = world.to_cols_array();
        Ok(())
    }
}

fn rotate(rotation: DQuat, twist: DVec3, factor: f64) -> DQuat {
    let half = twist * (0.5 * factor);
    let square = squared(half);
    if square == 0.0 {
        return rotation;
    }
    let (sin, cos) = if square * square < 24e-8 {
        (1.0 - square / 6.0, 1.0 - square * 0.5)
    } else {
        let length = square.sqrt();
        let (s, c) = length.sin_cos();
        (s / length, c)
    };
    (DQuat::from_xyzw(half.x * sin, half.y * sin, half.z * sin, cos) * rotation).normalize()
}

impl Body<'_> {
    pub fn anchor(&mut self) {
        *self.motion = Motion {
            bone: -1,
            rotation: DQuat::IDENTITY,
            ..Motion::zeroed()
        };
        *self.volume = Volume {
            axes: DMat3::IDENTITY,
            ..Volume::zeroed()
        };
    }

    pub fn reset(&mut self, target: &Goal) {
        self.volume.center = target.position;
        self.motion.rotation = target.rotation;
        self.motion.velocity = DVec3::ZERO;
        self.motion.spin = DVec3::ZERO;
        self.volume.axes = DMat3::from_quat(self.motion.rotation);
    }

    pub fn begin(&mut self, goal: &Goal, gravity: DVec3, dt: f64, fraction: f64) {
        let m = &mut self.motion;
        m.previous = self.volume.center;
        m.previous_rotation = m.rotation;
        if m.weight == 0.0 {
            self.volume.center += (goal.position - self.volume.center) * fraction;
        } else {
            m.velocity = m.velocity * goal.drag + gravity * dt;
            self.volume.center += m.velocity * dt;
        }
        if m.active == 0 {
            m.rotation = if fraction == 1.0 {
                goal.rotation
            } else {
                m.rotation.slerp(goal.rotation, fraction).normalize()
            };
            self.volume.axes = DMat3::from_quat(m.rotation);
        } else {
            m.spin *= goal.angular;
            m.rotation = rotate(m.rotation, m.spin, dt);
        }
    }

    pub fn finish(&mut self, dt: f64) -> Result<()> {
        let m = &mut self.motion;
        if m.active == 0 {
            return Ok(());
        }
        m.velocity = (self.volume.center - m.previous) / dt;
        let mut delta = m.rotation * m.previous_rotation.conjugate();
        if delta.w < 0.0 {
            delta = -delta;
        }
        let v = delta.xyz();
        let length = squared(v).sqrt();
        m.spin = if length > 1e-10 {
            v * (2.0 * length.atan2(delta.w) / (length * dt))
        } else {
            DVec3::ZERO
        };
        if !m.velocity.is_finite() || !m.rotation.is_finite() || !m.spin.is_finite() {
            return Err(Error::Input);
        }
        Ok(())
    }

    pub fn active(&self) -> bool {
        self.motion.active != 0
    }

    pub fn angular_weight(&self, direction: DVec3) -> f64 {
        if !self.active() {
            return 0.0;
        }
        let axis = self.motion.rotation.conjugate() * direction;
        dot(axis * axis, self.motion.inertia)
    }

    pub fn effective(&self, arm: DVec3, direction: DVec3) -> f64 {
        self.motion.weight + self.angular_weight(arm.cross(direction))
    }

    pub fn pinned(&self) -> bool {
        self.motion.weight == 0.0
    }

    pub fn pivot_bound(&self, arm: DVec3) -> f64 {
        self.motion.inertia.max_element() * squared(arm)
    }

    fn response(&self, axis: DVec3) -> DVec3 {
        let r = self.motion.rotation;
        r * ((r.conjugate() * axis) * self.motion.inertia)
    }

    pub fn turn(&mut self, axis: DVec3, amount: f64) {
        if self.active() {
            self.motion.rotation = rotate(self.motion.rotation, self.response(axis), amount);
        }
    }

    pub fn shift(&mut self, arm: DVec3, direction: DVec3, amount: f64) {
        if self.active() {
            self.volume.center += direction * (amount * self.motion.weight);
            self.turn(arm.cross(direction), amount);
        }
    }

    pub fn separate(&mut self, arm: DVec3, axis: DVec3, amount: f64, overlap: f64) {
        if !self.active() {
            return;
        }
        let angular = self.response(arm.cross(axis));
        let linear = axis * self.motion.weight;
        self.volume.center += linear * amount;
        self.motion.rotation = rotate(self.motion.rotation, angular, amount);
        if overlap != 0.0 {
            self.motion.previous += linear * overlap;
            self.motion.previous_rotation = rotate(self.motion.previous_rotation, angular, overlap);
        }
        self.volume.axes = DMat3::from_quat(self.motion.rotation);
    }

    pub fn displacement(&self, arm: DVec3) -> DVec3 {
        let motion = &self.motion;
        let previous = motion.previous_rotation * (motion.rotation.conjugate() * arm);
        (arm - previous) + self.volume.center - motion.previous
    }

    pub fn push(&mut self, point: DVec3, impulse: DVec3) {
        if self.active() {
            self.motion.velocity += impulse * self.motion.weight;
            self.motion.spin += self.response((point - self.volume.center).cross(impulse));
        }
    }
}

const _: () = assert!(size_of::<Definition>() == 140);
