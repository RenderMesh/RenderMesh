use super::{
    node::{Node, Value},
    recover::recover,
};
use crate::formats::{binary::Reader, scene::Scene};
use crate::schema::{Error, Result};
use flate2::{Decompress, FlushDecompress, Status};
use std::borrow::Cow;

pub(super) fn read(input: &[u8], damaged: bool, scene: &mut Scene) -> Result<Node> {
    let data = if damaged {
        if input.contains(&0) {
            return Err(Error::Input);
        }
        Cow::Owned(
            input
                .iter()
                .map(|&b| if b == b' ' { 0 } else { b })
                .collect::<Vec<_>>(),
        )
    } else {
        Cow::Borrowed(input)
    };
    let mut r = Reader::new(&data);
    r.skip(23)?;
    let version = r.u32()?;
    if damaged && !(7000..8000).contains(&version) {
        return Err(Error::Input);
    }
    let mut reader = Parser {
        r,
        input,
        bytes: &data,
        damaged,
        width: if version >= 7500 { 8 } else { 4 },
        shift: 0,
        scene,
        geometry: Geometry::default(),
        work: 64 << 20,
        budget: 512 << 20,
    };
    let children = reader.nodes(input.len(), 0)?;
    if damaged {
        scene.report(
            0,
            "Reconstructed FBX records with NUL bytes replaced by spaces",
        )?;
    }
    Ok(Node {
        children,
        ..Node::default()
    })
}

#[derive(Default)]
struct Geometry {
    points: usize,
    texels: usize,
    corners: usize,
}

struct Parser<'a, 'b> {
    r: Reader<'a>,
    input: &'a [u8],
    bytes: &'a [u8],
    damaged: bool,
    width: usize,
    shift: usize,
    scene: &'b mut Scene,
    geometry: Geometry,
    work: usize,
    budget: usize,
}

fn inflate(source: &[u8], size: usize) -> Option<Vec<u8>> {
    let mut decoder = Decompress::new(true);
    let mut out = Vec::with_capacity(size + 1);
    let state = decoder
        .decompress_vec(source, &mut out, FlushDecompress::Finish)
        .ok()?;
    (state == Status::StreamEnd && out.len() == size && decoder.total_in() == source.len() as u64)
        .then_some(out)
}

impl Parser<'_, '_> {
    fn offset(&mut self) -> Result<usize> {
        if self.width == 4 {
            return Ok(self.r.u32()? as usize);
        }
        usize::try_from(u64::from_le_bytes(self.r.bytes()?)).map_err(|_| Error::Input)
    }

    fn matches(&self, start: usize, value: usize, width: usize) -> bool {
        self.input[start..start + width]
            .iter()
            .enumerate()
            .all(|(i, &b)| {
                let expected = (value >> (i * 8)) as u8;
                b == if expected == 0 { b' ' } else { expected }
            })
    }

    fn nodes(&mut self, end: usize, depth: usize) -> Result<Vec<Node>> {
        if depth >= 256 {
            return Err(Error::Input);
        }
        let mut nodes = Vec::new();
        let header = self.width * 3 + 1;
        while end.saturating_sub(self.r.offset) >= header {
            let start = self.r.offset;
            let until = self.offset()?;
            let count = self.offset()?;
            let size = self.offset()?;
            let length = self.r.byte()? as usize;
            if until == 0 && (!self.damaged || count == 0 && size == 0 && length == 0) {
                return Ok(nodes);
            }
            if count > self.r.remaining()
                || length == 0
                || !self.damaged && (count > size || until > end || until < self.r.offset)
            {
                return Err(Error::Input);
            }
            let name = String::from_utf8_lossy(self.r.slice(length)?).into_owned();
            if name == "Geometry" {
                self.geometry = Geometry::default();
            }
            let first = self.r.offset;
            let shift = self.shift;
            let mut values = Vec::with_capacity(count.min(16));
            let mut valid = true;
            for i in 0..count {
                if let Some(value) = self.property(&name, i + 1 == count)? {
                    values.push(value)
                } else {
                    valid = false
                }
            }
            let n = self.r.offset - first;
            if n != size
                && !(self.damaged
                    && self.matches(start + self.width * 2, n - (self.shift - shift), self.width))
            {
                return Err(Error::Input);
            }
            let children = if self.damaged {
                if self.matches(start, self.r.offset - self.shift, self.width) {
                    Vec::new()
                } else {
                    let children = self.nodes(end, depth + 1)?;
                    if !self.matches(start, self.r.offset - self.shift, self.width) {
                        return Err(Error::Input);
                    }
                    children
                }
            } else {
                let children = if self.r.offset < until {
                    self.nodes(until, depth + 1)?
                } else {
                    Vec::new()
                };
                if self.r.offset != until {
                    return Err(Error::Input);
                }
                children
            };
            if valid {
                nodes.push(Node {
                    name,
                    values,
                    children,
                });
            } else {
                self.scene
                    .report(1, &format!("Failed FBX {name} checksum at byte {start}"))?;
            }
        }
        if depth != 0 && self.damaged {
            return Err(Error::Input);
        }
        Ok(nodes)
    }

    fn boundary(&self, index: usize) -> bool {
        let header = self.width * 3 + 1;
        let bytes = &self.bytes[index..];
        if bytes.len() < header {
            return false;
        }
        if bytes[..header].iter().all(|&b| b == 0) {
            return true;
        }
        let length = bytes[header - 1] as usize;
        length != 0
            && bytes
                .get(header..header + length)
                .is_some_and(|name| name.iter().all(|&b| b.is_ascii_alphanumeric() || b == b'_'))
    }

