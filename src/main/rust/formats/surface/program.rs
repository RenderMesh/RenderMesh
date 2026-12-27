use crate::schema::{Error, Result, read};
use glam::Vec4;

#[derive(Clone)]
pub(super) struct Program<'a> {
    code: &'a [[u32; 5]],
    values: Vec<Vec4>,
    result: usize,
    fallback: f32,
}

impl<'a> Program<'a> {
    pub fn new(bytes: &'a [u8], slot: u32, fallback: f32) -> Result<Self> {
        let code = read::<[u32; 5]>(bytes)?;
        if code.len() > 4096 || slot as usize >= code.len() + 3 || !fallback.is_finite() {
            return Err(Error::Layout);
        }
        for (i, &[op, a, b, c, d]) in code.iter().enumerate() {
            if op > 31 || op != 0 && a.max(b).max(c).max(d) as usize >= i + 3 {
                return Err(Error::Input);
            }
        }
        Ok(Self {
            code,
            values: vec![Vec4::ZERO; code.len() + 3],
            result: slot as usize,
            fallback,
        })
    }

    pub fn eval(&mut self, x: Vec4, y: Vec4, z: Vec4) -> Vec4 {
        let values = &mut self.values;
        values[0] = x;
        values[1] = y;
        values[2] = z;
        for (i, &[op, first, second, third, fourth]) in self.code.iter().enumerate() {
            if op == 0 {
                values[i + 3] = Vec4::splat(f32::from_bits(first));
                continue;
            }
            let a = values[first as usize];
            let b = values[second as usize];
            values[i + 3] = match op {
                1 => a + b,
                2 => a - b,
                3 => a * b,
                4 => a / b,
                5 => a.min(b),
                6 => a.max(b),
                7 => a.abs(),
                8 => a.map(f32::sqrt),
                9 => a.map(f32::sin),
                10 => a.map(f32::cos),
                11 => a.map(f32::tan),
                12 => a.map(f32::asin),
                13 => a.map(f32::acos),
                14 => a.map(f32::atan),
                15 => Vec4::from_array(std::array::from_fn(|k| a[k].atan2(b[k]))),
                16 => a % b,
                17 => Vec4::from_array(std::array::from_fn(|k| a[k].powf(b[k]))),
                18 => a.exp(),
                19 => a.map(f32::ln),
                20 => a.map(f32::log2),
                21 => a.map(f32::log10),
                22 => a.map(f32::cosh),
                23 => a.map(f32::sinh),
                24 => a.map(f32::tanh),
                25 => a.round(),
                26 => a.ceil(),
                27 => a.floor(),
                28 => Vec4::select(a.cmpeq(Vec4::ZERO), Vec4::ZERO, a.signum()),
                29 => a - a.floor(),
                30 => a - (a / b).floor() * b,
                31 => Vec4::select(a.cmplt(b), values[third as usize], values[fourth as usize]),
                _ => unreachable!(),
            };
        }
        let result = values[self.result];
        Vec4::select(result.is_finite_mask(), result, Vec4::splat(self.fallback))
    }
}
