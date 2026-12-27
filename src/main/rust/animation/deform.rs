use super::Matrix;
use crate::schema::{Directions, Error, MorphDelta, Result, Vertex, read, write};
use bytemuck::{Pod, Zeroable};
use glam::{Mat4, Quat, Vec2, Vec3, Vec4};
use half::f16;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Sample {
    position: [f32; 3],
    normal: [i8; 4],
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Rotation {
    real: [f32; 4],
    dual: [f32; 4],
}

struct Point {
    position: Vec3,
    normal: Vec3,
}

impl Point {
    fn new(position: [f32; 3], normal: [i8; 4]) -> Self {
        let [x, y, z, _] = normal.map(f32::from);
        Self {
            position: Vec3::from_array(position),
            normal: Vec3::new(x / 127.0, y / 127.0, z / 127.0),
        }
    }

    fn apply(&mut self, matrix: Mat4) {
        let x = matrix.x_axis.truncate();
        let y = matrix.y_axis.truncate();
        let z = matrix.z_axis.truncate();
        let p = self.position;
        self.position = x * p.x + (y * p.y + (z * p.z + matrix.w_axis.truncate()));
        let cofactor = y.cross(z);
        let n = self.normal;
        self.normal = cofactor * n.x + (z.cross(x) * n.y + x.cross(y) * n.z);
        if x.dot(cofactor) < 0.0 {
            self.normal = -self.normal;
        }
    }

    fn sample(&self) -> Sample {
        let n = self.normal;
        let length = n.x * n.x + (n.y * n.y + n.z * n.z);
        let unit = if length > 1e-30 {
            n * length.sqrt().recip()
        } else {
            n
        };
        let byte = |v: f32| (v.clamp(-1.0, 1.0) * 127.0) as i8;
        Sample {
            position: self.position.to_array(),
            normal: [byte(unit.x), byte(unit.y), byte(unit.z), 0],
        }
    }
}

struct Morphs<'a> {
    weights: &'a [f32],
    ranges: &'a [u32],
    deltas: &'a [MorphDelta],
    directions: &'a [Directions],
}

impl Morphs<'_> {
    fn apply(&self, index: usize, p: &mut Point) -> Result<()> {
        let start = self.ranges[index] as usize;
        let end = self.ranges[index + 1] as usize;
        if start > end || end > self.deltas.len() {
            return Err(Error::Input);
        }
        for i in start..end {
            let delta = self.deltas[i];
            let value = *self.weights.get(delta.index as usize).ok_or(Error::Input)?;
            if value == 0.0 {
                continue;
            }
            p.position += Vec3::from_array(delta.position) * value;
            if !self.directions.is_empty() {
                let [x, y, z, ..] = self.directions[i];
                let n = [x, y, z].map(|v| f16::from_bits(v).to_f32());
                p.normal += Vec3::from_array(n) * value;
            }
        }
        Ok(())
    }
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Attributes {
    uv: [f32; 2],
    color: u32,
}

pub fn attributes(
    [vertices, ranges, deltas, attributes, weights]: [&[u8]; 5],
    destination: &mut [u8],
) -> Result<usize> {
    let vertices = read::<Vertex>(vertices)?;
    let ranges = read::<u32>(ranges)?;
    let deltas = read::<MorphDelta>(deltas)?;
    let attributes = read::<Directions>(attributes)?;
    let weights = read::<f32>(weights)?;
    let output = write::<Attributes>(destination)?;
    if vertices.len() != output.len()
        || ranges.len() != output.len() + 1
        || attributes.len() != deltas.len()
    {
        return Err(Error::Layout);
    }
    for ((vertex, bounds), dest) in vertices.iter().zip(ranges.windows(2)).zip(output) {
        let start = bounds[0] as usize;
        let end = bounds[1] as usize;
        if start > end || end > deltas.len() {
            return Err(Error::Input);
        }
        let mut uv = Vec2::from_array(vertex.uv);
        let mut color = Vec4::from_array(vertex.color.to_le_bytes().map(f32::from)) / 255.0;
        for i in start..end {
            let weight = *weights.get(deltas[i].index as usize).ok_or(Error::Input)?;
            if weight == 0.0 {
                continue;
            }
            let [r, g, b, a, u, v, ..] = crate::schema::unpack_directions(attributes[i]);
            color += Vec4::new(r, g, b, a) * weight;
            uv += Vec2::new(u, v) * weight;
        }
        if !uv.is_finite() || !color.is_finite() {
            return Err(Error::Input);
        }
        let rgba = (color.clamp(Vec4::ZERO, Vec4::ONE) * 255.0 + 0.5).to_array();
        *dest = Attributes {
            uv: uv.to_array(),
            color: u32::from_le_bytes(rgba.map(|v| v as u8)),
        };
    }
    Ok(destination.len())
}

