use super::curve::bezier_time;
use crate::schema::{Error, Result};
use bytemuck::{Pod, Zeroable, cast_slice};
use glam::{Mat4, Quat, Vec3, Vec4};

pub fn point(m: Mat4, p: Vec3) -> Vec3 {
    (m.x_axis * p.x + (m.y_axis * p.y + (m.z_axis * p.z + m.w_axis))).truncate()
}

pub fn translate(mut m: Mat4, p: Vec3) -> Mat4 {
    m.w_axis = point(m, p).extend(1.);
    m
}

pub fn sin_cos(rad: f32) -> (f32, f32) {
    use std::f32::consts::{FRAC_PI_2, PI, TAU};
    let s = f64::from(rad).sin() as f32;
    let c = (1. - s * s).sqrt();
    let a = rad + FRAC_PI_2;
    let b = a - (a / TAU).trunc() * TAU;
    let t = if b < 0. { b + TAU } else { b };
    (s, if t >= PI { -c } else { c })
}

pub fn rotate(mut m: Mat4, axis: usize, angle: f32) -> Mat4 {
    let (s, c) = sin_cos(angle);
    let a = (axis + 1) % 3;
    let b = (axis + 2) % 3;
    let (x, y) = (m.col(a), m.col(b));
    *m.col_mut(a) = x * c + y * s;
    *m.col_mut(b) = x * (-s) + y * c;
    m
}

pub fn axes(order: u32) -> Result<[usize; 3]> {
    [
        [2, 1, 0],
        [1, 2, 0],
        [0, 2, 1],
        [2, 0, 1],
        [1, 0, 2],
        [0, 1, 2],
    ]
    .get(order as usize)
    .copied()
    .ok_or(Error::Input)
}

pub fn rotation(degrees: Vec3, order: u32) -> Result<Quat> {
    let mut q = Quat::IDENTITY;
    for axis in axes(order)? {
        let (s, c) = sin_cos(degrees[axis].to_radians() * 0.5);
        let mut v = Vec4::W * c;
        v[axis] = s;
        q *= Quat::from_array(v.to_array());
    }
    Ok(q)
}

pub fn orient(m: Mat4, q: Quat) -> Mat4 {
    let [x, y, z, w] = q.to_array();
    let (xx, yy, zz, ww) = (x * x, y * y, z * z, w * w);
    let [xy, xz, yz, xw, yw, zw] = [x * y, x * z, y * z, x * w, y * w, z * w].map(|x| x + x);
    let basis = Mat4::from_cols(
        Vec4::new(ww + xx - zz - yy, xy + zw, xz - yw, 0.),
        Vec4::new(xy - zw, yy - zz + ww - xx, yz + xw, 0.),
        Vec4::new(yw + xz, yz - xw, zz - yy - xx + ww, 0.),
        Vec4::W,
    );
    let axis = |v: Vec4| m.x_axis * v.x + m.y_axis * v.y + m.z_axis * v.z;
    Mat4::from_cols(
        axis(basis.x_axis),
        axis(basis.y_axis),
        axis(basis.z_axis),
        m.w_axis,
    )
}

pub fn scale(mut m: Mat4, v: Vec3) -> Mat4 {
    m.x_axis *= v.x;
    m.y_axis *= v.y;
    m.z_axis *= v.z;
    m
}

pub fn inherit(mut m: Mat4, s: Vec3, component: bool) -> Mat4 {
    if s == Vec3::ONE {
        return m;
    }
    let inv = s.map(|x| if x == 0. { 0. } else { x.recip() }).extend(1.);
    m.x_axis *= inv;
    m.y_axis *= inv;
    m.z_axis *= inv;
    if component { scale(m, s) } else { m }
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
pub struct Pivot {
    pub translation: [f32; 3],
    pub rotation: [f32; 3],
    pub scale: [f32; 3],
    pub order: u32,
    pub pre: [f32; 4],
    pub post: [f32; 4],
    pub first: [f32; 3],
    pub middle: [f32; 3],
    pub last: [f32; 3],
    pub keys: [u32; 9],
    pub component: u32,
    pub parent: [f32; 3],
    pub factors: [[u32; 2]; 3],
}

fn slice(pool: &[f32], start: u32, count: usize) -> Result<&[f32]> {
    pool.get(start as usize..)
        .and_then(|v| v.get(..count))
        .ok_or(Error::Layout)
}

#[derive(Default)]
pub(super) struct Scales(Vec<(u32, f32)>);

impl Scales {
    fn apply(&mut self, value: &mut f32, pool: &[f32], keys: &[f32], time: f32) -> Result<()> {
        const SLOTS: usize = 4093;
        if keys.len() >= 8 && self.0.is_empty() {
            self.0.resize(SLOTS, (0, 0.0));
        }
        for key in keys {
            let key = key.to_bits();
            *value *= if let Some(slot) = self.0.get_mut(key as usize % SLOTS) {
                if slot.0 != key || key == 0 {
                    *slot = (key, scalar(pool, key, time)?);
                }
                slot.1
            } else {
                scalar(pool, key, time)?
            };
        }
        Ok(())
    }
}

impl Pivot {
    pub(super) fn sample(pool: &[f32], at: u32, time: f32, scales: &mut Scales) -> Result<Mat4> {
        let data = slice(pool, at, size_of::<Self>() / 4)?;
        let p = &bytemuck::cast_slice::<f32, Self>(data)[0];
        let mut values = [
            Vec3::from(p.translation),
            Vec3::from(p.rotation),
            Vec3::from(p.scale),
        ];
        for (i, &key) in p.keys.iter().enumerate() {
            if key != 0 {
                values[i / 3][i % 3] = scalar(pool, key, time)?;
            }
        }
        let [t, r, s] = values;
        let mut m = orient(
            Mat4::from_translation(t + Vec3::from(p.first)),
            Quat::from_array(p.pre),
        );
        for axis in axes(p.order)? {
            m = rotate(m, axis, r[axis].to_radians());
        }
        m = orient(m, Quat::from_array(p.post));
        m = translate(scale(translate(m, p.middle.into()), s), p.last.into());
        let mut parent = Vec3::from(p.parent);
        for (axis, &[offset, count]) in p.factors.iter().enumerate() {
            let keys = slice(pool, offset, count as usize)?;
            scales.apply(&mut parent[axis], pool, keys, time)?;
        }
        Ok(inherit(m, parent, p.component != 0))
    }
}

pub const CONSTANT: u32 = 2;
pub const CUBIC: u32 = 8;
pub const NEXT: u32 = 256;
pub const THIRD: f32 = 1. / 3.;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable, Default)]
pub struct Key {
    pub time: f32,
    pub value: f32,
    pub mode: u32,
    pub right: f32,
    pub left: f32,
    pub outgoing: f32,
    pub incoming: f32,
}

