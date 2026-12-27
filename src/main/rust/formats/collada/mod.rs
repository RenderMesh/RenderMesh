mod attributes;
mod primitive;
pub mod skin;
mod topology;

use crate::formats::text::number;
use crate::schema::{Error, Result, write};
use bytemuck::Pod;
pub use primitive::assemble;
use std::str::FromStr;

fn words(text: &str) -> impl Iterator<Item = &str> {
    text.split([' ', '\t', '\n', '\r', ',', '\u{1}'])
        .filter(|s| !s.is_empty())
}

fn decode<T: FromStr + Pod>(data: &[u8], output: &mut [u8]) -> Result<usize> {
    let text = std::str::from_utf8(data).map_err(|_| Error::Input)?;
    let target = write::<T>(output)?;
    let mut count = 0;
    for word in words(text) {
        if let Some(slot) = target.get_mut(count) {
            *slot = number(word)?;
        }
        count += 1;
    }
    Ok(count)
}

pub fn floats(data: &[u8], _: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    decode::<f32>(data, output)
}

pub fn integers(data: &[u8], _: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    decode::<i32>(data, output)
}
