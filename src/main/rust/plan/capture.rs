use crate::plan::sky::{BOUNCE, DIRECT, GLOW, History, PREVIOUS_LIGHT, REFLECT, STATIONARY, Sky};
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use glam::Mat4;

const STABLE: u32 = 64;
const BLOCKS: u32 = 128;
const SHARED: u32 = 256;
const HISTORY: u32 = 512;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Camera {
    lens: [f32; 16],
    view: [f32; 16],
    size: [u32; 2],
    zero_to_one: u32,
    available: u32,
    emission: f32,
    bloom: f32,
    maximum: [u32; 2],
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Capture {
    size: [u32; 2],
    flags: u32,
    pipeline: u32,
    inverse_lens: [f32; 16],
    frame: [f32; 4],
    inverse_clip: [f32; 16],
    texel: [f32; 4],
    lighting: [f32; 4],
}

pub fn prepare(input: &[u8], scene: &[u8], memory: &mut [u8], output: &mut [u8]) -> Result<usize> {
    let [view] = read::<Camera>(input)? else {
        return Err(Error::Layout);
    };
    let [sky] = read::<Sky>(scene)? else {
        return Err(Error::Layout);
    };
    let [history] = write::<History>(memory)? else {
        return Err(Error::Layout);
    };
    let [capture] = write::<Capture>(output)? else {
        return Err(Error::Layout);
    };
    let last = *capture;
    history.captured = 0;
    capture.flags = sky.flags & (REFLECT | GLOW | (view.available & (DIRECT | BOUNCE)));
    if capture.flags == 0 || view.size.contains(&0) {
        return Ok(0);
    }
    if view.maximum.contains(&0) {
        return Err(Error::Input);
    }
    let lens = Mat4::from_cols_array(&view.lens);
    let clip = lens * Mat4::from_cols_array(&view.view);
    let inverse = lens.inverse();
    let world = clip.inverse();
    if !inverse.is_finite() || !world.is_finite() {
        return Ok(0);
    }
    let [width, height] = view.size;
    let [max_width, max_height] = view.maximum;
    let scale = width.div_ceil(max_width).max(height.div_ceil(max_height));
    capture.size = [width.div_ceil(scale), height.div_ceil(scale)];
    let [dx, dy] = capture.size.map(|v| 1.0 / v as f32);
    let depth = if view.zero_to_one != 0 { 1.0 } else { 2.0 };
    capture.inverse_lens = inverse.to_cols_array();
    capture.frame = [dx, dy, depth, 0.0];
    capture.inverse_clip = world.to_cols_array();
    capture.texel = [dx, dy, 1.0 / width as f32, 1.0 / height as f32];
    capture.lighting = [depth, view.emission, view.bloom, 0.0];
    history.clip = clip.to_cols_array();
    history.captured = capture.flags & REFLECT;
    let blocks = view.available & BLOCKS;
    let mut mode = 0;
    if capture.flags & BOUNCE != 0 {
        mode = 1 + u32::from(capture.flags & DIRECT != 0);
        if view.available & SHARED != 0 {
            mode += 2;
        }
        if view.available & STABLE != 0
            && sky.flags & STATIONARY != 0
            && last.inverse_clip == capture.inverse_clip
            && last.texel == capture.texel
            && last.lighting[..2] == capture.lighting[..2]
            && last.flags & BLOCKS == blocks
        {
            mode += 4;
            capture.flags |= HISTORY;
            history.captured |= PREVIOUS_LIGHT;
            if sky.flags & PREVIOUS_LIGHT != 0 {
                capture.lighting[3] = 1.0;
            }
        }
    }
    capture.flags |= blocks;
    capture.pipeline = mode * 2 + u32::from(blocks != 0);
    Ok(size_of::<Capture>())
}

const _: () = assert!(size_of::<Camera>() == 160);
const _: () = assert!(size_of::<Capture>() == 192);