struct Skin<'a> {
    weights: &'a [[u32; 4]],
    extra: &'a [u32],
    modes: &'a [u32],
    palette: &'a [Matrix],
    rotations: &'a [Rotation],
}

impl Skin<'_> {
    fn joint(&self, entry: u32) -> Result<Mat4> {
        let key = (entry & 65535) as usize;
        Ok(Mat4::from_cols_array(
            self.palette.get(key).ok_or(Error::Input)?,
        ))
    }

    fn rotation(&self, entry: u32) -> Result<Rotation> {
        self.rotations
            .get((entry & 65535) as usize)
            .copied()
            .ok_or(Error::Input)
    }

    fn dual(&self, entries: &[u32; 4], point: &mut Point) -> Result<bool> {
        let mut real = Vec4::ZERO;
        let mut dual = Vec4::ZERO;
        for &entry in entries {
            let weight = (entry >> 16) as f32;
            if weight == 0.0 {
                continue;
            }
            let pair = self.rotation(entry)?;
            let q = Vec4::from_array(pair.real);
            if q == Vec4::ZERO {
                return Ok(false);
            }
            let signed = if q.dot(real) < 0.0 { -weight } else { weight };
            real += q * signed;
            dual += Vec4::from_array(pair.dual) * signed;
        }
        let length = real.length_squared();
        if length == 0.0 {
            return Ok(false);
        }
        let rotation = Quat::from_vec4(real * length.sqrt().recip());
        let shift = Quat::from_vec4(dual) * Quat::from_vec4(real).conjugate();
        point.position = rotation * point.position + shift.xyz() * (2.0 / length);
        point.normal = rotation * point.normal;
        Ok(true)
    }

    fn spherical(
        &self,
        mode: u32,
        entries: &[u32; 4],
        factor: f32,
        point: &mut Point,
    ) -> Result<bool> {
        let [a, b, ..] = *entries;
        let q0 = Quat::from_array(self.rotation(a)?.real);
        let q1 = Quat::from_array(self.rotation(b)?.real);
        if q0.length_squared() == 0.0 || q1.length_squared() == 0.0 {
            return Ok(false);
        }
        let start = self.modes[0] as usize + mode as usize;
        let v = self.modes.get(start..start + 6).ok_or(Error::Input)?;
        let center = Vec3::from_array([v[0], v[1], v[2]].map(f32::from_bits));
        let shift = Vec3::from_array([v[3], v[4], v[5]].map(f32::from_bits));
        let wa = (a >> 16) as f32 * factor;
        let wb = (b >> 16) as f32 * factor;
        let first = self.joint(a)?.transform_point3(center + shift * wb);
        let second = self.joint(b)?.transform_point3(center - shift * wa);
        let rotation = q0.slerp(q1, wb);
        point.position = rotation * (point.position - center) + wa * first + wb * second;
        point.normal = rotation * point.normal;
        Ok(true)
    }

    fn apply(&self, i: usize, p: &mut Point) -> Result<()> {
        let entries = &self.weights[i];
        let start = if self.extra.is_empty() {
            0
        } else {
            self.extra[i] as usize
        };
        let info = if start == 0 {
            0
        } else {
            *self.extra.get(start).ok_or(Error::Input)?
        };
        let total = entries.iter().map(|v| v >> 16).sum::<u32>() + (info >> 16);
        if total == 0 {
            return Ok(());
        }
        if entries[0] >> 16 == total {
            p.apply(self.joint(entries[0])?);
            return Ok(());
        }
        let factor = (total as f32).recip();
        if !self.modes.is_empty() {
            let mode = self.modes[i + 1];
            let applied = match mode {
                0 => false,
                u32::MAX => self.dual(entries, p)?,
                _ => self.spherical(mode, entries, factor, p)?,
            };
            if applied {
                return Ok(());
            }
        }
        let mut result = Mat4::ZERO;
        let mut add = |entry: u32| -> Result<()> {
            let weight = entry >> 16;
            if weight != 0 {
                result += self.joint(entry)? * (weight as f32 * factor);
            }
            Ok(())
        };
        for &entry in entries {
            add(entry)?;
        }
        if start != 0 {
            let count = (info & 65535) as usize;
            let more = self
                .extra
                .get(start + 1..start + 1 + count)
                .ok_or(Error::Input)?;
            for &entry in more {
                add(entry)?;
            }
        }
        p.apply(result);
        Ok(())
    }
}