fn scalar(pool: &[f32], index: u32, time: f32) -> Result<f32> {
    let [count, data @ ..] = pool
        .get(index.checked_sub(1).ok_or(Error::Layout)? as usize..)
        .ok_or(Error::Layout)?
    else {
        return Err(Error::Layout);
    };
    let keys: &[Key] = cast_slice(slice(
        data,
        0,
        count.to_bits() as usize * (size_of::<Key>() / 4),
    )?);
    let first = keys.first().ok_or(Error::Layout)?;
    if time <= first.time || keys.len() == 1 {
        return Ok(first.value);
    }
    let end = keys.partition_point(|k| k.time <= time);
    let a = keys.get(end.wrapping_sub(1)).ok_or(Error::Layout)?;
    if end == keys.len() || time == a.time {
        return Ok(a.value);
    }
    let b = keys[end];
    if a.mode & CONSTANT != 0 {
        return Ok(if a.mode & NEXT != 0 { b.value } else { a.value });
    }
    let u = (time - a.time) / (b.time - a.time);
    if a.mode & CUBIC == 0 {
        return Ok(a.value + (b.value - a.value) * u);
    }
    let t = if a.right == THIRD && a.left == THIRD {
        u
    } else {
        bezier_time(u, a.right, 1. - a.left)
    };
    let blend = t * t * (3. - 2. * t);
    Ok(a.value * (1. - blend)
        + b.value * blend
        + t * (t - 1.) * ((t - 1.) * a.outgoing + t * a.incoming))
}

pub const BLEND: u32 = 1 << 31;

pub fn blend(knots: &[f32], zero: usize, percent: f32, out: &mut [f32]) -> Result<()> {
    if knots.len() < 2 || knots.len() != out.len() + 1 || zero >= knots.len() {
        return Err(Error::Layout);
    }
    out.fill(0.);
    let right = knots.partition_point(|&v| v < percent).clamp(1, out.len());
    let t = (percent - knots[right - 1]) / (knots[right] - knots[right - 1]);
    for (index, weight) in [(right - 1, 1. - t), (right, t)] {
        if index != zero {
            out[index - usize::from(index > zero)] = weight;
        }
    }
    Ok(())
}

pub(super) fn weights<'a>(
    pool: &[f32],
    key: u32,
    time: f32,
    remaining: &'a mut [f32],
) -> Result<(&'a mut [f32], &'a mut [f32])> {
    let header = slice(pool, key ^ BLEND, 3)?;
    let size = header[0].to_bits() as usize;
    let pct = scalar(pool, header[2].to_bits(), time)?;
    let knots = slice(pool, (key ^ BLEND) + 3, size + 1)?;
    let (out, rest) = remaining.split_at_mut_checked(size).ok_or(Error::Layout)?;
    blend(knots, header[1].to_bits() as usize, pct, out)?;
    Ok((out, rest))
}

#[test]
fn ancestor_curves_preserve_order_time_and_key_identity() {
    let mut pool = vec![0.0; 4120];
    for (index, start, end) in [(0, 1.01, 0.97), (4093, 0.94, 1.13)] {
        pool[index] = f32::from_bits(2);
        let curve = [
            Key {
                value: start,
                ..Key::default()
            },
            Key {
                time: 1.,
                value: end,
                ..Key::default()
            },
        ];
        pool[index + 1..index + 15].copy_from_slice(cast_slice(&curve));
    }
    let ids = [1, 1, 4094, 4094, 1, 4094, 1, 1, 1, 4094].map(f32::from_bits);
    for time in [0.0, 0.25, 0.9, 1.0] {
        let mut cache = Scales::default();
        for length in [1, 7, 8, 10, 2, 9] {
            let keys = &ids[..length];
            let mut actual = 3.1;
            cache.apply(&mut actual, &pool, keys, time).unwrap();
            let expected = keys.iter().fold(3.1_f32, |product, key| {
                product * scalar(&pool, key.to_bits(), time).unwrap()
            });
            assert_eq!(actual.to_bits(), expected.to_bits());
        }
        let mut value = 1.;
        assert!(matches!(
            cache.apply(&mut value, &pool, &[0.0], time),
            Err(Error::Layout)
        ));
    }
}
