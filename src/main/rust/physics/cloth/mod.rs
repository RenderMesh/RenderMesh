pub(crate) mod checkpoint;
pub mod compute;
mod constraints;
mod contacts;

use super::{dot, squared};
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use constraints::Link;
use contacts::{Cell, Colliders};
use glam::{DAffine3, DVec3};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Frame {
    count: u32,
    iterations: u32,
    group: u32,
    excluded: u32,
    bodies: u32,
    flags: u32,
    steps: u32,
    linked_bodies: u32,
    damping: f64,
    drag: f64,
    lift: f64,
    friction: f64,
    scale: f64,
    inverse_mass: f64,
    margin: f64,
    dt: f64,
    previous_dt: f64,
    gravity: DVec3,
    wind: DVec3,
    inverse: DAffine3,
    stretch: f32,
    bend: f32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Particle {
    rest: DVec3,
    pinned: u64,
    target: DVec3,
    position: DVec3,
    previous: DVec3,
    normal: DVec3,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Vertex {
    position: [f32; 3],
    normal: u32,
}

type Triangle = [u32; 3];

impl Frame {
    const ROPE: u32 = 1;
    const RESET: u32 = 2;

    fn parse(bytes: &[u8]) -> Result<(&Self, &[Triangle])> {
        let (fields, faces) = bytes
            .split_at_checked(size_of::<Self>())
            .ok_or(Error::Layout)?;
        let frame = bytemuck::try_from_bytes::<Self>(fields).map_err(|_| Error::Layout)?;
        let triangles = read::<Triangle>(faces)?;
        if frame.count == 0
            || triangles.is_empty()
            || !frame.scale.is_finite()
            || frame.scale <= 0.0
        {
            return Err(Error::Input);
        }
        Ok((frame, triangles))
    }

    fn self_collision(&self) -> bool {
        self.margin > 0.0 && (self.excluded & self.group) == 0
    }

    fn integrate(&self, particles: &mut [Particle], remaining: u32, previous: f64) {
        let dt = self.dt;
        let inertia = if previous == 0.0 {
            0.0
        } else {
            dt / previous * self.damping
        };
        let fraction = 1.0 / f64::from(remaining);
        let acceleration = self.gravity * (dt * dt);
        let wind = self.drag > 0.0 || self.lift > 0.0;
        for p in particles {
            if p.pinned != 0 {
                p.previous = if remaining == 1 { p.target } else { p.position };
                p.position += (p.target - p.position) * fraction;
                continue;
            }
            let velocity = (p.position - p.previous) * inertia;
            p.previous = p.position;
            p.position += velocity;
            p.position += acceleration;
            if wind {
                let air = self.wind - velocity * dt.recip();
                let speed = squared(air).sqrt();
                if speed < 1e-8 {
                    continue;
                }
                let pressure = dot(air, p.normal);
                let amount = (dt * dt * pressure.abs()).min(dt);
                p.position += air * (amount * self.drag);
                let direction = p.normal - air * (pressure / (speed * speed));
                p.position += direction * (amount * self.lift * pressure);
            }
        }
    }
}

fn normals(points: &mut [Particle], triangles: &[Triangle]) -> Result<()> {
    for point in &mut *points {
        point.normal = DVec3::ZERO;
    }
    for &[a, b, c] in triangles {
        let (a, b, c) = (a as usize, b as usize, c as usize);
        if a.max(b).max(c) >= points.len() {
            return Err(Error::Input);
        }
        let origin = points[a].position;
        let normal = (points[b].position - origin).cross(points[c].position - origin);
        points[a].normal += normal;
        points[b].normal += normal;
        points[c].normal += normal;
    }
    for point in points {
        let norm = squared(point.normal);
        point.normal = if norm > 1e-20 {
            point.normal * norm.sqrt().recip()
        } else {
            DVec3::Y
        };
    }
    Ok(())
}

fn pack(value: f64) -> u32 {
    ((value.clamp(-1.0, 1.0) * 127.0 + 0.5).floor() as i32 as u32) & 255
}

fn publish(points: &[Particle], frame: &Frame, output: &mut [Vertex]) -> Result<usize> {
    let mut extent = 0.0_f64;
    let m = frame.inverse.matrix3;
    for (p, vertex) in points.iter().zip(output) {
        let v = p.position;
        let local =
            m.x_axis * v.x + (m.y_axis * v.y + (m.z_axis * v.z + frame.inverse.translation));
        let normal = m.x_axis * p.normal.x + (m.y_axis * p.normal.y + m.z_axis * p.normal.z);
        let unit = normal * squared(normal).sqrt().recip();
        let distance = squared(local);
        if !unit.is_finite() || !distance.is_finite() || distance > f64::from(f32::MAX).powi(2) {
            return Err(Error::Input);
        }
        extent = extent.max(distance);
        vertex.position = local.as_vec3().to_array();
        vertex.normal = pack(unit.x) | (pack(unit.y) << 8) | (pack(unit.z) << 16);
    }
    Ok(extent.to_bits() as usize)
}

pub fn build(layout: &[u8], data: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let (frame, triangles) = Frame::parse(layout)?;
    let points = read::<Particle>(data)?;
    if points.len() != frame.count as usize
        || triangles.as_flattened().iter().any(|i| *i >= frame.count)
    {
        return Err(Error::Input);
    }
    constraints::build(frame, points, triangles, write::<Link>(output)?)
}

pub fn sweep(_: &[u8], frame: &[u8], points: &mut [u8], out: &mut [u8]) -> Result<usize> {
    let mut sweep = super::terrain::Sweep::new(frame)?;
    for point in read::<Particle>(points)? {
        sweep.particle(point.position, point.previous);
    }
    sweep.finish(out)
}

pub fn step(layout: &[u8], scene: &[u8], state: &mut [u8], output: &mut [u8]) -> Result<usize> {
    let (frame, triangles) = Frame::parse(layout)?;
    let count = frame.count as usize;
    let surface = write::<Vertex>(output)?;
    if frame.steps > 60
        || !(1..=16).contains(&frame.iterations)
        || surface.len() != count
        || (frame.steps != 0 && !(frame.dt > 0.0 && frame.dt.is_finite()))
    {
        return Err(Error::Input);
    }
    let (particles, rest) = state
        .split_at_mut_checked(count * size_of::<Particle>())
        .ok_or(Error::Layout)?;
    let grid_size = if frame.self_collision() {
        count * size_of::<Cell>()
    } else {
        0
    };
    let (links, cells) = rest.split_at_mut(rest.len().checked_sub(grid_size).ok_or(Error::Layout)?);
    let particles = write::<Particle>(particles)?;
    let links = if links.is_empty() {
        &mut [][..]
    } else {
        write::<Link>(links)?
    };
    let cells = if cells.is_empty() {
        &mut [][..]
    } else {
        write::<Cell>(cells)?
    };
    let colliders = Colliders::parse(scene, frame)?;
    let mut previous = frame.previous_dt;
    if frame.flags & Frame::RESET != 0 {
        for p in &mut *particles {
            p.position = p.target;
            p.previous = p.target;
        }
        previous = 0.0;
        normals(particles, triangles)?;
    }
    for remaining in (1..=frame.steps).rev() {
        frame.integrate(particles, remaining, previous);
        previous = frame.dt;
        for pass in 0..frame.iterations {
            constraints::solve(links, particles, frame, pass == 0)?;
            if pass == frame.iterations / 2 || pass + 1 == frame.iterations {
                colliders.resolve(particles, cells, frame);
            }
        }
        normals(particles, triangles)?;
    }
    publish(particles, frame, surface)
}

const _: () = assert!(size_of::<Frame>() == 256);
const _: () = assert!(size_of::<Particle>() == 128);
const _: () = assert!(size_of::<Vertex>() == 16);
