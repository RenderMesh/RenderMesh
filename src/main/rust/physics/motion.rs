use super::{squared, volume::Block};
use crate::schema::{Error, Result};
use glam::DVec3;

const EPSILON: f64 = 1e-9;
const LINEAR_LIMIT: usize = 10;

struct Hit {
    axis: Option<usize>,
    time: f64,
}

impl Hit {
    fn consider(
        &mut self,
        body: Block,
        delta: DVec3,
        wall: &Block,
        time: impl Fn(usize, f64) -> f64,
    ) {
        let mut enter = f64::NEG_INFINITY;
        let mut exit = f64::INFINITY;
        let mut side = 0;
        for axis in 0..3 {
            let d = delta[axis];
            let low = wall.min[axis] - body.max[axis];
            let high = wall.max[axis] - body.min[axis];
            if d.abs() <= EPSILON {
                if low >= -EPSILON || high <= EPSILON {
                    return;
                }
                continue;
            }
            let (near, far) = if d > 0.0 { (low, high) } else { (high, low) };
            let t = time(axis, near / d);
            if t > enter {
                enter = t;
                side = axis;
            }
            exit = exit.min(time(axis, far / d));
            if enter >= exit || exit <= 0.0 || enter > self.time {
                return;
            }
        }
        if enter >= -EPSILON {
            self.time = if enter > 0.0 { enter } else { 0.0 };
            self.axis = Some(side);
        }
    }
}

fn swept(body: Block, delta: DVec3) -> Block {
    let mut bounds = body;
    for axis in 0..3 {
        let d = delta[axis];
        let back = -EPSILON * d;
        bounds.min[axis] = (body.min[axis] + d.min(back).next_down()).next_down();
        bounds.max[axis] = (body.max[axis] + d.max(back).next_up()).next_up();
    }
    bounds
}

pub(super) fn first(
    parts: &[Block],
    position: DVec3,
    delta: DVec3,
    walls: &[Block],
    time: impl Fn(usize, f64) -> f64,
) -> Result<Option<(usize, f64)>> {
    let mut hit = Hit {
        axis: None,
        time: 1.0,
    };
    for part in parts {
        let body = Block {
            min: part.min + position,
            max: part.max + position,
        };
        if !body.valid() {
            return Err(Error::Input);
        }
        let region = swept(body, delta);
        for wall in walls {
            if region.overlaps(wall) {
                hit.consider(body, delta, wall, &time);
            }
        }
    }
    Ok(hit.axis.map(|axis| (axis, hit.time)))
}

pub fn solve(parts: &[u8], obstacles: &[u8], request: &[u8], output: &mut [u8]) -> Result<usize> {
    let obstacles = Block::parse(obstacles)?;
    if obstacles.len() <= LINEAR_LIMIT {
        return solve_indexed(parts, request, output, |_, visit| {
            obstacles.iter().for_each(visit);
            Ok(())
        });
    }
    solve_indexed(parts, request, output, |bounds, visit| {
        for wall in obstacles {
            if bounds.overlaps(wall) {
                visit(wall);
            }
        }
        Ok(())
    })
}

pub(super) fn solve_indexed(
    parts: &[u8],
    request: &[u8],
    output: &mut [u8],
    query: impl FnMut(Block, &mut dyn FnMut(&Block)) -> Result<()>,
) -> Result<usize> {
    let parts = Block::parse(parts)?;
    let &[x, y, z, rebound] =
        bytemuck::try_from_bytes::<[f64; 4]>(request).map_err(|_| Error::Layout)?;
    let velocity = DVec3::new(x, y, z);
    if !velocity.is_finite() || !(0.0..=1.0).contains(&rebound) {
        return Err(Error::Input);
    }
    let bytes = output.first_chunk_mut::<88>().ok_or(Error::Capacity)?;
    let result = bytemuck::try_from_bytes_mut::<[f64; 11]>(bytes).map_err(|_| Error::Layout)?;
    *result = resolve(parts, velocity, rebound, query)?;
    Ok(bytes.len())
}

