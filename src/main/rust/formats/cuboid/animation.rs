use super::transform::sin_cos;
use crate::animation::sampling::Track;
use crate::formats::clip::Clip;
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::Vec3;
use std::collections::BTreeMap;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Mode {
    Linear,
    Step,
    CatmullRom,
    Bezier,
}

impl Mode {
    pub fn read(name: Option<&str>) -> Self {
        match name {
            Some("step") => Self::Step,
            Some("catmullrom") => Self::CatmullRom,
            Some("bezier") => Self::Bezier,
            _ => Self::Linear,
        }
    }
}

#[derive(Clone, Copy, Default)]
pub struct Handle {
    pub time: Vec3,
    pub offset: Vec3,
}

pub struct Frame {
    pub time: f32,
    pub value: Vec3,
    pub before: Vec3,
    pub mode: Mode,
    pub left: Handle,
    pub right: Handle,
}

struct Point {
    time: f32,
    incoming: Vec3,
    value: Vec3,
    outgoing: Vec3,
}

impl Point {
    fn new(time: f32, value: Vec3) -> Self {
        Self {
            time,
            incoming: Vec3::ZERO,
            value,
            outgoing: Vec3::ZERO,
        }
    }
}

fn orientation(angles: Vec3) -> [f32; 4] {
    let half = angles * (std::f32::consts::PI / 180.) * 0.5;
    let (sx, cx) = sin_cos(half.x);
    let (sy, cy) = sin_cos(half.y);
    let (sz, cz) = sin_cos(half.z);
    [
        sx * (cy * cz) - cx * (sy * sz),
        cx * (sy * cz) + sx * (cy * sz),
        cx * (cy * sz) - sx * (sy * cz),
        cx * (cy * cz) + sx * (sy * sz),
    ]
}

pub struct Animation {
    clip: Clip,
    keys: BTreeMap<u32, [u32; 3]>,
}

impl Animation {
    pub fn new(length: f32, looping: bool) -> Result<Self> {
        if !length.is_finite() || length < 0. {
            return Err(Error::Input);
        }
        Ok(Self {
            clip: Clip {
                duration: length,
                looping,
                ..Clip::default()
            },
            keys: BTreeMap::new(),
        })
    }

    pub fn channel(
        &mut self,
        joint: u32,
        rotation: Vec3,
        channel: usize,
        mut frames: Vec<Frame>,
    ) -> Result<()> {
        if frames.is_empty() {
            return Ok(());
        }
        if frames.iter().any(|k| !k.time.is_finite() || k.time < 0.) {
            return Err(Error::Input);
        }
        frames.sort_by(|a, b| a.time.total_cmp(&b.time));
        frames.dedup_by(|new, old| {
            if new.time != old.time {
                return false;
            }
            std::mem::swap(new, old);
            true
        });
        self.clip.duration = self.clip.duration.max(frames[frames.len() - 1].time);
        let scale = if channel == 0 { super::UNIT } else { 1. };
        let origin = if channel == 1 { rotation } else { Vec3::ZERO };
        let pool = &mut self.clip.pool;
        let offset = u32::try_from(pool.len() + 1).map_err(|_| Error::Capacity)?;
        self.keys.entry(joint).or_default()[channel] = offset;
        let step = frames.iter().all(|v| v.mode == Mode::Step);
        if step
            || frames.len() == 1
            || frames
                .iter()
                .all(|v| v.mode == Mode::Linear && v.value == v.before)
        {
            pool.extend([frames.len() as u32, 3, u32::from(!step), 0]);
            pool.extend(frames.iter().map(|v| v.time.to_bits()));
            for p in frames {
                add(pool, p.value * scale + origin)?;
            }
        } else {
            spline(&frames, scale, origin, self.clip.looping, pool)?;
        }
        Ok(())
    }

    pub fn finish(mut self, scene: &mut Scene, name: &str, rotations: &[Vec3]) -> Result<()> {
        for (joint, keys) in self.keys {
            let angles = *rotations.get(joint as usize).ok_or(Error::Input)?;
            self.clip.joints.push(Track::new(
                joint,
                keys,
                [0.; 3],
                orientation(angles),
                [1.; 3],
            )?);
        }
        let label = scene.label(name)?;
        self.clip.finish(scene, label)
    }
}

fn add(pool: &mut Vec<u32>, value: Vec3) -> Result<()> {
    if !value.is_finite() {
        return Err(Error::Input);
    }
    pool.extend(value.to_array().map(f32::to_bits));
    Ok(())
}

fn spline(
    keys: &[Frame],
    scale: f32,
    origin: Vec3,
    looping: bool,
    pool: &mut Vec<u32>,
) -> Result<()> {
    let mut points = Vec::with_capacity(keys.len());
    points.push(Point::new(keys[0].time, keys[0].value));
    let timed = keys.iter().any(|key| key.mode == Mode::Bezier);
    let mut timing = Vec::new();
    for (i, pair) in keys.windows(2).enumerate() {
        let (a, b) = (&pair[0], &pair[1]);
        let end = if a.mode == Mode::Step {
            a.value
        } else {
            b.before
        };
        let jump = end != b.value;
        let time = if jump { b.time.next_down() } else { b.time };
        if time > a.time {
            let index = points.len() - 1;
            let left = &mut points[index];
            let mut right = Point::new(time, end);
            let dt = time - a.time;
            if a.mode != Mode::Step {
                if a.mode == Mode::CatmullRom || b.mode == Mode::CatmullRom {
                    let prev = if i > 0 {
                        &keys[i - 1]
                    } else if looping {
                        &keys[keys.len() - 2]
                    } else {
                        a
                    };
                    let next = keys
                        .get(i + 2)
                        .unwrap_or(if looping { &keys[1] } else { b });
                    left.outgoing =
                        (end - if a.before == a.value {
                            prev.value
                        } else {
                            a.value
                        }) * (0.5 / dt);
                    right.incoming = (if jump { end } else { next.before } - a.value) * (0.5 / dt);
                } else if a.mode == Mode::Bezier || b.mode == Mode::Bezier {
                    timing.resize((index + 1) * 6, -1.0f32);
                    for axis in 0..3 {
                        timing[index * 6 + 2 * axis] = (a.right.time[axis] / dt).clamp(0., 1.);
                        timing[index * 6 + 2 * axis + 1] =
                            (1. + b.left.time[axis] / dt).clamp(0., 1.);
                    }
                    left.outgoing = a.right.offset * (3. / dt);
                    right.incoming = b.left.offset * (-3. / dt);
                } else {
                    left.outgoing = (end - a.value) * dt.recip();
                    right.incoming = left.outgoing;
                }
            }
            points.push(right);
        }
        if jump {
            points.push(Point::new(b.time, b.value));
        }
    }
    pool.extend([points.len() as u32, 3, 2, u32::from(timed)]);
    pool.extend(points.iter().map(|p| p.time.to_bits()));
    if timed {
        timing.resize((points.len() - 1) * 6, -1.);
    }
    for p in points {
        add(pool, p.incoming * scale)?;
        add(pool, p.value * scale + origin)?;
        add(pool, p.outgoing * scale)?;
    }
    pool.extend(timing.into_iter().map(f32::to_bits));
    Ok(())
}
