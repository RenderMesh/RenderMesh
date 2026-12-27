use crate::schema::{Error, Result};
use basisu_c_sys::{TranscodeTargetFormat, transcoder};
use image_webp::WebPDecoder;
use ktx2::{Format, Reader};
use std::io::Cursor;
use std::sync::Once;

pub mod blend;
mod jpeg;
mod netpbm;
pub mod palette;
mod raster;
pub mod staging;
mod tga;
pub use raster::{edges, layer};

const MAX_BYTES: usize = 256 << 20;
const ETC1S_RRR: u32 = 3;
const ETC1S_GGG: u32 = 4;
const UASTC_RRRG: u32 = 5;

enum Image<'a> {
    Png(u32, u32),
    Jpeg(Box<jpeg::Image<'a>>),
    Netpbm(netpbm::Raster<'a>),
    Tga(tga::Tga<'a>),
    WebP(WebPDecoder<Cursor<&'a [u8]>>),
    Ktx(Reader<&'a [u8]>),
}

impl<'a> Image<'a> {
    fn open(input: &'a [u8]) -> Result<Self> {
        if input.len() > MAX_BYTES {
            return Err(Error::Input);
        }
        if input.starts_with(jpeg::SIGNATURE) {
            return jpeg::Image::open(input).map(Self::Jpeg);
        }
        if input.starts_with(raster::SIGNATURE) {
            let mut decoder = png::Decoder::new(Cursor::new(input));
            let info = decoder.read_header_info().map_err(|_| Error::Input)?;
            return Ok(Self::Png(info.width, info.height));
        }
        if input.starts_with(b"RIFF") && input.get(8..12) == Some(b"WEBP") {
            let mut decoder = WebPDecoder::new(Cursor::new(input)).map_err(|_| Error::Input)?;
            decoder.set_memory_limit(MAX_BYTES);
            return Ok(Self::WebP(decoder));
        }
        if netpbm::matches(input) {
            return Ok(Self::Netpbm(netpbm::Raster::open(input)?));
        }
        if let Some(image) = tga::Tga::open(input) {
            return Ok(Self::Tga(image));
        }
        let reader = Reader::new(input).map_err(|_| Error::Input)?;
        let header = reader.header();
        if header.face_count != 1
            || header.pixel_depth != 0
            || header.layer_count != 0
            || reader
                .levels()
                .any(|mip| mip.uncompressed_byte_length > MAX_BYTES as u64)
        {
            return Err(Error::Unsupported);
        }
        Ok(Self::Ktx(reader))
    }

    fn dimensions(&self) -> Result<(u32, u32)> {
        let (width, height) = match self {
            Self::Png(width, height) => (*width, *height),
            Self::Jpeg(image) => image.dimensions,
            Self::Netpbm(image) => (image.width, image.height),
            Self::Tga(image) => (image.width, image.height),
            Self::WebP(decoder) => decoder.dimensions(),
            Self::Ktx(reader) => (reader.header().pixel_width, reader.header().pixel_height),
        };
        if width == 0 || height == 0 || u64::from(width) * u64::from(height) > MAX_BYTES as u64 / 4
        {
            return Err(Error::Input);
        }
        Ok((width, height))
    }

    fn rgba(self, input: &[u8], pixels: &mut [u8]) -> Result<()> {
        let (width, height) = self.dimensions()?;
        if pixels.len() != (width * height) as usize * 4 {
            return Err(Error::Capacity);
        }
        match self {
            Self::Png(..) => raster::rgba(input, width, height, pixels)?,
            Self::Jpeg(mut image) => image.rgba(pixels)?,
            Self::Netpbm(image) => image.decode(pixels)?,
            Self::Tga(image) => image.decode(pixels)?,
            Self::WebP(mut decoder) => {
                let size = decoder.output_buffer_size().ok_or(Error::Input)?;
                decoder
                    .read_image(pixels.get_mut(..size).ok_or(Error::Capacity)?)
                    .map_err(|_| Error::Input)?;
                if !decoder.has_alpha() {
                    for i in (0..(width * height) as usize).rev() {
                        pixels.copy_within(i * 3..i * 3 + 3, i * 4);
                        pixels[i * 4 + 3] = 255;
                    }
                }
            }
            Self::Ktx(reader) => match reader.header().format {
                Some(Format::R8G8B8A8_UNORM | Format::R8G8B8A8_SRGB)
                    if reader.header().supercompression_scheme.is_none() =>
                {
                    let first = reader.levels().next().ok_or(Error::Input)?.data;
                    if first.len() != pixels.len() {
                        return Err(Error::Input);
                    }
                    pixels.copy_from_slice(first);
                }
                None => transcode(input, width, height, pixels)?,
                _ => return Err(Error::Unsupported),
            },
        }
        Ok(())
    }
}

struct Transcoder(u64);

impl Drop for Transcoder {
    fn drop(&mut self) {
        unsafe { transcoder::bt_ktx2_close(self.0) }
    }
}

impl Transcoder {
    fn green_in_alpha(&self) -> bool {
        unsafe {
            let first = transcoder::bt_ktx2_get_dfd_channel_id0(self.0);
            (transcoder::bt_ktx2_is_etc1s(self.0).is_ok()
                && first == ETC1S_RRR
                && transcoder::bt_ktx2_get_dfd_channel_id1(self.0) == ETC1S_GGG)
                || (transcoder::bt_ktx2_is_uastc_ldr_4x4(self.0).is_ok() && first == UASTC_RRRG)
        }
    }
}

fn transcode(input: &[u8], width: u32, height: u32, pixels: &mut [u8]) -> Result<()> {
    static INIT: Once = Once::new();
    INIT.call_once(|| unsafe { transcoder::bt_init() });
    let id = unsafe { transcoder::bt_ktx2_open(input.as_ptr().addr() as u64, input.len() as u32) };
    if id == 0 {
        return Err(Error::Input);
    }
    let handle = Transcoder(id);
    let ok = unsafe {
        transcoder::bt_ktx2_get_width(handle.0) == width
            && transcoder::bt_ktx2_get_height(handle.0) == height
            && transcoder::bt_ktx2_start_transcoding(handle.0).is_ok()
            && transcoder::bt_ktx2_transcode_image_level(
                handle.0,
                0,
                0,
                0,
                pixels.as_mut_ptr().addr() as u64,
                width * height,
                TranscodeTargetFormat::RGBA32 as u32,
                0,
                0,
                0,
                -1,
                -1,
                0,
            )
            .is_ok()
    };
    if !ok {
        return Err(Error::Input);
    }
    if handle.green_in_alpha() {
        for pixel in pixels.as_chunks_mut::<4>().0 {
            pixel[1] = pixel[3];
            pixel[3] = 255;
        }
    }
    Ok(())
}

pub fn dimensions(input: &[u8], _: &[u8], _: &[u8], _: &mut [u8]) -> Result<usize> {
    if !input.starts_with(jpeg::SIGNATURE)
        && !input.starts_with(raster::SIGNATURE)
        && !input.starts_with(b"\xabKTX 20\xbb\r\n\x1a\n")
        && !(input.starts_with(b"RIFF") && input.get(8..12) == Some(b"WEBP"))
        && tga::Tga::open(input).is_none()
        && !netpbm::matches(input)
    {
        return Ok(0);
    }
    let (width, height) = Image::open(input)?.dimensions()?;
    Ok((height as usize) << 32 | width as usize)
}

pub fn decode(input: &[u8], _: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    Image::open(input)?.rgba(input, output)?;
    Ok(properties(output))
}

fn properties(output: &[u8]) -> usize {
    let mut union = 0u32;
    let mut opaque = 255u8;
    let mut partial = false;
    for &rgba in output.as_chunks::<4>().0 {
        union |= u32::from_le_bytes(rgba);
        opaque &= rgba[3];
        partial |= rgba[3].wrapping_sub(1) < 254;
    }
    usize::from(opaque == 255)
        | (usize::from(union & 0xff00 != 0) << 1)
        | (usize::from(union & 0xff0000 != 0) << 2)
        | (usize::from(partial) << 3)
}

pub fn inspect(input: &[u8], _: &[u8], _: &[u8], _: &mut [u8]) -> Result<usize> {
    if !input.len().is_multiple_of(4) {
        return Err(Error::Layout);
    }
    Ok(properties(input))
}

pub fn opaque(_: &[u8], _: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    if !output.len().is_multiple_of(4) {
        return Err(Error::Layout);
    }
    for pixel in output.as_chunks_mut::<4>().0 {
        pixel[3] = 255;
    }
    Ok(output.len())
}

pub fn channels(input: &[u8], _: &[u8], _: &[u8], _: &mut [u8]) -> Result<usize> {
    match Image::open(input)? {
        Image::Netpbm(image) => Ok(image.channels),
        Image::Tga(image) => Ok(image.channels()),
        Image::Jpeg(image) => Ok(image.channels),
        Image::Png(..) => {
            let mut decoder = png::Decoder::new(Cursor::new(input));
            decoder.set_ignore_text_chunk(true);
            decoder.set_ignore_iccp_chunk(true);
            let reader = decoder.read_info().map_err(|_| Error::Input)?;
            let info = reader.info();
            Ok(if info.color_type == png::ColorType::Indexed {
                if info.trns.is_some() { 4 } else { 3 }
            } else {
                info.color_type.samples()
            })
        }
        Image::WebP(decoder) => Ok(if decoder.has_alpha() { 4 } else { 3 }),
        Image::Ktx(_) => Ok(4),
    }
}
