use super::Particle;
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::DVec3;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct RecordedParticle {
    position: DVec3,
    previous: DVec3,
    normal: DVec3,
}

pub fn transfer(_: &[u8], saved: &[u8], points: &mut [u8], out: &mut [u8]) -> Result<usize> {
    let particles = write::<Particle>(points)?;
    let size = particles.len() * size_of::<RecordedParticle>();
    if saved.is_empty() {
        if out.is_empty() {
            return Ok(size);
        }
        let frames = write::<RecordedParticle>(out)?;
        if frames.len() != particles.len() {
            return Err(Error::Layout);
        }
        for (frame, p) in frames.iter_mut().zip(particles) {
            *frame = RecordedParticle {
                position: p.position,
                previous: p.previous,
                normal: p.normal,
            };
        }
        return Ok(size);
    }
    let frames = read::<RecordedParticle>(saved)?;
    if frames.len() != particles.len() || !out.is_empty() {
        return Err(Error::Layout);
    }
    if frames
        .iter()
        .any(|f| !f.position.is_finite() || !f.previous.is_finite() || !f.normal.is_finite())
    {
        return Err(Error::Input);
    }
    for (p, frame) in particles.iter_mut().zip(frames) {
        p.position = frame.position;
        p.previous = frame.previous;
        p.normal = frame.normal;
    }
    Ok(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn topology_survives_restore_and_invalid_positions_do_not_mutate_particles() {
        let mut particle = Particle::zeroed();
        particle.position = DVec3::ONE;
        let mut data = RecordedParticle::zeroed();
        let target = bytemuck::bytes_of_mut(&mut data);
        transfer(&[], &[], bytemuck::bytes_of_mut(&mut particle), target).unwrap();
        particle.position = DVec3::ZERO;
        particle.pinned = 1;
        transfer(&[], target, bytemuck::bytes_of_mut(&mut particle), &mut []).unwrap();
        assert_eq!(particle.position, DVec3::ONE);
        assert_eq!(particle.pinned, 1);
        data.position.x = f64::NAN;
        assert!(
            transfer(
                &[],
                bytemuck::bytes_of(&data),
                bytemuck::bytes_of_mut(&mut particle),
                &mut []
            )
            .is_err()
        );
        assert_eq!(particle.position, DVec3::ONE);
    }
}
