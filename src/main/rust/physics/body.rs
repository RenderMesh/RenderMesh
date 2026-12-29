use super::{motion, volume::Block};
use crate::schema::{Error, Result};
use glam::DVec3;

const CONTACT: f64 = 1e-6;

struct Body<'a> {
    local: &'a [Block],
    walls: &'a [Block],
    position: DVec3,
    velocity: DVec3,
}

#[derive(Clone, Copy)]
struct Flight {
    velocity: DVec3,
    gravity: f64,
    drag: f64,
}

impl Flight {
    fn factor(self, t: f64) -> f64 {
        if self.drag == 0.0 {
            t
        } else {
            -(-self.drag * t).exp_m1() / self.drag
        }
    }

    fn travel(self, t: f64) -> DVec3 {
        let factor = self.factor(t);
        let rate = self.drag * t;
        let drop = if rate < 1e-6 {
            t * t * (0.5 - rate / 6.0)
        } else {
            (t - factor) / self.drag
        };
        self.velocity * factor - DVec3::Y * (self.gravity * drop)
    }

    fn speed(self, t: f64) -> DVec3 {
        self.velocity * (-self.drag * t).exp() - DVec3::Y * (self.gravity * self.factor(t))
    }

    fn monotone(self, remaining: f64) -> f64 {
        if self.velocity.y * self.gravity <= 0.0 {
            return remaining;
        }
        let time = self.velocity.y / self.gravity;
        let apex = if self.drag == 0.0 {
            time
        } else {
            (time * self.drag).ln_1p() / self.drag
        };
        if apex > 0.0 {
            apex.min(remaining)
        } else {
            remaining
        }
    }

    fn crossing(self, axis: usize, span: f64, delta: f64, fraction: f64) -> f64 {
        if !(0.0..1.0).contains(&fraction) || fraction == 0.0 {
            return fraction;
        }
        if axis != 1 || self.gravity == 0.0 {
            let rate = self.drag * span;
            return if rate == 0.0 {
                fraction
            } else {
                -(fraction * (-rate).exp_m1()).ln_1p() / rate
            };
        }
        let goal = delta * fraction;
        let (mut low, mut high) = (0.0_f64, span);
        for _ in 0..48 {
            let mid = low.midpoint(high);
            if (self.travel(mid).y < goal) == (delta > 0.0) {
                low = mid;
            } else {
                high = mid;
            }
        }
        low / span
    }
}

impl Body<'_> {
    fn supported(&self) -> Result<bool> {
        let hit = motion::first(
            self.local,
            self.position,
            DVec3::NEG_Y * CONTACT,
            self.walls,
            |_, t| t,
        )?;
        Ok(hit.is_some_and(|(axis, _)| axis == 1))
    }

    fn step(&mut self, dt: f64, gravity: f64, drag: f64, bounce: f64, friction: f64) -> Result<()> {
        let mut remaining = dt;
        let mut acceleration = gravity;
        for _ in 0..16 {
            if remaining <= 0.0 {
                break;
            }
            let flight = Flight {
                velocity: self.velocity,
                gravity: acceleration,
                drag,
            };
            let span = if self.walls.is_empty() {
                remaining
            } else {
                flight.monotone(remaining)
            };
            let delta = flight.travel(span);
            if !delta.is_finite() {
                return Err(Error::Input);
            }
            let collision =
                motion::first(self.local, self.position, delta, self.walls, |axis, t| {
                    flight.crossing(axis, span, delta[axis], t)
                })?;
            let apex = span < remaining;
            let elapsed = collision.map_or(span, |(_, fraction)| span * fraction);
            self.position += flight.travel(elapsed);
            self.velocity = flight.speed(elapsed);
            remaining -= elapsed;
            let Some((axis, _)) = collision else {
                if apex {
                    self.velocity.y = 0.0;
                }
                continue;
            };
            let incoming = self.velocity[axis];
            self.velocity[axis] = -bounce * incoming;
            if axis == 1 {
                let upward = delta.y < 0.0;
                if incoming == 0.0
                    || bounce < 1.0 && self.velocity.y.abs() <= acceleration.abs() * dt * 0.5
                {
                    self.velocity.y = 0.0;
                    if (acceleration > 0.0) == upward {
                        acceleration = 0.0;
                    }
                }
                let speed = self.velocity.x.hypot(self.velocity.z);
                if upward && speed > 0.0 {
                    let load = if acceleration == 0.0 {
                        gravity.max(0.0) * remaining
                    } else {
                        0.0
                    };
                    let loss = friction * ((self.velocity.y - incoming).abs() + load);
                    let retained = (1.0 - loss / speed).max(0.0);
                    self.velocity.x *= retained;
                    self.velocity.z *= retained;
                }
            }
        }
        if remaining > 0.0 || !self.position.is_finite() || !self.velocity.is_finite() {
            return Err(Error::Input);
        }
        Ok(())
    }
}

