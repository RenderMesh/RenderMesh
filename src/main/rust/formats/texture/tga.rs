use crate::schema::{Error, Result, write};

pub(super) struct Tga<'a> {
    pub width: u32,
    pub height: u32,
    data: &'a [u8],
    palette: &'a [u8],
    first: usize,
    entry: usize,
    bytes: usize,
    flags: u8,
    rle: bool,
}

impl<'a> Tga<'a> {
    pub fn channels(&self) -> usize {
        if self.entry == 0 {
            self.bytes
        } else {
            self.entry
        }
    }

    pub fn open(input: &'a [u8]) -> Option<Self> {
        let header = input.first_chunk::<18>()?;
        let kind = header[2];
        let bits = header[16];
        let indexed = header[1] == 1;
        let entry = header[7];
        let valid = match kind {
            1 | 9 => indexed && matches!(entry, 24 | 32) && matches!(bits, 8 | 16),
            2 | 10 => header[1] == 0 && matches!(bits, 24 | 32),
            3 | 11 => header[1] == 0 && matches!(bits, 8 | 16),
            _ => false,
        };
        if !valid || header[17] & 0xc0 != 0 {
            return None;
        }
        let word = |i: usize| u16::from_le_bytes([header[i], header[i + 1]]) as usize;
        let width = word(12) as u32;
        let height = word(14) as u32;
        if width == 0 || height == 0 || indexed && word(5) == 0 {
            return None;
        }
        let entry = if indexed { (entry / 8) as usize } else { 0 };
        let data = input.get(18 + header[0] as usize..)?;
        let (palette, data) = data.split_at_checked(entry * word(5))?;
        Some(Self {
            width,
            height,
            data,
            palette,
            first: word(3),
            entry,
            bytes: (bits / 8) as usize,
            flags: header[17],
            rle: kind >= 9,
        })
    }

    fn color(&self, value: &[u8]) -> Result<[u8; 4]> {
        let channels = if self.entry == 0 {
            value
        } else {
            let index = u16::from_le_bytes([value[0], value.get(1).copied().unwrap_or(0)]) as usize;
            let offset = index.checked_sub(self.first).ok_or(Error::Input)? * self.entry;
            self.palette
                .get(offset..offset + self.entry)
                .ok_or(Error::Input)?
        };
        Ok(match *channels {
            [x] => [x, x, x, 255],
            [x, a] => [x, x, x, a],
            [b, g, r] => [r, g, b, 255],
            [b, g, r, a] => [r, g, b, a],
            _ => return Err(Error::Input),
        })
    }

    pub fn decode(mut self, output: &mut [u8]) -> Result<()> {
        let pixels = write::<[u8; 4]>(output)?;
        let width = self.width as usize;
        if !self.rle && self.entry == 0 && self.bytes >= 3 {
            let stride = width * self.bytes;
            let data = self
                .data
                .get(..pixels.len() * self.bytes)
                .ok_or(Error::Input)?;
            for (row, source) in data.chunks_exact(stride).enumerate() {
                let y = if self.flags & 0x20 == 0 {
                    self.height as usize - 1 - row
                } else {
                    row
                };
                let target = &mut pixels[y * width..(y + 1) * width];
                if self.bytes == 4 {
                    for (pixel, &[b, g, r, a]) in target.iter_mut().zip(source.as_chunks::<4>().0) {
                        *pixel = [r, g, b, a];
                    }
                } else {
                    for (pixel, &[b, g, r]) in target.iter_mut().zip(source.as_chunks::<3>().0) {
                        *pixel = [r, g, b, 255];
                    }
                }
                if self.flags & 0x10 != 0 {
                    target.reverse();
                }
            }
            return Ok(());
        }
        let mut rest = &mut pixels[..];
        while !rest.is_empty() {
            let (count, repeat) = if self.rle {
                let (&control, data) = self.data.split_first().ok_or(Error::Input)?;
                self.data = data;
                (1 + usize::from(control & 0x7f), control & 0x80 != 0)
            } else {
                (rest.len(), false)
            };
            let (packet, tail) = rest.split_at_mut_checked(count).ok_or(Error::Input)?;
            let size = if repeat {
                self.bytes
            } else {
                self.bytes * count
            };
            let (data, next) = self.data.split_at_checked(size).ok_or(Error::Input)?;
            if repeat {
                packet.fill(self.color(data)?);
            } else {
                for (pixel, value) in packet.iter_mut().zip(data.chunks_exact(self.bytes)) {
                    *pixel = self.color(value)?;
                }
            }
            rest = tail;
            self.data = next;
        }
        if self.flags & 0x20 == 0 {
            let half = self.height as usize / 2 * width;
            let (top, rest) = pixels.split_at_mut(half);
            let bottom = &mut rest[(self.height as usize % 2) * width..];
            for (a, b) in top
                .chunks_exact_mut(width)
                .zip(bottom.rchunks_exact_mut(width))
            {
                a.swap_with_slice(b);
            }
        }
        if self.flags & 0x10 != 0 {
            for row in pixels.chunks_exact_mut(width) {
                row.reverse();
            }
        }
        Ok(())
    }
}
