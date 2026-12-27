use super::Image;
use crate::schema::{Error, Result};
use png::{BitDepth, ColorType, Compression, Encoder};
use std::collections::HashMap;
use std::io::Cursor;

fn pixels(data: &[u8], expected: Option<(u32, u32)>) -> Result<((u32, u32), Vec<u8>)> {
    let image = Image::open(data)?;
    let size = image.dimensions()?;
    if expected.is_some_and(|other| other != size) {
        return Err(Error::Input);
    }
    let mut colors = vec![0; size.0 as usize * size.1 as usize * 4];
    image.rgba(data, &mut colors)?;
    Ok((size, colors))
}

pub fn apply(input: &[u8], key: &[u8], palette: &[u8], output: &mut [u8]) -> Result<usize> {
    let colors = {
        let (size, source) = pixels(key, None)?;
        let (_, target) = pixels(palette, Some(size))?;
        let mut colors = HashMap::new();
        for (&[r, g, b, a], &replacement) in source
            .as_chunks::<4>()
            .0
            .iter()
            .zip(target.as_chunks::<4>().0)
        {
            if a != 0 {
                colors.insert([r, g, b], replacement);
            }
        }
        colors
    };
    let ((width, height), mut rgba) = pixels(input, None)?;
    for pixel in rgba.as_chunks_mut::<4>().0 {
        let [r, g, b, alpha] = *pixel;
        if alpha == 0 {
            *pixel = [0; 4];
        } else if let Some(&[red, green, blue, opacity]) = colors.get(&[r, g, b]) {
            let opacity = (alpha as u16 * opacity as u16 / 255) as u8;
            *pixel = [red, green, blue, opacity];
        }
    }
    let mut buffer = Cursor::new(output);
    let mut encoder = Encoder::new(&mut buffer, width, height);
    encoder.set_color(ColorType::Rgba);
    encoder.set_depth(BitDepth::Eight);
    encoder.set_compression(Compression::NoCompression);
    let mut writer = encoder.write_header().map_err(|_| Error::Capacity)?;
    writer
        .write_image_data(&rgba)
        .map_err(|_| Error::Capacity)?;
    writer.finish().map_err(|_| Error::Capacity)?;
    Ok(buffer.position() as usize)
}
