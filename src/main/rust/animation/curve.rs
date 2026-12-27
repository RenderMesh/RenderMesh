use crate::schema::{Error, Result};
use glam::{EulerRot, Quat, Vec3};

struct Tangents<'a> {
    outgoing: &'a [f32],
    incoming: &'a [f32],
    handles: &'a [f32],
    duration: f32,
}

pub(super) struct Interval<'a> {
    start: &'a [f32],
    end: &'a [f32],
    factor: f32,
    tangents: Option<Tangents<'a>>,
}

impl<'a> Interval<'a> {
    pub(super) fn select(pool: &'a [f32], key: u32, time: f32) -> Result<Self> {
        let offset = key.checked_sub(1).ok_or(Error::Layout)? as usize;
        let Some([count, width, mode, timing, data @ ..]) = pool.get(offset..) else {
            return Err(Error::Layout);
        };
        let count = count.to_bits() as usize;
        let width = width.to_bits() as usize;
        let mode = mode.to_bits();
        let timing = timing.to_bits();
        if count == 0 || width == 0 || mode > 2 || timing > 1 || (timing != 0 && mode != 2) {
            return Err(Error::Layout);
        }
        let (times, data) = data.split_at_checked(count).ok_or(Error::Layout)?;
        let stride = if mode == 2 { width * 3 } else { width };
        let size = stride.checked_mul(count).ok_or(Error::Layout)?;
        let (data, handles) = data.split_at_checked(size).ok_or(Error::Layout)?;
        let left = times.partition_point(|&t| t <= time).saturating_sub(1);
        let index = left * stride + if mode == 2 { width } else { 0 };
        let start = &data[index..index + width];
        if mode == 0 || time <= times[left] || left + 1 == count {
            return Ok(Self {
                start,
                end: &[],
                factor: 0.0,
                tangents: None,
            });
        }
        let duration = times[left + 1] - times[left];
        let factor = (time - times[left]) / duration;
        if !duration.is_finite() || duration <= 0.0 || !(0.0..=1.0).contains(&factor) {
            return Err(Error::Input);
        }
        let next = index + stride;
        let end = &data[next..next + width];
        let tangents = if mode == 2 {
            let handles = if timing == 0 {
                &[]
            } else {
                let start = left * width * 2;
                handles.get(start..start + width * 2).ok_or(Error::Layout)?
            };
            Some(Tangents {
                outgoing: &data[index + width..index + width * 2],
                incoming: &data[next - width..next],
                handles,
                duration,
            })
        } else {
            None
        };
        Ok(Self {
            start,
            end,
            factor,
            tangents,
        })
    }

    pub(super) fn width(&self) -> usize {
        self.start.len()
    }

    pub(super) fn blend(&self, out: &mut [f32]) -> Result<()> {
        if out.len() != self.width() {
            return Err(Error::Layout);
        }
        let t = self.factor;
        if self.end.is_empty() {
            out.copy_from_slice(self.start);
        } else if let Some(slope) = &self.tangents {
            let square = t * t;
            let blend = square * (3.0 - 2.0 * t);
            let outgoing = t * (t - 1.0) * (t - 1.0) * slope.duration;
            let incoming = square * (t - 1.0) * slope.duration;
            for (i, target) in out.iter_mut().enumerate() {
                let (a, b) = (self.start[i], self.end[i]);
                let (u, v) = (slope.outgoing[i], slope.incoming[i]);
                *target = if !slope.handles.is_empty() && slope.handles[2 * i] >= 0.0 {
                    let k = bezier_time(t, slope.handles[2 * i], slope.handles[2 * i + 1]);
                    let h = k * k * (3.0 - 2.0 * k);
                    a * (1.0 - h) + b * h + slope.duration * k * (k - 1.0) * ((k - 1.0) * u + k * v)
                } else {
                    a * (1.0 - blend) + b * blend + u * outgoing + v * incoming
                };
            }
        } else {
            for ((target, a), b) in out.iter_mut().zip(self.start).zip(self.end) {
                *target = a + (b - a) * t;
            }
        }
        Ok(())
    }

    pub(super) fn vector(&self) -> Result<Vec3> {
        let mut value = [0.0; 3];
        self.blend(&mut value)?;
        Ok(value.into())
    }

    pub(super) fn rotation(&self) -> Result<Quat> {
        match self.width() {
            3 => {
                let v = self.vector()? * (std::f32::consts::PI / 180.0);
                Ok(Quat::from_euler(EulerRot::ZYX, v.z, v.y, v.x))
            }
            4 if self.tangents.is_none() && !self.end.is_empty() => {
                let a = normalize(Quat::from_slice(self.start))?;
                let b = normalize(Quat::from_slice(self.end))?;
                slerp(a, b, self.factor)
            }
            4 => {
                let mut value = [0.0; 4];
                self.blend(&mut value)?;
                normalize(Quat::from_array(value))
            }
            _ => Err(Error::Layout),
        }
    }
}

fn dot(a: Quat, b: Quat) -> f32 {
    a.x * b.x + (a.y * b.y + (a.z * b.z + a.w * b.w))
}

fn normalize(q: Quat) -> Result<Quat> {
    let square = dot(q, q);
    if square <= 0.0 || !square.is_finite() {
        return Err(Error::Input);
    }
    Ok(q * square.sqrt().recip())
}

fn slerp(a: Quat, b: Quat, t: f32) -> Result<Quat> {
    let cosine = dot(a, b);
    let magnitude = cosine.abs();
    let (start, end) = if 1.0 - magnitude > 1e-6 {
        let square = 1.0 - magnitude * magnitude;
        let inv = square.sqrt().recip();
        let angle = f64::from(square * inv).atan2(f64::from(magnitude)) as f32;
        let weight = |x: f32| f64::from(x * angle).sin() as f32 * inv;
        (weight(1.0 - t), weight(t))
    } else {
        (1.0 - t, t)
    };
    let end = if cosine < 0.0 { -end } else { end };
    normalize(a * start + b * end)
}

pub(super) fn bezier_time(time: f32, a: f32, b: f32) -> f32 {
    let (mut low, mut high) = (0.0, 1.0);
    let mut t = time;
    for _ in 0..16 {
        let u = 1.0 - t;
        let delta = t * (3.0 * u * (u * a + t * b) + t * t) - time;
        if delta.abs() <= 1e-6 {
            break;
        }
        if delta < 0.0 {
            low = t;
        } else {
            high = t;
        }
        let slope = 3.0 * (a * u * u + 2.0 * (b - a) * u * t + (1.0 - b) * t * t);
        let next = t - delta / slope;
        t = if next > low && next < high {
            next
        } else {
            (low + high) * 0.5
        };
    }
    t
}
