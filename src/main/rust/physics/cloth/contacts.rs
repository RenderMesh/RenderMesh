use super::{Frame, Particle};
use crate::physics::volume::{Bands, Block, Blocks, Volume};
use crate::physics::{dot, squared};
use crate::schema::{Error, Result, read};
use bytemuck::{Pod, Zeroable};
use glam::{DVec3, IVec3};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Cell {
    key: IVec3,
    next: u32,
    head: u32,
}

pub(super) struct Colliders<'a> {
    bodies: &'a [Volume],
    blocks: Blocks<'a>,
    bands: Option<Bands>,
}

impl<'a> Colliders<'a> {
    pub(super) fn parse(bytes: &'a [u8], frame: &Frame) -> Result<Self> {
        let count = frame.bodies as usize;
        let queries = frame.count as usize * frame.steps as usize;
        let (bodies, blocks) = bytes
            .split_at_checked(count * size_of::<Volume>())
            .ok_or(Error::Layout)?;
        let bodies = read::<Volume>(bodies)?;
        let bands = if count >= 128 && queries >= 32 {
            let mut min = bodies[0].center;
            let mut max = min;
            let mut reach = 0.0f64;
            for body in bodies {
                min = min.min(body.center);
                max = max.max(body.center);
                reach = reach.max((body.reach + frame.margin * frame.scale).abs());
            }
            let size = max - min;
            if size.is_finite() && size.max_element() >= reach * 4.0 && (reach * reach).is_normal()
            {
                Bands::new(bodies.iter().map(|v| v.center), min, size, reach.next_up())
            } else {
                None
            }
        } else {
            None
        };
        Ok(Self {
            bodies,
            blocks: Blocks::new(Block::parse(blocks)?, queries),
            bands,
        })
    }

    pub(super) fn resolve(&self, points: &mut [Particle], cells: &mut [Cell], frame: &Frame) {
        let radius = frame.margin * frame.scale;
        if !cells.is_empty() {
            separate(points, cells, radius * 2.0, frame.margin * 2.0);
        }
        if self.bodies.is_empty() && self.blocks.is_empty() {
            return;
        }
        let padding = DVec3::splat(radius);
        for p in points {
            if p.pinned != 0 {
                continue;
            }
            let mut next = 0;
            while next < self.bodies.len() {
                if let Some(bands) = &self.bands {
                    next = bands.next(p.position, next);
                }
                let Some(body) = self.bodies.get(next) else {
                    break;
                };
                next += 1;
                if body.excluded & frame.group != 0 || frame.excluded & body.group != 0 {
                    continue;
                }
                let reach = radius + body.reach;
                if squared(p.position - body.center) <= reach * reach {
                    project(p, body, radius, frame.friction);
                }
            }
            self.blocks.visit(p.position, padding, |block| {
                project(p, &block.volume(), radius, frame.friction);
                p.position
            });
        }
    }
}

fn project(p: &mut Particle, body: &Volume, radius: f64, friction: f64) {
    let Some((normal, depth)) = body.sphere(p.position, radius) else {
        return;
    };
    p.position += normal * depth;
    let mut travel = p.position - p.previous;
    travel -= normal * dot(travel, normal);
    let slip = squared(travel).sqrt();
    if slip > 1e-10 {
        p.position -= travel * (friction * depth / slip).min(1.0);
    }
}

fn bucket(key: IVec3, size: usize) -> usize {
    let k = key.as_uvec3();
    let hash =
        k.x.wrapping_mul(73_856_093) ^ k.y.wrapping_mul(19_349_663) ^ k.z.wrapping_mul(83_492_791);
    let mixed = (hash ^ (hash >> 16)).wrapping_mul(0x9e37_79b1);
    ((u64::from(mixed) * size as u64) >> 32) as usize
}

fn separate(points: &mut [Particle], cells: &mut [Cell], distance: f64, rest_gap: f64) {
    let origin = points[0].position;
    for cell in &mut *cells {
        cell.head = 0;
    }
    for i in 0..points.len() {
        let (prior, tail) = points.split_at_mut(i);
        let a = &mut tail[0];
        let key = ((a.position - origin) / distance).floor().as_ivec3();
        let min = key.saturating_sub(IVec3::ONE);
        let max = key.saturating_add(IVec3::ONE);
        for x in min.x..=max.x {
            for y in min.y..=max.y {
                for z in min.z..=max.z {
                    let cell = IVec3::new(x, y, z);
                    let mut link = cells[bucket(cell, cells.len())].head;
                    while link != 0 {
                        let j = (link - 1) as usize;
                        link = cells[j].next;
                        if cells[j].key != cell {
                            continue;
                        }
                        let b = &mut prior[j];
                        let delta = a.position - b.position;
                        let gap = squared(delta);
                        if gap >= distance * distance
                            || gap <= 1e-20
                            || squared(a.rest - b.rest) <= rest_gap * rest_gap
                        {
                            continue;
                        }
                        let share = if a.pinned != 0 || b.pinned != 0 {
                            1.0
                        } else {
                            0.5
                        };
                        let shift = delta * (share * (distance / gap.sqrt() - 1.0));
                        if a.pinned == 0 {
                            a.position += shift;
                        }
                        if b.pinned == 0 {
                            b.position -= shift;
                        }
                    }
                }
            }
        }
        let slot = bucket(key, cells.len());
        cells[i].key = key;
        cells[i].next = cells[slot].head;
        cells[slot].head = i as u32 + 1;
    }
}

const _: () = assert!(size_of::<Cell>() == 20);

#[test]
fn cloth_projection_matches_all_volumes_in_input_order() {
    use bytemuck::cast_slice;
    use glam::DMat3;

    let bodies: Vec<_> = (0..257)
        .map(|i| Volume {
            center: DVec3::new((i * 7 % 13) as f64, (i * 3 % 7) as f64, (i % 3) as f64),
            radius: if i % 5 == 0 { 1.25 } else { 0.5 },
            reach: if i % 5 == 0 { 1.25 } else { 0.5 },
            axes: DMat3::IDENTITY,
            group: 1 << (i % 4),
            excluded: if i % 11 == 0 { 2 } else { 0 },
            ..Volume::zeroed()
        })
        .collect();
    let frame = Frame {
        group: 2,
        bodies: bodies.len() as u32,
        excluded: 8,
        scale: 1.0,
        margin: 0.25,
        friction: 0.37,
        count: 128,
        steps: 1,
        ..Frame::zeroed()
    };
    let mut points: Vec<_> = (0..frame.count)
        .map(|i| Particle {
            position: DVec3::new((i % 13) as f64 + 0.25, (i % 7) as f64, (i % 3) as f64),
            previous: DVec3::Z,
            pinned: u64::from(i % 19 == 0),
            ..Particle::zeroed()
        })
        .collect();
    let mut expected = points.clone();
    for p in expected.iter_mut().filter(|p| p.pinned == 0) {
        for b in &bodies {
            if b.excluded & frame.group == 0 && frame.excluded & b.group == 0 {
                project(p, b, frame.margin, frame.friction);
            }
        }
    }
    let scene = Colliders::parse(cast_slice(&bodies), &frame).unwrap();
    scene.resolve(&mut points, &mut [], &frame);
    assert_eq!(cast_slice::<_, u8>(&points), cast_slice::<_, u8>(&expected));
}
