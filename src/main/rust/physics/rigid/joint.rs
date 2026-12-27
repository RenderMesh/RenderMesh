use super::body::{Binding, Bodies, orientation, vector};
use crate::physics::dot;
use crate::schema::{Error, Result};
use bytemuck::{Pod, Zeroable};
use glam::{DMat3, DQuat, DVec3};

const SPRING: u32 = 0;
const GENERIC: u32 = 1;
const POINT: u32 = 2;
const CONE: u32 = 3;
const SLIDER: u32 = 4;
const HINGE: u32 = 5;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Definition {
    first: i32,
    second: i32,
    kind: u32,
    position: [f32; 3],
    rotation: [f32; 3],
    min_travel: [f32; 3],
    max_travel: [f32; 3],
    min_angle: [f32; 3],
    max_angle: [f32; 3],
    linear_spring: [f32; 3],
    angular_spring: [f32; 3],
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Axis {
    pub low: f64,
    pub high: f64,
    pub stiffness: f64,
    pub accumulated: f64,
}

impl Axis {
    fn solve(&mut self, value: f64, dt: f64, weight: impl FnOnce() -> f64) -> f64 {
        let error = if self.low <= self.high {
            value - value.clamp(self.low, self.high)
        } else {
            0.0
        };
        let spring = error == 0.0 && self.stiffness > 0.0;
        if !spring && error.abs() < 1e-9 {
            return 0.0;
        }
        let weight = weight();
        if weight <= 1e-12 {
            return 0.0;
        }
        if !spring {
            return -error / weight;
        }
        let compliance = (self.stiffness * dt * dt).recip();
        let impulse = -(value + compliance * self.accumulated) / (weight + compliance);
        self.accumulated += impulse;
        impulse
    }
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Constraint {
    pub first: u32,
    pub second: u32,
    pub origin_a: DVec3,
    pub origin_b: DVec3,
    pub local_a: DQuat,
    pub local_b: DQuat,
    pub axes: [Axis; 6],
}

impl Definition {
    pub fn bind(
        &self,
        scale: f64,
        bindings: &[Binding],
        bodies: &Bodies<'_>,
    ) -> Result<Option<Constraint>> {
        let anchor = bindings.len() - 1;
        let index = |i: i32| match i {
            -1 => Ok(anchor),
            v if (v as usize) < anchor => Ok(v as usize),
            _ => Err(Error::Input),
        };
        let a = index(self.first)?;
        let b = index(self.second)?;
        let channels = [
            self.position,
            self.rotation,
            self.min_travel,
            self.max_travel,
            self.min_angle,
            self.max_angle,
            self.linear_spring,
            self.angular_spring,
        ];
        if self.kind > HINGE || !channels.iter().flatten().all(|x| x.is_finite()) {
            return Err(Error::Input);
        }
        if a == b || (bodies.motion[a].active == 0 && bodies.motion[b].active == 0) {
            return Ok(None);
        }
        let position = vector(self.position);
        let rotation = orientation(self.rotation);
        let origin = |i: usize| bindings[i].inverse.transform_point3(position) * scale;
        let local = |i: usize| DQuat::from_mat3(&bindings[i].inverse.matrix3) * rotation;
        let mut axes = [Axis::zeroed(); 6];
        for i in 0..3 {
            let travel = matches!(self.kind, SPRING | GENERIC) || self.kind == SLIDER && i == 0;
            if travel {
                axes[i].low = f64::from(self.min_travel[i]) * scale;
                axes[i].high = f64::from(self.max_travel[i]) * scale;
            }
            let angular = &mut axes[i + 3];
            if self.kind == POINT {
                angular.low = 1.0;
            } else if matches!(self.kind, SPRING | GENERIC | CONE)
                || self.kind == HINGE && i == 2
                || self.kind == SLIDER && i == 0
            {
                angular.low = self.min_angle[i].into();
                angular.high = self.max_angle[i].into();
            }
            if self.kind == SPRING {
                angular.stiffness = self.angular_spring[i].into();
                axes[i].stiffness = self.linear_spring[i].into();
            }
        }
        Ok(Some(Constraint {
            first: a as u32,
            second: b as u32,
            origin_a: origin(a),
            origin_b: origin(b),
            local_a: local(a),
            local_b: local(b),
            axes,
        }))
    }
}

impl Constraint {
    pub fn reset(&mut self) {
        for axis in &mut self.axes {
            axis.accumulated = 0.0;
        }
    }

    pub fn solve(&mut self, bodies: &mut Bodies<'_>, dt: f64) -> Result<()> {
        let (mut a, mut b) = bodies.pair(self.first as usize, self.second as usize)?;
        let arm_a = a.motion.rotation * self.origin_a;
        let arm_b = b.motion.rotation * self.origin_b;
        let separation = b.volume.center - a.volume.center + arm_b - arm_a;
        let basis = DMat3::from_quat(a.motion.rotation * self.local_a);
        if a.pinned() && b.pinned() {
            let bound = a.pivot_bound(arm_a) + b.pivot_bound(arm_b);
            let mut impulse = DVec3::ZERO;
            for (i, linear) in self.axes[..3].iter_mut().enumerate() {
                let axis = basis.col(i);
                impulse += axis * linear.solve(dot(separation, axis), dt, || bound);
            }
            a.turn(arm_a.cross(impulse), -1.0);
            b.turn(arm_b.cross(impulse), 1.0);
        } else {
            for (i, linear) in self.axes[..3].iter_mut().enumerate() {
                let axis = basis.col(i);
                let shift = linear.solve(dot(separation, axis), dt, || {
                    a.effective(arm_a, axis) + b.effective(arm_b, axis)
                });
                if shift != 0.0 {
                    a.shift(arm_a, axis, -shift);
                    b.shift(arm_b, axis, shift);
                }
            }
        }
        let frame = a.motion.rotation * self.local_a;
        let relative = frame.conjugate() * (b.motion.rotation * self.local_b);
        let [x, y, z, w] = relative.to_array();
        let angles = DVec3::new(
            (x * w - y * z).atan2(0.5 - x * x - y * y),
            (2.0 * (x * z + y * w)).clamp(-1.0, 1.0).asin(),
            (z * w - x * y).atan2(0.5 - y * y - z * z),
        );
        let basis = DMat3::from_quat(frame);
        for i in 0..3 {
            let axis = basis.col(i);
            let turn = self.axes[i + 3].solve(angles[i], dt, || {
                a.angular_weight(axis) + b.angular_weight(axis)
            });
            if turn != 0.0 {
                a.turn(axis, -turn);
                b.turn(axis, turn);
            }
        }
        Ok(())
    }
}

const _: () = assert!(size_of::<Definition>() == 108);
