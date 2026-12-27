use super::node::{Node, Value};
use crate::schema::{Error, Result};

pub(super) fn read(data: &[u8]) -> Result<Node> {
    let text = String::from_utf8_lossy(data);
    let mut parser = Parser {
        rest: text.trim_start_matches('\u{feff}'),
        packed: false,
    };
    let children = parser.nodes(0)?;
    if !parser.rest.is_empty() {
        return Err(Error::Input);
    }
    Ok(Node {
        children,
        ..Node::default()
    })
}

struct Parser<'a> {
    rest: &'a str,
    packed: bool,
}

impl<'a> Parser<'a> {
    fn space(&mut self) {
        loop {
            self.rest = self.rest.trim_ascii_start();
            if !self.rest.starts_with(';') {
                break;
            }
            self.rest = self.rest.split_once('\n').map_or("", |(_, s)| s);
        }
    }
    fn take(&mut self, c: char) -> bool {
        self.space();
        if let Some(t) = self.rest.strip_prefix(c) {
            self.rest = t;
            true
        } else {
            false
        }
    }
    fn expect(&mut self, c: char) -> Result<()> {
        self.take(c).then_some(()).ok_or(Error::Input)
    }
    fn word(&mut self) -> Result<&'a str> {
        self.space();
        if let Some(s) = self.rest.strip_prefix('"') {
            let (v, r) = s.split_once('"').ok_or(Error::Input)?;
            self.rest = r;
            return Ok(v);
        }
        let end = self
            .rest
            .as_bytes()
            .iter()
            .position(|c| c.is_ascii_whitespace() || b":,{};".contains(c))
            .unwrap_or(self.rest.len());
        if end == 0 {
            return Err(Error::Input);
        }
        let (v, r) = self.rest.split_at(end);
        self.rest = r;
        Ok(v)
    }

    fn array(&mut self, name: &str) -> Result<Value> {
        let count = self.word()?.parse::<usize>().map_err(|_| Error::Input)?;
        if count > self.rest.len() || count > 32 << 20 {
            return Err(Error::Capacity);
        }
        self.expect('{')?;
        if self.word()? != "a" {
            return Err(Error::Input);
        }
        self.expect(':')?;
        let packed = self.packed && name == "KeyAttrDataFloat";
        let tokens = (0..count).map(|i| {
            if i != 0 {
                self.expect(',')?;
            }
            self.word()
        });
        let data = match name {
            "KeyTime" => Value::Times(
                tokens
                    .map(|s| s?.parse().map_err(|_| Error::Input))
                    .collect::<Result<_>>()?,
            ),
            "Points" | "KnotVector" => Value::Precise(
                tokens
                    .map(|s| s?.parse().map_err(|_| Error::Input))
                    .collect::<Result<_>>()?,
            ),
            "Materials" | "Indexes" | "Edges" | "KeyAttrFlags" | "KeyAttrRefCount" => {
                Value::Indices(
                    tokens
                        .map(|s| s?.parse().map_err(|_| Error::Input))
                        .collect::<Result<_>>()?,
                )
            }
            _ if name.ends_with("Index") || name.ends_with("Indices") => Value::Indices(
                tokens
                    .map(|s| s?.parse().map_err(|_| Error::Input))
                    .collect::<Result<_>>()?,
            ),
            _ => Value::Floats(
                tokens
                    .map(|s| {
                        let s = s?;
                        if packed && let Ok(bits) = s.parse::<i32>() {
                            return Ok(f32::from_bits(bits as u32));
                        }
                        s.parse().map_err(|_| Error::Input)
                    })
                    .collect::<Result<_>>()?,
            ),
        };
        self.expect('}')?;
        Ok(data)
    }

    fn nodes(&mut self, depth: usize) -> Result<Vec<Node>> {
        if depth >= 256 {
            return Err(Error::Input);
        }
        let mut nodes = Vec::new();
        loop {
            self.space();
            if self.rest.is_empty() || self.rest.starts_with('}') {
                return Ok(nodes);
            }
            let name = self.word()?;
            self.expect(':')?;
            let mut node = Node {
                name: name.into(),
                ..Node::default()
            };
            if self.take('*') {
                node.values.push(self.array(name)?);
            } else if !self.rest.starts_with(['{', '}']) {
                if name == "Content" {
                    self.take(',');
                }
                loop {
                    self.space();
                    let quoted = self.rest.starts_with('"');
                    let raw = self.word()?;
                    let value = if !quoted && let Ok(i) = raw.parse() {
                        Value::Integer(i)
                    } else if !quoted && let Ok(n) = raw.parse() {
                        Value::Number(n)
                    } else {
                        Value::Text(raw.into())
                    };
                    node.values.push(value);
                    if !self.take(',') {
                        break;
                    }
                }
                if name == "FBXVersion" {
                    self.packed = node.id(0)? >= 7200
                }
            }
            if self.take('{') {
                node.children = self.nodes(depth + 1)?;
                self.expect('}')?;
            }
            nodes.push(node);
        }
    }
}
