use super::{Frame, Particle, Triangle};
use crate::physics::squared;
use crate::schema::{Error, Result};
use bytemuck::{Pod, Zeroable};
use std::collections::HashMap;
use std::collections::hash_map::Entry;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Link {
    pub(super) first: u32,
    pub(super) second: u32,
    pub(super) length: f64,
    pub(super) compliance: f64,
    accumulated: f64,
}

pub(super) fn build(
    frame: &Frame,
    particles: &[Particle],
    faces: &[Triangle],
    links: &mut [Link],
) -> Result<usize> {
    let mut count = 0;
    let mut join = |first: u32, second: u32, stiffness: f32| -> Result<()> {
        let a = &particles[first as usize];
        let b = &particles[second as usize];
        if first == second || stiffness <= 0.0 || (a.pinned != 0 && b.pinned != 0) {
            return Ok(());
        }
        let link = links.get_mut(count).ok_or(Error::Capacity)?;
        let length = squared(a.rest - b.rest).sqrt() * frame.scale;
        let compliance = 1e-6 * (f64::from(stiffness.clamp(1e-5, 1.0)).recip() - 1.0);
        *link = Link {
            first,
            second,
            length,
            compliance,
            accumulated: 0.0,
        };
        count += 1;
        Ok(())
    };
    if frame.flags & Frame::ROPE != 0 {
        let mut seen = vec![false; particles.len()];
        let (mut last, mut previous) = (None, None);
        for &i in faces.as_flattened() {
            if std::mem::replace(&mut seen[i as usize], true) {
                continue;
            }
            if let Some(a) = last {
                join(a, i, frame.stretch)?;
            }
            if let Some(a) = previous {
                join(a, i, frame.bend)?;
            }
            previous = last;
            last = Some(i);
        }
    } else {
        let mut edges = HashMap::with_capacity(faces.len() * 3 / 2);
        for &[a, b, c] in faces {
            for (first, second, opposite) in [(a, b, c), (b, c, a), (c, a, b)] {
                let key = (first.min(second), first.max(second));
                match edges.entry(key) {
                    Entry::Occupied(e) => join(opposite, *e.get(), frame.bend)?,
                    Entry::Vacant(e) => {
                        e.insert(opposite);
                        join(first, second, frame.stretch)?;
                    }
                }
            }
        }
    }
    Ok(count)
}

pub(super) fn solve(
    links: &mut [Link],
    particles: &mut [Particle],
    frame: &Frame,
    first: bool,
) -> Result<()> {
    let mass = frame.inverse_mass;
    let squared_time = frame.dt * frame.dt;
    for link in links {
        let (a, b) = (link.first as usize, link.second as usize);
        if a.max(b) >= particles.len() {
            return Err(Error::Input);
        }
        if first {
            link.accumulated = 0.0;
        }
        let delta = particles[b].position - particles[a].position;
        let length = squared(delta).sqrt();
        if length < 1e-10 {
            continue;
        }
        let alpha = link.compliance / squared_time;
        let weight = if particles[a].pinned != 0 || particles[b].pinned != 0 {
            mass
        } else {
            mass * 2.0
        };
        let amount = -(length - link.length + alpha * link.accumulated) / (weight + alpha);
        link.accumulated += amount;
        let correction = delta * (amount * mass / length);
        if particles[a].pinned == 0 {
            particles[a].position -= correction;
        }
        if particles[b].pinned == 0 {
            particles[b].position += correction;
        }
    }
    Ok(())
}

const _: () = assert!(size_of::<Link>() == 32);
