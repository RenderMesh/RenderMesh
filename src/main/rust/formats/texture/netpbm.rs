use crate::schema::{Error, Result};

pub struct Raster<'a> {
    pub width: u32,
    pub height: u32,
    pub channels: usize,
    max: u32,
    ascii: bool,
    samples: &'a [u8],
}

pub fn matches(input: &[u8]) -> bool {
    matches!(input, [b'P', b'2' | b'3' | b'5' | b'6', ws, ..] if ws.is_ascii_whitespace())
}

fn number(bytes: &mut &[u8]) -> Result<u32> {
    loop {
        *bytes = bytes.trim_ascii_start();
        if bytes.first() != Some(&b'#') {
            break;
        }
        let end = bytes
            .iter()
            .position(|&v| v == b'\n' || v == b'\r')
            .ok_or(Error::Input)?;
        *bytes = &bytes[end..];
    }
    let length = bytes.iter().take_while(|x| x.is_ascii_digit()).count();
    if length == 0 {
        return Err(Error::Input);
    }
    let (number, tail) = bytes.split_at(length);
    *bytes = tail;
    number.iter().try_fold(0u32, |n, &x| {
        n.checked_mul(10)
            .and_then(|n| n.checked_add((x - b'0') as u32))
            .ok_or(Error::Input)
    })
}

impl<'a> Raster<'a> {
    pub fn open(input: &'a [u8]) -> Result<Self> {
        let mut samples = &input[2..];
        let width = number(&mut samples)?;
        let height = number(&mut samples)?;
        let max = number(&mut samples)?;
        let channels = if matches!(input[1], b'3' | b'6') {
            3
        } else {
            1
        };
        let ascii = input[1] <= b'3';
        if !(1..=65535).contains(&max) || !samples.first().is_some_and(u8::is_ascii_whitespace) {
            return Err(Error::Input);
        }
        samples = &samples[1..];
        Ok(Self {
            width,
            height,
            max,
            channels,
            ascii,
            samples,
        })
    }

    pub fn decode(mut self, pixels: &mut [u8]) -> Result<()> {
        for pixel in pixels.as_chunks_mut::<4>().0 {
            for channel in &mut pixel[..self.channels] {
                let value = if self.ascii {
                    number(&mut self.samples)?
                } else if self.max <= 255 {
                    *self.samples.split_off_first().ok_or(Error::Input)? as u32
                } else {
                    let (word, tail) = self.samples.split_first_chunk().ok_or(Error::Input)?;
                    self.samples = tail;
                    u16::from_be_bytes(*word) as u32
                };
                if value > self.max {
                    return Err(Error::Input);
                }
                *channel = ((value * 255 + self.max / 2) / self.max) as u8;
            }
            if self.channels == 1 {
                pixel[1] = pixel[0];
                pixel[2] = pixel[0];
            }
            pixel[3] = 255;
        }
        Ok(())
    }
}