    fn property(&mut self, name: &str, last: bool) -> Result<Option<Value>> {
        let tag = self.r.byte()?;
        Ok(Some(match tag {
            b'B' | b'C' => Value::Integer(i64::from(self.r.byte()? as i8)),
            b'Y' => Value::Integer(i64::from(self.r.u16()? as i16)),
            b'I' => Value::Integer(i64::from(self.r.u32()? as i32)),
            b'L' => Value::Integer(i64::from_le_bytes(self.r.bytes()?)),
            b'F' => Value::Number(f64::from(self.r.f32()?)),
            b'D' => Value::Number(f64::from_le_bytes(self.r.bytes()?)),
            b'S' | b'R' => {
                let n = self.r.u32()? as usize;
                let start = self.r.offset;
                self.r.skip(n)?;
                if self.damaged && last && tag == b'S' {
                    while matches!(self.input.get(self.r.offset), Some(32..=126))
                        && !self.boundary(self.r.offset)
                    {
                        self.shift += 1;
                        self.r.skip(1)?;
                    }
                }
                let bytes = &self.input[start..self.r.offset];
                if tag == b'R' {
                    Value::Bytes(bytes.to_vec())
                } else {
                    let s = String::from_utf8_lossy(bytes);
                    Value::Text(if self.damaged {
                        s.replace(" \x01", "\0\x01")
                    } else {
                        s.into_owned()
                    })
                }
            }
            b'f' | b'i' | b'l' | b'd' | b'b' | b'c' => return self.array(tag, name),
            _ => return Err(Error::Input),
        }))
    }

    fn restore(
        &mut self,
        name: &str,
        tag: u8,
        start: usize,
        expected: usize,
        count: usize,
    ) -> Result<Option<Vec<u8>>> {
        let source = &self.input[start..self.r.offset];
        if let Some(data) = inflate(source, expected) {
            return Ok(Some(data));
        }
        let mut block = self.bytes[start..self.r.offset].to_vec();
        if let Some(data) = inflate(&block, expected) {
            return Ok(Some(data));
        }
        let limit = match name {
            "PolygonVertexIndex" => self.geometry.points,
            "Edges" => self.geometry.corners,
            "UVIndex" => self.geometry.texels,
            _ => 0,
        };
        let options: &[usize] = match name {
            "PolygonVertexIndex" | "UVIndex" | "NormalsIndex" | "ColorIndex" => &[4, 3, 1],
            "Vertices" | "Normals" | "Tangents" | "Binormals" => &[3],
            "UV" => &[2],
            "Colors" | "Points" => &[4],
            _ => &[1],
        };
        for &width in options {
            let Some(work) = self
                .work
                .checked_sub(expected.max(block.len()).max(1 << 20))
            else {
                break;
            };
            self.work = work;
            if recover(
                source,
                &mut block,
                tag,
                count,
                width,
                limit,
                name == "Normals",
            )? && let Some(result) = inflate(&block, expected)
            {
                return Ok(Some(result));
            }
        }
        Ok(None)
    }

    fn array(&mut self, tag: u8, name: &str) -> Result<Option<Value>> {
        let mut count = self.r.u32()? as usize;
        let encoding = self.r.u32()?;
        let mut size = self.r.u32()? as usize;
        let stride = match tag {
            b'd' | b'l' => 8,
            b'i' | b'f' => 4,
            _ => 1,
        };
        let start = self.r.offset;
        if self.damaged && encoding == 0 && count * stride != size {
            if self.matches(start - 4, count * stride, 4) {
                size = count * stride
            } else if size.is_multiple_of(stride) && self.matches(start - 12, size / stride, 4) {
                count = size / stride
            } else {
                return Err(Error::Input);
            }
        }
        match name {
            "Vertices" => self.geometry.points = count / 3,
            "UV" => self.geometry.texels = count / 2,
            "PolygonVertexIndex" => self.geometry.corners = count,
            _ => {}
        }
        let expected = count.checked_mul(stride).ok_or(Error::Capacity)?;
        if expected > 256 << 20 {
            return Err(Error::Capacity);
        }
        self.budget = self.budget.checked_sub(expected).ok_or(Error::Capacity)?;
        let source = self.r.slice(size)?;
        let bytes = match encoding {
            0 if expected == size => Cow::Borrowed(source),
            1 if self.damaged => match self.restore(name, tag, start, expected, count)? {
                Some(v) => Cow::Owned(v),
                None => return Ok(None),
            },
            1 => Cow::Owned(inflate(source, expected).ok_or(Error::Input)?),
            _ => return Err(Error::Input),
        };
        Ok(Some(match tag {
            b'i' => Value::Indices(
                bytes
                    .as_chunks::<4>()
                    .0
                    .iter()
                    .copied()
                    .map(i32::from_le_bytes)
                    .collect(),
            ),
            b'l' => Value::Times(
                bytes
                    .as_chunks::<8>()
                    .0
                    .iter()
                    .copied()
                    .map(i64::from_le_bytes)
                    .collect(),
            ),
            b'f' => Value::Floats(
                bytes
                    .as_chunks::<4>()
                    .0
                    .iter()
                    .copied()
                    .map(f32::from_le_bytes)
                    .collect(),
            ),
            b'd' if matches!(name, "Points" | "KnotVector") => Value::Precise(
                bytes
                    .as_chunks::<8>()
                    .0
                    .iter()
                    .copied()
                    .map(f64::from_le_bytes)
                    .collect(),
            ),
            b'd' => Value::Floats(
                bytes
                    .as_chunks::<8>()
                    .0
                    .iter()
                    .map(|&v| f64::from_le_bytes(v) as f32)
                    .collect(),
            ),
            _ => Value::Bytes(bytes.into_owned()),
        }))
    }
}
