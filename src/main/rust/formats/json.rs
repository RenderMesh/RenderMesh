use crate::schema::{Error, Result};
pub use sonic_rs::{JsonContainerTrait, JsonValueTrait, Value};

pub fn parse(bytes: &[u8]) -> Result<Value> {
    let data = bytes.strip_prefix(b"\xef\xbb\xbf").unwrap_or(bytes);
    let converted;
    let input = if data.starts_with(b"\xff\xfe")
        || data.starts_with(b"\xfe\xff")
        || data.starts_with(b"\0\0\xfe\xff")
    {
        converted = crate::formats::text::source(data)?;
        converted.as_bytes()
    } else {
        data
    };
    let mut parser = sonic_rs::Deserializer::from_slice(input).use_rawnumber();
    let root = parser.deserialize().map_err(|_| Error::Input)?;
    parser.end().map_err(|_| Error::Input)?;
    Ok(root)
}

pub fn relaxed(bytes: &[u8]) -> Result<Value> {
    if let Ok(root) = parse(bytes) {
        return Ok(root);
    }
    let text = crate::formats::text::source(bytes)?;
    let mut buf = text.as_bytes().to_vec();
    let mut last = None;
    let mut pos = 0;
    while pos < buf.len() {
        match buf[pos] {
            b'"' => {
                pos += 1;
                while pos < buf.len() && buf[pos] != b'"' {
                    pos += if buf[pos] == b'\\' { 2 } else { 1 };
                }
                if pos >= buf.len() {
                    return Err(Error::Input);
                }
            }
            b'/' if buf.get(pos + 1) == Some(&b'/') => {
                while pos < buf.len() && !matches!(buf[pos], b'\n' | b'\r') {
                    buf[pos] = b' ';
                    pos += 1;
                }
                continue;
            }
            b'/' if buf.get(pos + 1) == Some(&b'*') => {
                let start = pos;
                pos += 2;
                while pos + 1 < buf.len() && &buf[pos..pos + 2] != b"*/" {
                    pos += 1;
                }
                if pos + 1 >= buf.len() {
                    return Err(Error::Input);
                }
                pos += 2;
                buf[start..pos].fill(b' ');
                continue;
            }
            b']' | b'}' => {
                if let Some(i) = last
                    && buf[i] == b','
                {
                    buf[i] = b' ';
                }
            }
            _ => (),
        }
        if !buf[pos].is_ascii_whitespace() {
            last = Some(pos);
        }
        pos += 1;
    }
    parse(&buf)
}

pub trait Json {
    fn required(&self, key: &str) -> Result<&Value>;
    fn values(&self) -> Result<&[Value]>;
    fn list(&self, key: &str) -> Result<&[Value]>;
    fn entry(&self, key: &str, index: usize) -> Result<&Value>;
    fn unsigned(&self) -> Result<u32>;
    fn id(&self, key: &str) -> Result<usize>;
    fn index_of(&self, key: &str) -> Result<Option<usize>>;
    fn uint(&self, key: &str, default: u32) -> Result<u32>;
    fn number(&self) -> Result<f32>;
    fn float(&self, key: &str, default: f32) -> Result<f32>;
    fn vector<const N: usize>(&self) -> Result<[f32; N]>;
    fn vec_or<const N: usize>(&self, key: &str, default: [f32; N]) -> Result<[f32; N]>;
    fn text(&self, key: &str) -> Option<&str>;
    fn extension(&self, key: &str) -> Option<&Value>;
}

impl Json for Value {
    fn required(&self, key: &str) -> Result<&Value> {
        self.get(key).ok_or(Error::Input)
    }
    fn values(&self) -> Result<&[Value]> {
        self.as_array().map(|a| a.as_slice()).ok_or(Error::Input)
    }
    fn list(&self, key: &str) -> Result<&[Value]> {
        self.get(key).map_or(Ok(&[]), Json::values)
    }
    fn entry(&self, key: &str, index: usize) -> Result<&Value> {
        self.required(key)?.get(index).ok_or(Error::Input)
    }
    fn unsigned(&self) -> Result<u32> {
        self.as_raw_number()
            .and_then(|n| n.as_str().parse().ok())
            .ok_or(Error::Input)
    }
    fn id(&self, key: &str) -> Result<usize> {
        Ok(self.required(key)?.unsigned()? as usize)
    }
    fn index_of(&self, key: &str) -> Result<Option<usize>> {
        self.get(key)
            .map(|v| v.unsigned().map(|n| n as usize))
            .transpose()
    }
    fn uint(&self, key: &str, default: u32) -> Result<u32> {
        self.get(key).map_or(Ok(default), Json::unsigned)
    }
    fn number(&self) -> Result<f32> {
        self.as_raw_number()
            .and_then(|n| n.as_str().parse::<f32>().ok())
            .filter(|v| v.is_finite())
            .ok_or(Error::Input)
    }
    fn float(&self, key: &str, default: f32) -> Result<f32> {
        self.get(key).map_or(Ok(default), Json::number)
    }
    fn vector<const N: usize>(&self) -> Result<[f32; N]> {
        let mut result = [0.0; N];
        let values = self.values()?;
        if values.len() != N {
            return Err(Error::Input);
        }
        for (dst, v) in result.iter_mut().zip(values) {
            *dst = v.number()?;
        }
        Ok(result)
    }
    fn vec_or<const N: usize>(&self, key: &str, default: [f32; N]) -> Result<[f32; N]> {
        self.get(key).map_or(Ok(default), Json::vector)
    }
    fn text(&self, key: &str) -> Option<&str> {
        self.get(key)?.as_str()
    }
    fn extension(&self, key: &str) -> Option<&Value> {
        self.get("extensions")?.get(key)
    }
}

pub fn data_url(uri: &str) -> Result<Vec<u8>> {
    let (head, data) = uri.split_once(',').ok_or(Error::Input)?;
    if !head
        .rsplit_once(';')
        .is_some_and(|(_, mode)| mode.eq_ignore_ascii_case("base64"))
        || data.len() < 2
    {
        return Err(Error::Input);
    }
    let bytes = data.as_bytes();
    let codec = if bytes.len().is_multiple_of(4) {
        base64_simd::STANDARD
    } else {
        base64_simd::STANDARD_NO_PAD
    };
    codec.decode_to_vec(bytes).map_err(|_| Error::Input)
}