pub fn advance(local: &[u8], obstacles: &[u8], frame: &[u8], out: &mut [u8]) -> Result<usize> {
    let local = Block::parse(local)?;
    if local.is_empty() {
        return Err(Error::Layout);
    }
    let walls = Block::parse(obstacles)?;
    let params = bytemuck::try_from_bytes::<[f64; 12]>(frame).map_err(|_| Error::Layout)?;
    let &[
        x,
        y,
        z,
        vx,
        vy,
        vz,
        dt,
        gravity,
        drag,
        bounce,
        friction,
        steps,
    ] = params;
    if !params.iter().all(|x| x.is_finite())
        || !(0.0..=1.0).contains(&bounce)
        || !(0.0..=1.0).contains(&dt)
        || drag < 0.0
        || friction < 0.0
        || !(1.0..=60.0).contains(&steps)
        || steps.fract() != 0.0
    {
        return Err(Error::Input);
    }
    let result = bytemuck::try_from_bytes_mut::<[f64; 7]>(out).map_err(|_| Error::Layout)?;
    let mut body = Body {
        local,
        walls,
        position: DVec3::new(x, y, z),
        velocity: DVec3::new(vx, vy, vz),
    };
    for _ in 0..steps as u32 {
        body.step(dt, gravity, drag, bounce, friction)?;
    }
    let grounded = body.velocity.y == 0.0 && body.supported()?;
    result[..3].copy_from_slice(&body.position.to_array());
    result[3..6].copy_from_slice(&body.velocity.to_array());
    result[6] = f64::from(grounded);
    Ok(out.len())
}

#[cfg(test)]
mod tests {
    use super::*;
    use bytemuck::{bytes_of, bytes_of_mut};

    #[test]
    fn restitution_uses_velocity_at_the_contact_instant() {
        let local = Block {
            min: DVec3::ZERO,
            max: DVec3::ONE,
        };
        let floor = Block {
            min: DVec3::splat(-100.),
            max: DVec3::new(100., 0., 100.),
        };
        let dt = 1.0 / 60.0;
        for vy in [-1., -4., -12.] {
            for fraction in [0.0, 0.01, 0.35, 0.5, 0.98] {
                for e in [0., 0.5, 1.] {
                    let time = fraction * dt;
                    let height = -vy * time + 9.81 * time * time / 2.;
                    let mut body = Body {
                        local: &[local],
                        walls: &[floor],
                        position: DVec3::Y * height,
                        velocity: DVec3::new(1., vy, 0.),
                    };
                    body.step(dt, 9.81, 0.0, e, 0.0).unwrap();
                    let rest = if e == 0.0 { 0.0 } else { dt - time };
                    let reflected = -(vy - 9.81 * time) * e;
                    assert!((body.velocity.y - (reflected - 9.81 * rest)).abs() < 1e-10);
                    assert!(
                        (body.position.y - rest * (reflected - 9.81 * rest / 2.)).abs() < 1e-10
                    );
                }
            }
        }
    }

    #[test]
    fn drag_converges_to_ballistic_motion_and_substeps_compose() {
        let bounds = [0.0f64, 0., 0., 1., 1., 1.];
        for drag in [0., 1e-10, 1e-5, 0.2, 10.] {
            let mut reference = [0.0; 7];
            for steps in [1., 2., 10., 60.] {
                let frame = [
                    0.0,
                    0.,
                    0.,
                    1.,
                    2.,
                    3.,
                    1.0 / steps,
                    10.,
                    drag,
                    0.,
                    0.,
                    steps,
                ];
                let mut actual = [0.0f64; 7];
                advance(
                    bytes_of(&bounds),
                    &[],
                    bytes_of(&frame),
                    bytes_of_mut(&mut actual),
                )
                .unwrap();
                if steps == 1.0 {
                    reference = actual;
                    if drag == 0.0 {
                        assert_eq!(actual, [1., -3., 3., 1., -8., 3., 0.]);
                    }
                }
                for (a, b) in actual.into_iter().zip(reference) {
                    assert!((a - b).abs() < 1e-8, "{drag} {steps} {a} != {b}");
                }
            }
        }
    }

    #[test]
    fn compound_sweeps_and_support_respect_gaps() {
        let leg = |z: f64| Block {
            min: DVec3::new(-0.25, 0., z - 0.25),
            max: DVec3::new(0.25, 1., z + 0.25),
        };
        let post = Block {
            min: DVec3::splat(-0.25),
            max: DVec3::splat(0.25),
        };
        let mut actual = [0.0f64; 7];
        for index in -16_i32..=16 {
            let z = f64::from(index) / 8.;
            let mut legs = [leg(z - 1.), leg(z + 1.)];
            let touches = (z.abs() - 1.).abs() < 0.5;
            for _ in 0..2 {
                let moving = [-2.0f64, 0., 0., 4., 0., 0., 1., 0., 0., 0., 0., 1.];
                advance(
                    bytes_of(&legs),
                    bytes_of(&post),
                    bytes_of(&moving),
                    bytes_of_mut(&mut actual),
                )
                .unwrap();
                assert_eq!(actual[0], if touches { -0.5 } else { 2.0 });
                let resting = [0.0f64, 0.25, 0., 0., 0., 0., 1., 0., 0., 0., 0., 1.];
                advance(
                    bytes_of(&legs),
                    bytes_of(&post),
                    bytes_of(&resting),
                    bytes_of_mut(&mut actual),
                )
                .unwrap();
                assert_eq!(actual[6], f64::from(touches));
                legs.reverse();
            }
        }
    }

    #[test]
    fn invalid_step_preserves_caller_state() {
        let bounds = [0.0f64, 0., 0., 1., 1., 1.];
        let mut output = [19.0f64; 7];
        for invalid in [0.0, 0.5, -1.0, 61.0, f64::NAN] {
            let mut frame = [0.0f64; 12];
            frame[11] = invalid;
            assert!(matches!(
                advance(
                    bytes_of(&bounds),
                    &[],
                    bytes_of(&frame),
                    bytes_of_mut(&mut output)
                ),
                Err(Error::Input)
            ));
            assert_eq!(output, [19.0; 7]);
        }
    }
}