pub fn apply(streams: [&[u8]; 12], output: &mut [u8]) -> Result<usize> {
    let [
        source,
        weights,
        extra,
        modes,
        ranges,
        deltas,
        directions,
        mapping,
        surface,
        palette,
        rotations,
        frame,
    ] = streams;
    let source = read::<Vertex>(source)?;
    let output = write::<Sample>(output)?;
    let mapping = read::<u32>(mapping)?;
    let surface = read::<Sample>(surface)?;
    let [x, y, z, values @ ..] = read::<f32>(frame)? else {
        return Err(Error::Layout);
    };
    let center = Vec3::new(*x, *y, *z);
    let morphs = Morphs {
        weights: values,
        ranges: read(ranges)?,
        deltas: read(deltas)?,
        directions: read(directions)?,
    };
    let skin = Skin {
        weights: read(weights)?,
        extra: read(extra)?,
        modes: read(modes)?,
        palette: read(palette)?,
        rotations: read(rotations)?,
    };
    let count = source.len();
    if output.len() != count
        || (!mapping.is_empty() && mapping.len() != count)
        || (!morphs.ranges.is_empty() && morphs.ranges.len() != count + 1)
        || (!morphs.directions.is_empty() && morphs.directions.len() != morphs.deltas.len())
        || (!skin.palette.is_empty() && skin.weights.len() != count)
        || (!skin.extra.is_empty() && skin.extra.len() < count)
        || (!skin.modes.is_empty() && skin.modes.len() <= count)
    {
        return Err(Error::Layout);
    }
    let mut extent = 0.0_f32;
    for (i, (src, dest)) in source.iter().zip(output).enumerate() {
        let index = if mapping.is_empty() {
            0
        } else {
            mapping[i] as usize
        };
        let p = if index != 0 {
            let sample = surface.get(index - 1).ok_or(Error::Input)?;
            Point::new(sample.position, sample.normal)
        } else {
            let mut point = Point::new(src.position, src.normal);
            if !values.is_empty() && !morphs.ranges.is_empty() {
                morphs.apply(i, &mut point)?;
            }
            if !skin.palette.is_empty() {
                skin.apply(i, &mut point)?;
            }
            point
        };
        let d = p.position - center;
        let distance = d.x * d.x + (d.y * d.y + d.z * d.z);
        if !distance.is_finite() || !p.normal.is_finite() {
            return Err(Error::Input);
        }
        extent = extent.max(distance);
        *dest = p.sample();
    }
    Ok(extent.sqrt().to_bits() as usize)
}

const _: () = assert!(size_of::<Sample>() == 16);
const _: () = assert!(size_of::<Rotation>() == 32);