pub(super) fn resolve(
    parts: &[Block],
    mut velocity: DVec3,
    rebound: f64,
    mut query: impl FnMut(Block, &mut dyn FnMut(&Block)) -> Result<()>,
) -> Result<[f64; 11]> {
    let mut remaining = velocity;
    let mut travel = DVec3::ZERO;
    let mut normal = DVec3::ZERO;
    let mut first = f64::INFINITY;
    let mut grounded = false;
    for pass in 0..if rebound == 0.0 { 3 } else { 8 } {
        if squared(remaining) == 0.0 {
            break;
        }
        let mut hit = Hit {
            axis: None,
            time: 1.0,
        };
        for part in parts {
            let body = Block {
                min: part.min + travel,
                max: part.max + travel,
            };
            query(swept(body, remaining), &mut |wall| {
                hit.consider(body, remaining, wall, |_, t| t)
            })?;
        }
        let Some(axis) = hit.axis else {
            travel += remaining;
            break;
        };
        if pass == 0 {
            first = hit.time;
        }
        normal[axis] = if remaining[axis] > 0.0 { -1.0 } else { 1.0 };
        grounded |= axis == 1 && normal.y > 0.0;
        travel += remaining * hit.time;
        remaining *= 1.0 - hit.time;
        remaining[axis] = -remaining[axis] * rebound;
        velocity[axis] = -velocity[axis] * rebound;
    }
    Ok([
        travel.x,
        travel.y,
        travel.z,
        velocity.x,
        velocity.y,
        velocity.z,
        normal.x,
        normal.y,
        normal.z,
        first,
        f64::from(grounded),
    ])
}

#[cfg(test)]
mod tests {
    use super::*;

    type Bounds = [f64; 6];
    const UNIT: Bounds = [0., 0., 0., 1., 1., 1.];

    fn run(parts: &[Bounds], obstacles: &[Bounds], request: [f64; 4]) -> [f64; 11] {
        let mut out = [f64::NAN; 11];
        let written = solve(
            bytemuck::cast_slice(parts),
            bytemuck::cast_slice(obstacles),
            bytemuck::bytes_of(&request),
            bytemuck::bytes_of_mut(&mut out),
        )
        .unwrap();
        assert_eq!(written, 88);
        let mut indexed = [f64::NAN; 11];
        let walls = bytemuck::cast_slice::<_, Block>(obstacles);
        let written = solve_indexed(
            bytemuck::cast_slice(parts),
            bytemuck::bytes_of(&request),
            bytemuck::bytes_of_mut(&mut indexed),
            |region, visit| {
                for wall in walls {
                    if (0..3).all(|i| region.min[i] <= wall.max[i] && region.max[i] >= wall.min[i])
                    {
                        visit(wall);
                    }
                }
                Ok(())
            },
        )
        .unwrap();
        assert_eq!(written, 88);
        assert_eq!(out.map(f64::to_bits), indexed.map(f64::to_bits));
        out
    }

    #[test]
    fn floor_stops_vertical_travel_and_keeps_slide() {
        let floor = [-8., -2., -8., 8., -1., 8.];
        assert_eq!(
            run(&[UNIT], &[floor], [3., -4., 2., 0.]),
            [3., -1., 2., 3., 0., 2., 0., 1., 0., 0.25, 1.],
        );
    }

    #[test]
    fn malformed_buffers_and_invalid_values_leave_the_result_untouched() {
        let valid = [1., 2., 3., 0.5_f64];
        let request = bytemuck::bytes_of(&valid);
        let mut output = [7_f64; 12];
        let bytes = bytemuck::bytes_of_mut(&mut output);
        for bad in [
            [f64::NAN, 0., 0., 0.],
            [0., 0., 0., -0.1],
            [1., 0., 0., 1.0_f64.next_up()],
            [0., 0., 0., f64::INFINITY],
        ] {
            assert!(matches!(
                solve(&[], &[], bytemuck::bytes_of(&bad), bytes),
                Err(Error::Input)
            ));
        }
        for invalid in [
            [0., 0., 0., -1., 1., 1.],
            [0., 0., 0., 1., f64::NAN, 1.],
            [0., 0., 0., 1., 1., f64::INFINITY],
            [-f64::MAX, 0., 0., f64::MAX, 1., 1.],
        ] {
            let data = bytemuck::bytes_of(&invalid);
            assert!(matches!(
                solve(data, &[], request, bytes),
                Err(Error::Input)
            ));
            assert!(matches!(
                solve(&[], data, request, bytes),
                Err(Error::Input)
            ));
        }
        assert!(matches!(
            solve(&[0], &[], request, bytes),
            Err(Error::Layout)
        ));
        assert!(matches!(
            solve(&[], &[0], request, bytes),
            Err(Error::Layout)
        ));
        assert!(matches!(
            solve(&[], &[], &request[..31], bytes),
            Err(Error::Layout)
        ));
        assert!(matches!(
            solve(&[], &[], request, &mut bytes[..87]),
            Err(Error::Capacity)
        ));
        assert!(matches!(
            solve(&[], &[], request, &mut bytes[1..]),
            Err(Error::Layout)
        ));
        assert_eq!(output, [7.; 12]);
        assert_eq!(
            solve(&[], &[], request, bytemuck::bytes_of_mut(&mut output)).unwrap(),
            88
        );
        assert_eq!(
            output,
            [1., 2., 3., 1., 2., 3., 0., 0., 0., f64::INFINITY, 0., 7.]
        );
    }

