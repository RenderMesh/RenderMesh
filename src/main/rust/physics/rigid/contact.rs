use super::body::{Bodies, Body};
use crate::physics::volume::{Bands, Blocks, Volume};
use crate::physics::{dot, squared};
use crate::schema::Result;
use glam::{DMat3, DVec3};

struct Contact {
    normal: DVec3,
    depth: f64,
    point: DVec3,
}

struct Separation<'a> {
    a: &'a Volume,
    b: &'a Volume,
    delta: DVec3,
    normal: DVec3,
    depth: f64,
}

impl Separation<'_> {
    fn overlap(&mut self, axis: DVec3) -> Option<()> {
        let projection = dot(self.delta, axis);
        let overlap = self.a.extent(axis) + self.b.extent(axis) - projection.abs();
        if overlap <= 0.0 {
            return None;
        }
        if overlap < self.depth {
            self.depth = overlap;
            self.normal = if projection < 0.0 { -axis } else { axis };
        }
        Some(())
    }

    fn test(&mut self, axis: DVec3) -> Option<()> {
        let length = squared(axis);
        if length > 1e-16 {
            self.overlap(axis * length.sqrt().recip())?;
        }
        Some(())
    }

    fn capsule(&mut self, capsule: &Volume, other: &Volume) -> Option<()> {
        let arm = capsule.axes.y_axis * capsule.half.y;
        for end in [capsule.center - arm, capsule.center + arm] {
            self.test(end - other.nearest(end))?;
        }
        if other.radius == 0.0 {
            for corner in 0..8 {
                let mut end = other.center;
                for i in 0..3 {
                    let sign = if corner & (1 << i) == 0 { 1.0 } else { -1.0 };
                    end += other.axes.col(i) * (other.half[i] * sign);
                }
                self.test(end - capsule.nearest(end))?;
            }
        }
        Some(())
    }
}

fn contact(a: &Volume, b: &Volume) -> Option<Contact> {
    let delta = a.center - b.center;
    let reach = a.reach + b.reach;
    if squared(delta) >= reach * reach {
        return None;
    }
    if a.radius == a.reach || b.radius == b.reach {
        let flip = a.radius != a.reach;
        let (sphere, other) = if flip { (b, a) } else { (a, b) };
        let (normal, depth) = other.sphere(sphere.center, sphere.radius)?;
        return Some(Contact {
            point: sphere.center + normal * (depth - sphere.radius),
            normal: if flip { -normal } else { normal },
            depth,
        });
    }
    let mut test = Separation {
        a,
        b,
        delta,
        normal: DVec3::ZERO,
        depth: f64::INFINITY,
    };
    for i in 0..3 {
        test.overlap(a.axes.col(i))?;
        test.overlap(b.axes.col(i))?;
    }
    for i in 0..3 {
        for j in 0..3 {
            test.test(a.axes.col(i).cross(b.axes.col(j)))?;
        }
    }
    if a.radius > 0.0 {
        test.capsule(a, b)?;
    }
    if b.radius > 0.0 {
        test.capsule(b, a)?;
    }
    let Separation { normal, depth, .. } = test;
    let closest = b.nearest(a.nearest(b.center));
    let center = (a.nearest(closest) + closest) * 0.5;
    let distance = dot(a.center, normal) - a.extent(normal) + 0.5 * depth - dot(center, normal);
    Some(Contact {
        point: center + normal * distance,
        normal,
        depth,
    })
}

