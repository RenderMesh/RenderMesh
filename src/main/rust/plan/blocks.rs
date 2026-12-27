use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};

const SECTIONS: usize = 27;
const EDGE: usize = 16;
const CELLS: usize = EDGE * EDGE * EDGE;
const TABLE_START: u32 = 8;
const MATERIALS: usize = 8192;

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Section {
    x: i32,
    y: i32,
    z: i32,
    slot: u32,
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Layout {
    origin: [i32; 3],
    ready: u32,
    sections: [Section; SECTIONS],
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Material {
    bounds: [[f64; 3]; 2],
    faces: [[[f32; 2]; 2]; 6],
    flags: u32,
    color: u32,
    light: u32,
    reserved: u32,
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct View {
    eye: [f64; 3],
    flags: u32,
    reserved: u32,
}

fn extent([x, y, z]: [f64; 3]) -> u32 {
    let quantize = |v: f64| (v.clamp(0.0, 1.0) * 256.0).round() as u32;
    quantize(x) | (quantize(y) << 9) | (quantize(z) << 18)
}

fn uv([u, v]: [f32; 2]) -> u32 {
    let encode = |f: f32| (f.clamp(0.0, 1.0) * 65535.0).round() as u32;
    encode(u) | (encode(v) << 16)
}

fn tint(rgb: u32) -> u32 {
    ((rgb & 0xf80000) >> 6) | ((rgb & 0xf800) << 7) | ((rgb & 0xf8) << 20)
}

impl Material {
    fn encode(&self, out: &mut [u32; 16]) {
        out[0] = self.flags;
        out[1] = extent(self.bounds[0]);
        out[2] = extent(self.bounds[1]);
        out[3] = if self.color == 0 {
            0x808080
        } else {
            self.color
        };
        for (face, corners) in self.faces.iter().zip(out[4..].as_chunks_mut::<2>().0) {
            *corners = face.map(uv);
        }
    }
}

pub fn locate(input: &[u8], _: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let [eye] = read::<[i32; 3]>(input)? else {
        return Err(Error::Layout);
    };
    let [layout] = write::<Layout>(output)? else {
        return Err(Error::Layout);
    };
    let center = eye.map(|v| v.div_euclid(EDGE as i32));
    let origin = center.map(|v| (v - 1).saturating_mul(EDGE as i32));
    if layout.ready == 1 && layout.origin == origin {
        return Ok(0);
    }
    layout.ready = 1;
    layout.origin = origin;
    for (i, section) in layout.sections.iter_mut().enumerate() {
        let x = center[0] + (i / 3 % 3) as i32 - 1;
        let y = center[1] + (i % 3) as i32 - 1;
        let z = center[2] + (i / 9) as i32 - 1;
        let slot = x.rem_euclid(3) + 3 * z.rem_euclid(3) + 9 * y.rem_euclid(3);
        *section = Section {
            x,
            y,
            z,
            slot: slot as u32,
        };
    }
    Ok(1)
}

pub fn section(
    input: &[u8],
    materials: &[u8],
    table: &mut [u8],
    output: &mut [u8],
) -> Result<usize> {
    let samples = read::<[u32; 2]>(input)?;
    let entries = read::<Material>(materials)?;
    let palette = write::<[u32; 16]>(table)?;
    let blocks = write::<u32>(output)?;
    if samples.len() != CELLS
        || entries.len() < 2
        || entries.len() > MATERIALS
        || palette.len() < entries.len()
        || blocks.len() != CELLS
    {
        return Err(Error::Layout);
    }
    let first = (palette[0][0] as usize).max(1);
    if first > entries.len() {
        return Err(Error::Input);
    }
    for (i, entry) in entries.iter().enumerate().skip(first) {
        entry.encode(&mut palette[i]);
    }
    palette[0][0] = entries.len() as u32;
    let mut layers = 0;
    for (y, (source, target)) in samples
        .as_chunks::<256>()
        .0
        .iter()
        .zip(blocks.as_chunks_mut::<256>().0)
        .enumerate()
    {
        let mut occupied = 0;
        for (&[id, color], block) in source.iter().zip(target) {
            let light = entries.get(id as usize).ok_or(Error::Input)?.light;
            *block = id | tint(color) | (light << 28);
            occupied |= *block;
        }
        layers |= usize::from(occupied != 0) << y;
    }
    Ok(layers)
}

pub fn index(input: &[u8], layers: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let [layout] = read::<Layout>(input)? else {
        return Err(Error::Layout);
    };
    let [layers] = read::<[u32; SECTIONS]>(layers)? else {
        return Err(Error::Layout);
    };
    let [header] = write::<[u32; 32]>(output)? else {
        return Err(Error::Layout);
    };
    let mut next = [0u32; 32];
    let mut occupied = 0u64;
    for (i, section) in layout.sections.iter().enumerate() {
        let mask = *layers.get(section.slot as usize).ok_or(Error::Input)?;
        if mask != 0 {
            let index = i / 3 % 3 + i / 9 * 3 + i % 3 * 9;
            next[index] = TABLE_START + section.slot * (CELLS / 4) as u32;
            occupied |= u64::from(mask) << (i % 3 * EDGE);
        }
    }
    next[28] = occupied.trailing_zeros().min(48);
    next[29] = 64 - occupied.leading_zeros();
    next[30] = occupied as u32;
    next[31] = (occupied >> 32) as u32;
    let changed = *header != next;
    if changed {
        *header = next;
    }
    Ok(usize::from(changed) | (usize::from(occupied != 0) << 1))
}

pub fn camera(input: &[u8], frame: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let [layout] = read::<Layout>(input)? else {
        return Err(Error::Layout);
    };
    let [view] = read::<View>(frame)? else {
        return Err(Error::Layout);
    };
    let [out] = write::<[u32; 4]>(output)? else {
        return Err(Error::Layout);
    };
    for (i, coord) in layout.origin.iter().enumerate() {
        out[i] = ((view.eye[i] - f64::from(*coord)) as f32).to_bits();
    }
    out[3] = view.flags;
    Ok(16)
}

const _: () = assert!(size_of::<Layout>() == 448);
const _: () = assert!(size_of::<Material>() == 160);
const _: () = assert!(size_of::<View>() == 32);