    #[test]
    fn first_axis_and_last_equal_time_candidate_win_at_endpoint() {
        let x = [2., -2., -2., 3., 4., 4.];
        let y = [-2., 2., -2., 4., 3., 4.];
        let corner = [2., 2., -1., 4., 4., 2.];
        let request = [1., 1., 0., 0.25];
        let nx = [1., 1., 0., -0.25, 1., 0., -1., 0., 0., 1., 0.];
        let ny = [1., 1., 0., 1., -0.25, 0., 0., -1., 0., 1., 0.];
        assert_eq!(run(&[UNIT], &[corner], request), nx);
        assert_eq!(run(&[UNIT], &[x, y], request), ny);
        assert_eq!(run(&[UNIT], &[y, x], request), nx);
        let px = [0., 2., 0., 1., 3., 1.];
        let py = [2., 0., 0., 3., 1., 1.];
        assert_eq!(run(&[px, py], &[corner], request), ny);
        assert_eq!(run(&[py, px], &[corner], request), nx);
    }

    #[test]
    fn grazing_overlap_and_stationary_axes_follow_epsilon_contract() {
        let right = [1., -1., -1., 2., 2., 2.];
        let left = [-1., -1., -1., 0., 2., 2.];
        let tiny = 1e-9_f64;
        assert_eq!(run(&[UNIT], &[right], [tiny, 0., 0., 0.])[0], tiny);
        assert_eq!(run(&[UNIT], &[right], [tiny.next_up(), 0., 0., 0.])[9], 0.);
        assert_eq!(run(&[UNIT], &[left], [-1., 0., 0., 0.])[9].to_bits(), 0);
        assert_eq!(run(&[UNIT], &[right], [1e-220, 0., 0., 1.])[0], 0.);
        let mut wall = [1., 1., 0., 2., 2., 1.];
        assert!(run(&[UNIT], &[wall], [1., 0., 0., 0.])[9].is_infinite());
        wall[1] = 1. - 2e-9;
        wall[0] = 1. - 5e-10;
        assert_eq!(run(&[UNIT], &[wall], [1., 0., 0., 0.])[9], 0.);
        wall[0] = 1. - 2e-9;
        assert!(run(&[UNIT], &[wall], [1., 0., 0., 0.])[9].is_infinite());
        let point = [0.; 6];
        assert!(run(&[point], &[point], [1., 1., 1., 0.])[9].is_infinite());
        assert_eq!(run(&[point], &[right], [2., 0., 0., 0.])[9], 0.5);
    }

    #[test]
    fn eighth_rebound_stops_the_step_but_keeps_the_velocity() {
        let walls = [[-2., -1., -1., -1., 2., 2.], [2., -1., -1., 3., 2., 2.]];
        let result = run(&[UNIT], &walls, [20., 0., 0., 1.]);
        assert!((result[0] + 1.).abs() < 1e-12);
        assert_eq!(result[3], 20.);
        assert_eq!(result[6], 1.);
        assert_eq!(result[9], 0.05);
    }

    #[test]
    fn endpoint_cancellation_requires_outward_rounding() {
        for sign in [-1., 1.] {
            let x = -sign * 1e16;
            let point = [x, 0., 0., x, 0., 0.];
            let wall = if sign > 0. {
                [1., -1., -1., 4., 1., 1.]
            } else {
                [-4., -1., -1., -1., 1., 1.]
            };
            let result = run(&[point], &[wall], [-x, 0., 0., 1.]);
            assert_eq!(result[9], 1.);
            assert_eq!(result[3], x);
        }
    }

