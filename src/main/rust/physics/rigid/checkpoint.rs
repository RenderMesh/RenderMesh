use super::Layout;
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::{DMat3, DQuat, DVec3};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct RecordedBody {
    position: DVec3,
    rotation: DQuat,
    velocity: DVec3,
    spin: DVec3,
    order: u64,
}

pub fn transfer(header: &[u8], saved: &[u8], storage: &mut [u8], out: &mut [u8]) -> Result<usize> {
    let [layout] = read::<Layout>(header)? else {
        return Err(Error::Layout);
    };
    let mut rig = layout.open(storage)?;
    let count = layout.bodies as usize;
    let size = count * size_of::<RecordedBody>();
    if saved.is_empty() {
        if out.is_empty() {
            return Ok(size);
        }
        let frames = write::<RecordedBody>(out)?;
        if frames.len() != count {
            return Err(Error::Layout);
        }
        for (i, frame) in frames.iter_mut().enumerate() {
            let body = rig.bodies.get(i);
            *frame = RecordedBody {
                position: body.volume.center,
                rotation: body.motion.rotation,
                velocity: body.motion.velocity,
                spin: body.motion.spin,
                order: rig.order[i].into(),
            };
        }
        return Ok(size);
    }
    let frames = read::<RecordedBody>(saved)?;
    if frames.len() != count || !out.is_empty() {
        return Err(Error::Layout);
    }
    let mut seen = vec![false; count];
    for frame in frames {
        if frame.order >= count as u64
            || std::mem::replace(&mut seen[frame.order as usize], true)
            || !frame.position.is_finite()
            || !frame.velocity.is_finite()
            || !frame.spin.is_finite()
            || !frame.rotation.is_normalized()
        {
            return Err(Error::Input);
        }
    }
    for (i, frame) in frames.iter().enumerate() {
        let body = rig.bodies.get(i);
        body.volume.center = frame.position;
        body.volume.axes = DMat3::from_quat(frame.rotation);
        body.motion.rotation = frame.rotation;
        body.motion.velocity = frame.velocity;
        body.motion.spin = frame.spin;
        rig.order[i] = frame.order as u32;
    }
    Ok(0)
}
