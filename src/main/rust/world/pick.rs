use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::DVec3;

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Region {
    id: u64,
    part: u32,
    actions: u32,
    low: DVec3,
    high: DVec3,
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Query {
    eye: DVec3,
    direction: DVec3,
    reach: f64,
    action: u64,
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Hit {
    id: u64,
    part: u32,
    face: u32,
    distance: f64,
}

impl Region {
    fn intersect(&self, ray: &Query) -> Option<Hit> {
        let mut near = f64::NEG_INFINITY;
        let mut far = ray.reach;
        let mut face = 0;
        for axis in 0..3 {
            let d = ray.direction[axis];
            let v = ray.eye[axis];
            if d == 0.0 {
                if v < self.low[axis] || v > self.high[axis] {
                    return None;
                }
                continue;
            }
            let a = (self.low[axis] - v) / d;
            let b = (self.high[axis] - v) / d;
            if a.min(b) > near {
                near = a.min(b);
                face = 2 * axis as u32 + u32::from(d < 0.0);
            }
            far = far.min(a.max(b));
            if near > far || far < 0.0 {
                return None;
            }
        }
        Some(Hit {
            id: self.id,
            part: self.part,
            face,
            distance: near.max(0.0),
        })
    }
}

fn closest(regions: &[Region], ray: &Query) -> Option<Hit> {
    let mut first: Option<Hit> = None;
    for group in regions.chunk_by(|a, b| a.id == b.id) {
        let mut current: Option<Hit> = None;
        for area in group {
            if area.actions & ray.action as u32 == 0 {
                continue;
            }
            let Some(hit) = area.intersect(ray) else {
                continue;
            };
            if current.is_none_or(|old| {
                (hit.part == 0, hit.distance, hit.part) < (old.part == 0, old.distance, old.part)
            }) {
                current = Some(hit);
            }
        }
        if let Some(hit) = current
            && first.is_none_or(|old| (hit.distance, hit.id) < (old.distance, old.id))
        {
            first = Some(hit);
        }
    }
    let hit = first?;
    let occluded = regions.iter().any(|region| {
        region.part == 0
            && region.id != hit.id
            && region
                .intersect(ray)
                .is_some_and(|block| block.distance < hit.distance)
    });
    (!occluded).then_some(hit)
}

pub fn cast(data: &[u8], _: &[u8], frame: &[u8], out: &mut [u8]) -> Result<usize> {
    let regions = read::<Region>(data)?;
    let [query] = read::<Query>(frame)? else {
        return Err(Error::Layout);
    };
    let [target] = write::<Hit>(out)? else {
        return Err(Error::Layout);
    };
    if !query.eye.is_finite()
        || !query.direction.is_normalized()
        || !query.reach.is_finite()
        || query.reach < 0.0
        || !matches!(query.action, 1 | 2 | 4 | 7)
        || !regions.iter().all(|r| {
            r.id > 0
                && r.actions <= 7
                && r.low.is_finite()
                && r.high.is_finite()
                && r.low.cmple(r.high).all()
        })
    {
        return Err(Error::Input);
    }
    if let Some(hit) = closest(regions, query) {
        *target = hit;
        Ok(size_of::<Hit>())
    } else {
        Ok(0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wall(id: u64, x: f64) -> Region {
        Region {
            id,
            actions: 7,
            part: 0,
            low: DVec3::new(x, -1., -1.),
            high: DVec3::new(x + 0.5, 1., 1.),
        }
    }

    #[test]
    fn occlusion_is_independent_of_iteration_order_and_part_priority_is_local() {
        let ray = Query {
            eye: DVec3::ZERO,
            direction: DVec3::X,
            reach: 4.,
            action: 1,
        };
        let button = Region {
            part: 1,
            ..wall(1, 3.0)
        };
        let front = Region {
            actions: 2,
            ..wall(2, 2.5)
        };
        assert_eq!(closest(&[wall(1, 2.), button], &ray).unwrap().part, 1);
        assert!(closest(&[wall(1, 2.), button, front], &ray).is_none());
        assert!(closest(&[front, button, wall(1, 2.)], &ray).is_none());
        assert_eq!(closest(&[wall(2, 3.), wall(1, 3.)], &ray).unwrap().id, 1);
    }

    #[test]
    fn every_face_accepts_exact_reach_and_rejects_a_shorter_ray() {
        for face in 0..6 {
            let axis = face / 2;
            let d = if face % 2 == 0 { 1. } else { -1. };
            let mut direction = DVec3::ZERO;
            direction[axis] = d;
            let region = Region {
                low: -DVec3::ONE,
                high: DVec3::ONE,
                ..wall(1, 0.)
            };
            let mut ray = Query {
                eye: -4. * direction,
                direction,
                reach: 3.,
                action: 2,
            };
            assert_eq!(region.intersect(&ray).unwrap().face, face as u32);
            ray.reach = 3.0_f64.next_down();
            assert!(region.intersect(&ray).is_none());
            ray.reach = 4.;
            ray.eye[(axis + 1) % 3] = 1.0_f64.next_up();
            assert!(region.intersect(&ray).is_none());
        }
    }
}