    fn reference(parts: &[Bounds], obstacles: &[Bounds], [x, y, z, bounce]: [f64; 4]) -> [f64; 11] {
        let mut out = [0., 0., 0., x, y, z, 0., 0., 0., f64::INFINITY, 0.];
        let mut d = [x, y, z];
        for step in 0..if bounce == 0. { 3 } else { 8 } {
            if d.iter().all(|v| v * v == 0.) {
                break;
            }
            let mut chosen = None;
            let mut time = 1.;
            for body in parts {
                for wall in obstacles {
                    let span = |axis: usize| {
                        let lo = wall[axis] - (body[axis + 3] + out[axis]);
                        let hi = wall[axis + 3] - (body[axis] + out[axis]);
                        let velocity = d[axis];
                        if velocity.abs() <= 1e-9 {
                            if lo < -1e-9 && hi > 1e-9 {
                                (f64::NEG_INFINITY, f64::INFINITY)
                            } else {
                                (f64::INFINITY, f64::NEG_INFINITY)
                            }
                        } else {
                            let a = lo / velocity;
                            let b = hi / velocity;
                            (a.min(b), a.max(b))
                        }
                    };
                    let faces = [span(0), span(1), span(2)];
                    for (axis, &(t, _)) in faces.iter().enumerate() {
                        if (-1e-9..=time).contains(&t)
                            && faces
                                .iter()
                                .all(|&(start, end)| start <= t && end > t && end > 0.)
                        {
                            time = if t > 0. { t } else { 0. };
                            chosen = Some(axis);
                            break;
                        }
                    }
                }
            }
            let Some(axis) = chosen else {
                for i in 0..3 {
                    out[i] += d[i];
                }
                break;
            };
            if step == 0 {
                out[9] = time;
            }
            out[axis + 6] = -d[axis].signum();
            if axis == 1 && d[axis] < 0. {
                out[10] = 1.;
            }
            out[axis + 3] *= -bounce;
            for i in 0..3 {
                out[i] += d[i] * time;
                d[i] *= 1. - time;
            }
            d[axis] *= -bounce;
        }
        out
    }

    #[test]
    fn ordered_sweep_matches_face_events_at_world_and_subpixel_scales() {
        let mut seed = 0xc011_1510_1337_b0a7_u64;
        let mut random = |n| {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1);
            (seed >> 32) as usize % n
        };
        let velocities = [
            0.,
            -0.,
            1e-220,
            1e-9_f64.next_down(),
            1e-9,
            1e-9_f64.next_up(),
            1e-7,
            0.0625,
            0.5,
            1.,
            3.,
            7.25,
            13.,
            1e7,
            1e16,
        ];
        let mut hits = 0;
        for i in 0..20000 {
            let shift = [0., 0., 30_000_000., -30_000_000., 1e16][i % 5];
            let scale = [1., 1., 1e-9, 1e-7, 16.][i / 5 % 5];
            let mut shape = || {
                let mut b = [0.; 6];
                for axis in 0..3 {
                    b[axis] = shift + (random(21) as f64 - 10.) * scale;
                    b[axis + 3] = b[axis] + random(12) as f64 * scale;
                }
                b
            };
            let parts = (0..i % 6).map(|_| shape()).collect::<Vec<_>>();
            let walls = (0..i % 17).map(|_| shape()).collect::<Vec<_>>();
            let mut velocity = || {
                let magnitude = velocities[random(velocities.len())];
                if random(2) == 0 {
                    magnitude
                } else {
                    -magnitude
                }
            };
            let input = [
                velocity(),
                velocity(),
                velocity(),
                [0., 0., 0.25, 0.7, 1.][random(5)],
            ];
            let expected = reference(&parts, &walls, input);
            let actual = run(&parts, &walls, input);
            hits += usize::from(expected[9].is_finite());
            assert_eq!(
                actual.map(f64::to_bits),
                expected.map(f64::to_bits),
                "case {i} {parts:?} {walls:?} {input:?} gave {actual:?}, expected {expected:?}"
            );
        }
        assert!(hits > 1000);
    }
}
