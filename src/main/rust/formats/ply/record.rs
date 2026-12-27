use crate::formats::binary::Reader;
use crate::formats::text::{number, take};
use crate::schema::{Error, Result};
use std::str::SplitAsciiWhitespace;

#[derive(Clone, Copy, PartialEq)]
pub enum Encoding {
    Ascii,
    Little,
    Big,
}

#[derive(Clone, Copy)]
pub enum Scalar {
    I8,
    U8,
    I16,
    U16,
    I32,
    U32,
    F32,
    F64,
}

impl Scalar {
    pub fn parse(name: &str) -> Result<Self> {
        Ok(match name {
            "char" | "int8" => Self::I8,
            "uchar" | "uint8" => Self::U8,
            "short" | "int16" => Self::I16,
            "ushort" | "uint16" => Self::U16,
            "int" | "int32" => Self::I32,
            "uint" | "uint32" => Self::U32,
            "float" | "float32" => Self::F32,
            "double" | "float64" => Self::F64,
            _ => return Err(Error::Input),
        })
    }
    pub fn scale(self) -> f32 {
        match self {
            Self::I8 => 127.0,
            Self::U8 => 255.0,
            Self::I16 => 32767.0,
            Self::U16 => 65535.0,
            _ => 1.0,
        }
    }
    pub fn width(self) -> usize {
        match self {
            Self::I8 | Self::U8 => 1,
            Self::I16 | Self::U16 => 2,
            Self::F64 => 8,
            _ => 4,
        }
    }
}

pub struct Record<'a, 'b> {
    pub source: &'b mut Reader<'a>,
    pub format: Encoding,
    pub words: SplitAsciiWhitespace<'a>,
    pub line_bytes: usize,
}

impl Record<'_, '_> {
    pub fn scalar(&mut self, ty: Scalar) -> Result<f64> {
        if self.format == Encoding::Ascii {
            return number(take(&mut self.words)?);
        }
        macro_rules! scalar {
            ($t:ty) => {{
                let bytes = self.source.bytes()?;
                f64::from(if self.format == Encoding::Big {
                    <$t>::from_be_bytes(bytes)
                } else {
                    <$t>::from_le_bytes(bytes)
                })
            }};
        }
        Ok(match ty {
            Scalar::I8 => scalar!(i8),
            Scalar::U8 => scalar!(u8),
            Scalar::I16 => scalar!(i16),
            Scalar::U16 => scalar!(u16),
            Scalar::I32 => scalar!(i32),
            Scalar::U32 => scalar!(u32),
            Scalar::F32 => scalar!(f32),
            Scalar::F64 => scalar!(f64),
        })
    }
    pub fn index(&mut self, ty: Scalar) -> Result<u32> {
        if self.format == Encoding::Ascii && !matches!(ty, Scalar::F32 | Scalar::F64) {
            return number(take(&mut self.words)?);
        }
        let v = self.scalar(ty)?;
        if v < 0.0 || v > i32::MAX as f64 || v.fract() != 0.0 {
            return Err(Error::Input);
        }
        Ok(v as u32)
    }
}