fn correct(mut a: Body<'_>, mut b: Option<Body<'_>>, contact: Contact, bounce: bool) {
    let Contact {
        normal,
        point,
        depth,
    } = contact;
    let arm_a = point - a.volume.center;
    let arm_b = b.as_ref().map_or(DVec3::ZERO, |b| point - b.volume.center);
    let weight = if a.pinned() && b.as_ref().is_none_or(Body::pinned) {
        a.pivot_bound(arm_a) + b.as_ref().map_or(0.0, |b| b.pivot_bound(arm_b))
    } else {
        a.effective(arm_a, normal) + b.as_ref().map_or(0.0, |b| b.effective(arm_b, normal))
    };
    if weight < 1e-12 {
        return;
    }
    let travel = a.displacement(arm_a) - b.as_ref().map_or(DVec3::ZERO, |b| b.displacement(arm_b));
    let approach = dot(travel, normal);
    let rebound = if bounce && approach < -0.002 {
        a.motion
            .rebound
            .max(b.as_ref().map_or(0.0, |b| b.motion.rebound))
    } else {
        0.0
    };
    let amount = (depth - rebound * approach) / weight;
    let overlap = (depth + approach.min(0.0)).max(0.0) / weight;
    a.separate(arm_a, normal, amount, overlap);
    if let Some(other) = &mut b {
        other.separate(arm_b, normal, -amount, -overlap);
    }
    let parallel = travel - normal * approach;
    let slip = squared(parallel).sqrt();
    if slip <= 1e-10 {
        return;
    }
    let axis = parallel / slip;
    let tangent = a.effective(arm_a, axis) + b.as_ref().map_or(0.0, |b| b.effective(arm_b, axis));
    if tangent < 1e-12 {
        return;
    }
    let friction = a.motion.friction * b.as_ref().map_or(a.motion.friction, |b| b.motion.friction);
    let drag = (slip / tangent).min(friction.max(0.0).sqrt() * (amount - overlap));
    a.separate(arm_a, axis, -drag, 0.0);
    if let Some(mut other) = b {
        other.separate(arm_b, axis, drag, 0.0);
    }
}

fn sort(order: &mut [u32], volumes: &[Volume]) {
    let key = |i: u32| volumes[i as usize].center.x - volumes[i as usize].reach;
    let mut budget = order.len() * 4;
    for i in 1..order.len() {
        let body = order[i];
        let min = key(body);
        let mut j = i;
        while j > 0 && key(order[j - 1]) > min {
            order[j] = order[j - 1];
            j -= 1;
        }
        order[j] = body;
        if i - j > budget {
            order.sort_unstable_by(|&x, &y| key(x).total_cmp(&key(y)).then(x.cmp(&y)));
            return;
        }
        budget -= i - j;
    }
}

enum Sweep {
    Primary,
    Separated,
    Plane(Bands),
    Ordered {
        axis: usize,
        direction: f64,
        reach: f64,
    },
}

fn sweep(order: &[u32], volumes: &[Volume]) -> Sweep {
    if order.len() < 32 {
        return Sweep::Primary;
    }
    let first = &volumes[order[0] as usize];
    let last = &volumes[order[order.len() - 1] as usize];
    let span = last.center - first.center;
    if span.x.abs() > (first.reach + last.reach) * (order.len() / 32).max(8) as f64 {
        return Sweep::Primary;
    }
    let axis = if span.y.abs() > span.z.abs() { 1 } else { 2 };
    let direction = span[axis].signum();
    let mut reach = 0.0f64;
    let mut previous = f64::NEG_INFINITY;
    let mut ordered = span[axis].abs() > span.x.abs();
    let mut min = first.center;
    let mut max = min;
    let mut groups = 0;
    let mut excluded = u32::MAX;
    for &i in order {
        let body = &volumes[i as usize];
        min = min.min(body.center);
        max = max.max(body.center);
        groups |= body.group;
        excluded &= body.excluded;
        let next = body.center[axis] * direction;
        ordered &= next > previous;
        reach = reach.max(body.reach);
        previous = next;
    }
    if reach == 0.0 || (groups != 0 && excluded & groups == groups) {
        return Sweep::Separated;
    }
    if ordered {
        return Sweep::Ordered {
            axis,
            direction,
            reach,
        };
    }
    let diameter = reach * 2.0;
    let size = max - min;
    if order.len() < 128
        || size.y.max(size.z) < diameter * 4.0
        || !size.is_finite()
        || !diameter.is_normal()
    {
        return Sweep::Primary;
    }
    let axis = if size.y > size.z { 1 } else { 2 };
    let centers = order.iter().map(|&i| volumes[i as usize].center);
    if size[axis] >= diameter * (order.len() - 1) as f64 {
        let mut positions: Vec<_> = centers.clone().map(|v| v[axis]).collect();
        positions.sort_unstable_by(f64::total_cmp);
        if positions
            .windows(2)
            .all(|p| (p[1] - p[0]).powi(2) >= diameter * diameter)
        {
            return Sweep::Separated;
        }
    }
    Bands::new(centers, min, size, diameter).map_or(Sweep::Primary, Sweep::Plane)
}

