use super::raster::tga_pixels;
use crate::schema::{Error, Result, read, write};
use glam::Vec4;
use std::sync::LazyLock;

static LINEAR: LazyLock<[f32; 256]> = LazyLock::new(|| {
    std::array::from_fn(|i| {
        let value = i as f32 / 255.0;
        if value <= 0.04045 {
            value / 12.92
        } else {
            ((value + 0.055) / 1.055).powf(2.4)
        }
    })
});

fn rgba([r, g, b, a]: [u8; 4]) -> Vec4 {
    let rgb = &*LINEAR;
    Vec4::new(
        rgb[r as usize],
        rgb[g as usize],
        rgb[b as usize],
        a as f32 / 255.0,
    )
}

fn srgb(linear: f32) -> u8 {
    let value = if linear <= 0.0031308 {
        linear * 12.92
    } else {
        1.055 * linear.powf(1.0 / 2.4) - 0.055
    };
    (value * 255.0 + 0.5) as u8
}

fn over(background: Vec4, layer: Vec4) -> Vec4 {
    background.lerp(layer.with_w(1.0), layer.w)
}

pub fn composite(input: &[u8], _: &[u8], header: &[u8], output: &mut [u8]) -> Result<usize> {
    let &[width, height, sw, sh, tint, mode] = read::<u32>(header)? else {
        return Err(Error::Layout);
    };
    let source = read::<[u8; 4]>(input)?;
    let destination = write::<[f32; 4]>(output)?;
    if width == 0
        || height == 0
        || u64::from(width) * u64::from(height) != destination.len() as u64
        || u64::from(sw) * u64::from(sh) != source.len() as u64
        || mode > 3
    {
        return Err(Error::Layout);
    }
    let factor = rgba(tint.to_le_bytes());
    for (y, row) in destination.chunks_exact_mut(width as usize).enumerate() {
        let sy = (2 * y + 1) * sh as usize / (2 * height as usize);
        for (x, dst) in row.iter_mut().enumerate() {
            let color = if source.is_empty() {
                factor
            } else {
                let sx = (2 * x + 1) * sw as usize / (2 * width as usize);
                rgba(source[sy * sw as usize + sx]) * factor
            };
            *dst = match mode {
                0 => color,
                1 => color.with_w(1.0),
                2 => over(Vec4::from_array(*dst), color),
                _ => Vec4::from_array(*dst) * color,
            }
            .to_array();
        }
    }
    Ok(output.len())
}

pub fn finish(input: &[u8], _: &[u8], header: &[u8], output: &mut [u8]) -> Result<usize> {
    let &[width, height, background] = read::<u32>(header)? else {
        return Err(Error::Layout);
    };
    let source = read::<[f32; 4]>(input)?;
    let destination = tga_pixels(output, width, height)?;
    if destination.len() != source.len() {
        return Err(Error::Layout);
    }
    let base = rgba(background.to_le_bytes());
    for (value, pixel) in source.iter().zip(destination) {
        let color = over(base, Vec4::from_array(*value));
        *pixel = [
            srgb(color.z),
            srgb(color.y),
            srgb(color.x),
            (color.w * 255.0 + 0.5) as u8,
        ];
    }
    Ok(output.len())
}
