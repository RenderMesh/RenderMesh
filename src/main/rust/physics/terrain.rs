use super::volume::Block;
use crate::schema::{Error, Result, read, write};
use glam::DVec3;

pub(super) struct Sweep {
    dt: f64,
    previous: f64,
    margin: DVec3,
    bounds: Block,
}

impl Sweep {
    pub fn new(frame: &[u8]) -> Result<Self> {
        let &[dt, previous, margin, gx, gy, gz, wx, wy, wz] =
            bytemuck::try_from_bytes::<[f64; 9]>(frame).map_err(|_| Error::Layout)?;
        if !(0.0..=1.0).contains(&dt)
            || !(0.0..=1.0).contains(&previous)
            || margin < 0.0
            || !read::<f64>(frame)?.iter().all(|x| x.is_finite())
        {
            return Err(Error::Input);
        }
        let gravity = DVec3::new(gx, gy, gz).abs() * (dt * dt);
        let wind = DVec3::new(wx, wy, wz).abs() * dt;
        Ok(Self {
            dt,
            previous,
            margin: gravity + wind + DVec3::splat(margin),
            bounds: Block {
                min: DVec3::splat(f64::INFINITY),
                max: DVec3::splat(f64::NEG_INFINITY),
            },
        })
    }

    pub fn body(&mut self, center: DVec3, velocity: DVec3, radius: f64) {
        let movement = velocity * self.dt;
        let pad = self.margin + DVec3::splat(radius);
        self.bounds.min = self
            .bounds
            .min
            .min(center + movement.min(DVec3::ZERO) - pad);
        self.bounds.max = self
            .bounds
            .max
            .max(center + movement.max(DVec3::ZERO) + pad);
    }

    pub fn particle(&mut self, point: DVec3, previous: DVec3) {
        let velocity = if self.previous == 0.0 {
            DVec3::ZERO
        } else {
            (point - previous) / self.previous
        };
        self.body(point, velocity, 0.0);
    }

    pub fn finish(self, out: &mut [u8]) -> Result<usize> {
        let [result] = write::<Block>(out)? else {
            return Err(Error::Layout);
        };
        if !self.bounds.valid() {
            return Err(Error::Input);
        }
        *result = self.bounds;
        Ok(size_of::<Block>())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sweep_contains_travel_in_both_directions_and_respects_particle_step_length() {
        let frame = [0.05f64, 0.025, 0., 0., -10., 0., 0., 0., 0.];
        let mut sweep = Sweep::new(bytemuck::bytes_of(&frame)).unwrap();
        sweep.body(DVec3::ZERO, DVec3::X * 80., 0.25);
        sweep.particle(-DVec3::X, DVec3::ZERO);
        assert_eq!(sweep.bounds.max.x, 4.25);
        assert_eq!(sweep.bounds.min.x, -3.);
        assert!(sweep.bounds.min.y <= -0.275);
        assert_eq!(sweep.bounds.max.z, 0.25);
    }
}