pub(super) fn resolve(
    bodies: &mut Bodies<'_>,
    order: &mut [u32],
    blocks: &Blocks<'_>,
    bounce: bool,
) -> Result<()> {
    for (volume, motion) in bodies.volumes.iter_mut().zip(&*bodies.motion) {
        if motion.active != 0 {
            volume.axes = DMat3::from_quat(motion.rotation);
        }
    }
    sort(order, bodies.volumes);
    let mut sweep = sweep(order, bodies.volumes);
    if matches!(sweep, Sweep::Separated) && blocks.is_empty() {
        return Ok(());
    }
    let mut last_corrected = 0;
    for (i, &index) in order.iter().enumerate() {
        let index = index as usize;
        let mut next = i + 1;
        while next < order.len() {
            let a = &bodies.volumes[index];
            let j = match &sweep {
                Sweep::Plane(bands) => bands.next(a.center, next),
                Sweep::Separated => break,
                _ => next,
            };
            let Some(&other) = order.get(j) else { break };
            let other = other as usize;
            let b = &bodies.volumes[other];
            if j > last_corrected {
                if b.center.x - b.reach > a.center.x + a.reach {
                    break;
                }
                if let Sweep::Ordered {
                    axis,
                    direction,
                    reach,
                } = sweep
                {
                    let gap = (b.center[axis] - a.center[axis]) * direction;
                    let limit = reach + a.reach;
                    if gap >= 0.0 && gap * gap >= limit * limit {
                        break;
                    }
                }
            }
            next = j + 1;
            if a.excluded & b.group != 0
                || b.excluded & a.group != 0
                || (bodies.motion[index].active == 0 && bodies.motion[other].active == 0)
            {
                continue;
            }
            if let Some(hit) = contact(a, b) {
                let (a, b) = bodies.pair(index, other)?;
                correct(a, Some(b), hit, bounce);
                last_corrected = last_corrected.max(j);
                if let Sweep::Plane(bands) = &mut sweep {
                    bands.include(j, bodies.volumes[other].center);
                }
            }
        }
        if blocks.is_empty() || bodies.motion[index].active == 0 {
            continue;
        }
        let a = &bodies.volumes[index];
        blocks.visit(a.center, DVec3::splat(a.reach), |block| {
            if let Some(hit) = contact(&bodies.volumes[index], &block.volume()) {
                correct(bodies.get(index), None, hit, bounce);
            }
            bodies.volumes[index].center
        });
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::super::body::Motion;
    use super::*;
    use bytemuck::{Zeroable, bytes_of};
    use glam::DQuat;

    #[test]
    fn shuffled_bodies_must_be_separated_along_the_whole_axis() {
        let mut order = std::array::from_fn::<_, 128, _>(|i| (i * 37 % 128) as u32);
        let mut volumes = std::array::from_fn::<_, 128, _>(|i| Volume {
            center: DVec3::Z * i as f64,
            reach: 0.5,
            ..Volume::zeroed()
        });
        assert!(matches!(sweep(&order, &volumes), Sweep::Separated));
        volumes[82].center.z -= 0.01;
        assert!(!matches!(sweep(&order, &volumes), Sweep::Separated));
        order.sort_unstable();
        assert!(matches!(
            sweep(&order, &volumes),
            Sweep::Ordered { axis: 2, .. }
        ));
    }

    fn compare(
        points: impl Iterator<Item = DVec3>,
        configure: impl FnOnce(&mut [Volume], &mut [Motion]),
    ) -> Vec<Volume> {
        let mut volumes: Vec<_> = points
            .map(|center| Volume {
                center,
                axes: DMat3::IDENTITY,
                radius: 1.0,
                reach: 1.0,
                group: 2,
                ..Volume::zeroed()
            })
            .collect();
        let mut motion: Vec<_> = volumes
            .iter()
            .map(|v| Motion {
                rotation: DQuat::IDENTITY,
                previous_rotation: DQuat::IDENTITY,
                previous: v.center,
                weight: 1.0,
                rebound: 1.0,
                active: 1,
                ..Motion::zeroed()
            })
            .collect();
        configure(&mut volumes, &mut motion);
        let blocks = Blocks::new(&[], 0);
        let mut order: Vec<_> = (0..volumes.len() as u32).collect();
        let mut reference = Bodies {
            volumes: &mut volumes.clone(),
            motion: &mut motion.clone(),
        };
        let mut expected_order = order.clone();
        let left = |i: u32| volumes[i as usize].center.x - volumes[i as usize].reach;
        expected_order.sort_by(|&a, &b| left(a).total_cmp(&left(b)));
        for (i, &a) in expected_order.iter().enumerate() {
            for &b in &expected_order[i + 1..] {
                let (a, b) = reference.pair(a as usize, b as usize).unwrap();
                if a.volume.excluded & b.volume.group == 0
                    && b.volume.excluded & a.volume.group == 0
                    && (a.active() || b.active())
                    && let Some(hit) = contact(a.volume, b.volume)
                {
                    correct(a, Some(b), hit, true);
                }
            }
        }
        let mut bodies = Bodies {
            volumes: &mut volumes,
            motion: &mut motion,
        };
        resolve(&mut bodies, &mut order, &blocks, true).unwrap();
        assert_eq!(order, expected_order);
        for i in 0..order.len() {
            assert_eq!(bytes_of(&volumes[i]), bytes_of(&reference.volumes[i]));
            assert_eq!(bytes_of(&motion[i]), bytes_of(&reference.motion[i]));
        }
        volumes
    }

    #[test]
    fn correction_extends_the_current_body_into_the_next_contact() {
        let points = [0.0, -0.5, 3.0].into_iter().map(|x| DVec3::X * x);
        let result = compare(points, |volumes, motion| {
            for (v, radius) in volumes.iter_mut().zip([2.0, 1.0, 0.75]) {
                v.reach = radius;
                v.radius = radius;
            }
            for m in &mut motion[1..] {
                m.active = 0;
                m.weight = 0.0;
            }
        });
        assert_eq!(result[0].center.x, 0.25);
    }

    #[test]
    fn corrected_body_cannot_hide_a_later_contact() {
        for axis in [DVec3::X, DVec3::Y, DVec3::NEG_Z] {
            let points = (0..32).map(|i| axis * f64::from(i) * if i < 4 { 0.1 } else { 3.0 });
            let result = compare(points, |volumes, motion| {
                volumes[0].excluded = 2;
                volumes[2].group = 4;
                motion[0].weight = 0.0;
                motion[0].active = 0;
                motion[2].previous = axis * 1.5;
            });
            assert!(result[1].center.dot(axis) < 0.0);
        }
    }

    #[test]
    fn sweep_matches_all_pairs_for_unequal_moving_bodies() {
        for seed in 1..=64 {
            let points = (0..12).map(|i| {
                DVec3::new(
                    f64::from((i * 17 + seed) % 29) * 0.25,
                    f64::from((i * seed) % 9) * 0.125,
                    f64::from((i * 7 + seed) % 5) * 0.25,
                )
            });
            compare(points, |volumes, motion| {
                for (i, (v, m)) in volumes.iter_mut().zip(motion).enumerate() {
                    v.radius = 0.25 + ((i + seed as usize) % 5) as f64 * 0.375;
                    v.reach = v.radius;
                    m.previous.x += (i % 5) as f64 - 2.0;
                }
            });
        }
    }

    #[test]
    fn sweep_matches_all_pairs_for_ordered_and_shuffled_chains() {
        for n in [8, 32, 128] {
            for axis in [DVec3::Y, DVec3::NEG_Z, DVec3::new(0.1, 0.9, -0.4)] {
                for stride in [1, 37] {
                    for spacing in [1.6, 2.0, 2.5] {
                        let points = (0..n).map(|i| {
                            DVec3::new(0.3, -1.1, 200.0)
                                + axis * (f64::from(i * stride % n) * spacing)
                        });
                        compare(points, |_, motion| {
                            for (i, m) in motion.iter_mut().enumerate() {
                                m.previous.x += 0.01 * (i % 5) as f64;
                                m.weight = if i % 7 == 0 { 0.0 } else { 1.0 };
                            }
                        });
                    }
                }
            }
        }
    }

    #[test]
    fn planar_contacts_match_all_pairs_through_corrections() {
        for n in [127, 128, 257, 513] {
            for stride in [1, 37] {
                for spacing in [0.65, 1.0, 1.8, 3.0] {
                    let points = (0..n).map(|i| {
                        let k = (i * stride) % n;
                        DVec3::new(0.0, f64::from(k / 23), f64::from(k % 23)) * spacing
                    });
                    compare(points, |volumes, motion| {
                        for (i, (v, m)) in volumes.iter_mut().zip(motion).enumerate() {
                            v.group = 1 << (i % 5);
                            v.excluded = if i % 3 == 0 { 5 } else { 0 };
                            v.reach = if i % 13 == 0 { 1.0 } else { 0.5 };
                            v.radius = v.reach;
                            m.previous.z += (i % 7) as f64 * 2.0;
                            if i % 11 == 0 {
                                m.weight = 0.0;
                                m.active = 0;
                            }
                        }
                    });
                }
            }
        }
    }
}
