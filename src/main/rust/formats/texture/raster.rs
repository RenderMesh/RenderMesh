use crate::schema::{Error, Result, read, write};
use png::{BitDepth, ColorType, Decoder, Transformations};
use std::io::Cursor;

pub(super) const SIGNATURE: &[u8] = b"\x89PNG\r\n\x1a\n";

pub(super) fn rgba(input: &[u8], width: u32, height: u32, pixels: &mut [u8]) -> Result<()> {
    let mut decoder = Decoder::new(Cursor::new(input));
    decoder.set_ignore_text_chunk(true);
    decoder.set_ignore_iccp_chunk(true);
    decoder.set_transformations(Transformations::normalize_to_color8() | Transformations::ALPHA);
    let mut reader = decoder.read_info().map_err(|_| Error::Input)?;
    let required = reader.output_buffer_size().ok_or(Error::Capacity)?;
    if required > pixels.len() {
        return Err(Error::Capacity);
    }
    let frame = reader.next_frame(pixels).map_err(|_| Error::Input)?;
    if frame.width != width || frame.height != height || frame.bit_depth != BitDepth::Eight {
        return Err(Error::Unsupported);
    }
    match frame.color_type {
        ColorType::Rgba => {}
        ColorType::Rgb => {
            for i in (0..pixels.len() / 4).rev() {
                pixels.copy_within(3 * i..3 * i + 3, 4 * i);
                pixels[4 * i + 3] = 255;
            }
        }
        ColorType::GrayscaleAlpha | ColorType::Grayscale => {
            let channels = frame.color_type.samples();
            for i in (0..pixels.len() / 4).rev() {
                let gray = pixels[i * channels];
                let alpha = if channels == 2 {
                    pixels[i * 2 + 1]
                } else {
                    255
                };
                pixels[4 * i..4 * i + 4].copy_from_slice(&[gray, gray, gray, alpha]);
            }
        }
        ColorType::Indexed => return Err(Error::Unsupported),
    }
    Ok(())
}

fn include(span: &mut [u16; 2], pixel: usize) {
    if span[1] == 0 {
        span[0] = pixel as u16;
    }
    span[1] = pixel as u16 + 1;
}

pub fn edges(input: &[u8], _: &[u8], header: &[u8], output: &mut [u8]) -> Result<usize> {
    let &[width, height, step_x, step_y] = read::<u32>(header)? else {
        return Err(Error::Layout);
    };
    if step_x == 0
        || step_y == 0
        || width == 0
        || height == 0
        || width as u64 * height as u64 != (input.len() / 4) as u64
    {
        return Err(Error::Input);
    }
    let pixels = read::<[u8; 4]>(input)?;
    let spans = write::<[u16; 2]>(output)?;
    let columns = width.div_ceil(step_x) as usize;
    let rows = height.div_ceil(step_y) as usize;
    if columns.max(rows) > u16::MAX as usize || spans.len() != (columns + rows) * 2 {
        return Err(Error::Capacity);
    }
    spans.fill([0, 0]);
    let dx = step_x as usize;
    let dy = step_y as usize * width as usize;
    for y in 0..rows {
        for x in 0..columns {
            let index = y * dy + x * dx;
            if pixels[index][3] == 0 {
                continue;
            }
            if x == 0 || pixels[index - dx][3] == 0 {
                include(&mut spans[x], y);
            }
            if x + 1 == columns || pixels[index + dx][3] == 0 {
                include(&mut spans[columns + x], y);
            }
            if y == 0 || pixels[index - dy][3] == 0 {
                include(&mut spans[columns * 2 + y], x);
            }
            if y + 1 == rows || pixels[index + dy][3] == 0 {
                include(&mut spans[columns * 2 + rows + y], x);
            }
        }
    }
    Ok(output.len())
}

pub(super) fn tga_pixels(output: &mut [u8], width: u32, height: u32) -> Result<&mut [[u8; 4]]> {
    if !(1..=65535).contains(&width)
        || !(1..=65535).contains(&height)
        || output.len() as u64 != 18 + 4 * u64::from(width) * u64::from(height)
    {
        return Err(Error::Capacity);
    }
    let (header, data) = output.split_at_mut(18);
    header.fill(0);
    header[2] = 2;
    header[12..14].copy_from_slice(&(width as u16).to_le_bytes());
    header[14..16].copy_from_slice(&(height as u16).to_le_bytes());
    header[16] = 32;
    header[17] = 0x28;
    Ok(data.as_chunks_mut::<4>().0)
}

pub fn layer(input: &[u8], _: &[u8], header: &[u8], output: &mut [u8]) -> Result<usize> {
    let &[width, height, heightmap] = read::<u32>(header)? else {
        return Err(Error::Layout);
    };
    if heightmap > 1 {
        return Err(Error::Input);
    }
    let pixels = read::<[u8; 4]>(input)?;
    if width as usize * height as usize != pixels.len() || output.len() != 18 + input.len() {
        return Err(Error::Capacity);
    }
    let data = tga_pixels(output, width, height)?;
    let w = width as usize;
    let h = height as usize;
    let sample = |x: usize, y: usize| pixels[y * w + x][0] as f32;
    for (i, pixel) in data.iter_mut().enumerate() {
        if heightmap == 0 {
            let [r, g, b, a] = pixels[i];
            *pixel = [b, g, r, a];
        } else {
            let x = i % w;
            let y = i / w;
            let left = sample(if x == 0 { w - 1 } else { x - 1 }, y);
            let right = sample(if x + 1 == w { 0 } else { x + 1 }, y);
            let up = sample(x, if y == 0 { h - 1 } else { y - 1 });
            let down = sample(x, if y + 1 == h { 0 } else { y + 1 });
            let n = glam::Vec3::new(left - right, up - down, 510.0).normalize();
            let [r, g, b] = n.to_array().map(|v| (v * 127.5 + 128.0) as u8);
            *pixel = [b, g, r, 255];
        }
    }
    Ok(output.len())
}
