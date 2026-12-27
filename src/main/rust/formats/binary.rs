use crate::schema::{Error, Result};

pub struct Reader<'a> {
    bytes: &'a [u8],
    pub offset: usize,
}

impl<'a> Reader<'a> {
    pub fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, offset: 0 }
    }

    pub fn position_in(&self, input: &[u8]) -> usize {
        self.bytes
            .as_ptr()
            .addr()
            .saturating_sub(input.as_ptr().addr())
            + self.offset
    }

    pub fn remaining(&self) -> usize {
        self.bytes.len() - self.offset
    }

    pub fn slice(&mut self, length: usize) -> Result<&'a [u8]> {
        let end = self.offset.checked_add(length).ok_or(Error::Input)?;
        let data = self.bytes.get(self.offset..end).ok_or(Error::Input)?;
        self.offset = end;
        Ok(data)
    }

    pub fn bytes<const N: usize>(&mut self) -> Result<[u8; N]> {
        Ok(self.slice(N)?.try_into().unwrap())
    }

    pub fn byte(&mut self) -> Result<u8> {
        Ok(self.bytes::<1>()?[0])
    }

    pub fn skip(&mut self, size: usize) -> Result<()> {
        self.slice(size).map(|_| ())
    }

    pub fn count(&mut self, stride: usize) -> Result<usize> {
        let n = self.u32()? as usize;
        if n > self.remaining() / stride || n > i32::MAX as usize {
            return Err(Error::Input);
        }
        Ok(n)
    }

    pub fn index(&mut self, width: u32) -> Result<u32> {
        match width {
            1 => Ok(u32::from(self.byte()?)),
            2 => Ok(u32::from(self.u16()?)),
            4 => self.u32(),
            _ => Err(Error::Input),
        }
    }

    pub fn signed(&mut self, width: u32) -> Result<i32> {
        match width {
            1 => Ok(i32::from(self.byte()? as i8)),
            2 => Ok(i32::from(self.u16()? as i16)),
            4 => Ok(self.u32()? as i32),
            _ => Err(Error::Input),
        }
    }

    pub fn float(&mut self) -> Result<f32> {
        let value = self.f32()?;
        if value.is_finite() {
            Ok(value)
        } else {
            Err(Error::Input)
        }
    }

    pub fn xyz(&mut self) -> Result<glam::Vec3> {
        Ok(glam::Vec3::new(self.float()?, self.float()?, self.float()?))
    }

    pub fn point(&mut self) -> Result<glam::Vec3> {
        let mut xyz = self.xyz()?;
        xyz.z = -xyz.z;
        Ok(xyz)
    }

    pub fn u16(&mut self) -> Result<u16> {
        Ok(u16::from_le_bytes(self.bytes()?))
    }

    pub fn u32(&mut self) -> Result<u32> {
        Ok(u32::from_le_bytes(self.bytes()?))
    }

    pub fn f32(&mut self) -> Result<f32> {
        Ok(f32::from_le_bytes(self.bytes()?))
    }

    pub fn terminated(&mut self) -> Result<&'a [u8]> {
        let length = self.bytes[self.offset..]
            .iter()
            .position(|&b| b == 0)
            .ok_or(Error::Input)?;
        Ok(&self.slice(length + 1)?[..length])
    }

    pub fn line(&mut self) -> Option<&'a [u8]> {
        let rest = &self.bytes[self.offset..];
        if rest.is_empty() {
            return None;
        }
        let end = rest
            .iter()
            .position(|&v| v == b'\n' || v == b'\r')
            .unwrap_or(rest.len());
        self.offset +=
            end + usize::from(end < rest.len()) + usize::from(rest[end..].starts_with(b"\r\n"));
        Some(&rest[..end])
    }
}
