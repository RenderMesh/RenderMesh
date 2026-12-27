use crate::schema::{Error, Result};
use glam::Vec3;
use std::borrow::Cow;
use std::str::SplitAsciiWhitespace;

pub fn source(data: &[u8]) -> Result<Cow<'_, str>> {
    let data = data.strip_prefix(b"\xef\xbb\xbf").unwrap_or(data);
    if data.starts_with(b"\xff\xfe\0\0") || data.starts_with(b"\0\0\xfe\xff") {
        let (units, tail) = data[4..].as_chunks::<4>();
        if !tail.is_empty() {
            return Err(Error::Input);
        }
        let decode = if data[0] == 0 {
            u32::from_be_bytes
        } else {
            u32::from_le_bytes
        };
        let chars = units
            .iter()
            .map(|&v| char::from_u32(decode(v)).ok_or(Error::Input));
        return chars.collect::<Result<String>>().map(Cow::Owned);
    }
    if data.starts_with(b"\xff\xfe") || data.starts_with(b"\xfe\xff") {
        let (units, tail) = data[2..].as_chunks::<2>();
        if !tail.is_empty() {
            return Err(Error::Input);
        }
        let decode = if data[0] == 0xfe {
            u16::from_be_bytes
        } else {
            u16::from_le_bytes
        };
        let chars = char::decode_utf16(units.iter().map(|&v| decode(v)));
        return chars
            .collect::<std::result::Result<String, _>>()
            .map(Cow::Owned)
            .map_err(|_| Error::Input);
    }
    Ok(String::from_utf8_lossy(data))
}

pub struct Lines<'a, 'b> {
    source: &'a str,
    cursor: usize,
    offset: &'b mut usize,
}

impl<'a, 'b> Lines<'a, 'b> {
    pub fn new(source: &'a str, offset: &'b mut usize) -> Self {
        Self {
            source,
            cursor: 0,
            offset,
        }
    }

    pub fn next(&mut self) -> Option<&'a str> {
        while self.cursor < self.source.len() {
            let start = self.cursor;
            let text = &self.source[start..];
            let end = text.find(['\n', '\r']).unwrap_or(text.len());
            self.cursor = start + end + 1;
            let line = text[..end]
                .split('#')
                .next()?
                .trim_matches(|c: char| c <= ' ');
            if !line.is_empty() {
                *self.offset = start;
                return Some(line);
            }
        }
        None
    }

    pub fn expect(&mut self, word: &str) -> Result<&'a str> {
        let (key, rest) = command(self.next().ok_or(Error::Input)?);
        if !word.eq_ignore_ascii_case(key) {
            return Err(Error::Input);
        }
        Ok(rest)
    }
}

pub fn command(line: &str) -> (&str, &str) {
    line.split_once(|c: char| c <= ' ')
        .map_or((line, ""), |(key, rest)| (key, rest.trim_start()))
}

pub fn number<T: std::str::FromStr>(value: &str) -> Result<T> {
    value.parse().map_err(|_| Error::Input)
}

pub fn take<'a>(words: &mut SplitAsciiWhitespace<'a>) -> Result<&'a str> {
    words.next().ok_or(Error::Input)
}

pub fn decimal(word: &str, scene: &mut crate::formats::scene::Scene) -> Result<f32> {
    if let Ok(value) = word.parse() {
        return Ok(value);
    }
    let marker = word.find(['e', 'E']).ok_or(Error::Input)?;
    if marker < 2
        || marker + 1 >= word.len()
        || !matches!(word.as_bytes()[marker - 1], b'+' | b'-')
        || !word[marker + 1..].bytes().all(|c| c.is_ascii_digit())
    {
        return Err(Error::Input);
    }
    let mut fixed = word.as_bytes().to_vec();
    fixed.swap(marker, marker - 1);
    let value = number(std::str::from_utf8(&fixed).map_err(|_| Error::Input)?)?;
    scene.report(0, "Moved misplaced exponent sign after E")?;
    Ok(value)
}

pub fn vector(tokens: &mut SplitAsciiWhitespace<'_>) -> Result<Vec3> {
    let mut read = || {
        tokens
            .next()
            .ok_or(Error::Input)?
            .parse()
            .map_err(|_| Error::Input)
    };
    Ok(Vec3::new(read()?, read()?, read()?))
}
