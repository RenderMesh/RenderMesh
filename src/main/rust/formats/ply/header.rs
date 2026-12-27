use super::record::{Encoding, Scalar};
use crate::formats::binary::Reader;
use crate::formats::text::{command, number, take};
use crate::schema::{Error, Result};

#[derive(Clone, Copy, PartialEq)]
pub enum Field {
    Position(usize),
    Normal(usize),
    U,
    V,
    Color(usize),
    Texture,
    Radius,
    Start,
    End,
    Indices,
    Coordinates,
    Other,
}

impl Field {
    fn parse(name: &str) -> Self {
        match name {
            "x" => Self::Position(0),
            "y" => Self::Position(1),
            "z" => Self::Position(2),
            "nx" => Self::Normal(0),
            "ny" => Self::Normal(1),
            "nz" => Self::Normal(2),
            "s" | "u" | "texture_u" => Self::U,
            "t" | "v" | "texture_v" => Self::V,
            "red" | "diffuse_red" | "r" => Self::Color(0),
            "green" | "diffuse_green" | "g" => Self::Color(1),
            "blue" | "diffuse_blue" | "b" => Self::Color(2),
            "alpha" | "a" => Self::Color(3),
            "texnumber" => Self::Texture,
            "psz" => Self::Radius,
            "vertex1" => Self::Start,
            "vertex2" => Self::End,
            "vertex_indices" | "vertex_index" => Self::Indices,
            "texcoord" | "texcoords" => Self::Coordinates,
            _ => Self::Other,
        }
    }
}

pub struct Column {
    pub field: Field,
    pub scalar: Scalar,
    pub count: Option<Scalar>,
    pub singular: bool,
}

#[derive(Clone, Copy, PartialEq)]
pub enum Kind {
    Vertex,
    Face,
    Edge,
    Grid,
    Other,
}

pub struct Element {
    pub kind: Kind,
    pub records: usize,
    pub columns: Vec<Column>,
}

impl Element {
    pub fn has(&self, field: Field) -> bool {
        self.columns.iter().any(|p| p.field == field)
    }
}

pub struct Header {
    pub elements: Vec<Element>,
    pub textures: Vec<String>,
    pub format: Encoding,
    pub rows: usize,
    pub columns: usize,
    pub grid: usize,
    pub corners: bool,
}

impl Header {
    pub fn parse(source: &mut Reader<'_>, offset: &mut usize) -> Result<Self> {
        let mut elements: Vec<Element> = Vec::new();
        let mut textures = Vec::new();
        let mut rows: usize = 0;
        let mut columns: usize = 0;
        let mut format = None;
        let limit = source.remaining();
        let mut magic = false;
        loop {
            *offset = source.offset;
            let bytes = source.line().ok_or(Error::Input)?;
            let line = String::from_utf8_lossy(bytes);
            let (key, value) = command(line.trim().trim_start_matches('\u{feff}'));
            if key.is_empty() || key.starts_with('#') {
                continue;
            }
            if !magic {
                if key != "ply" {
                    return Err(Error::Input);
                }
                magic = true;
                continue;
            }
            let mut fields = value.split_ascii_whitespace();
            match key {
                "format" => {
                    format = Some(match take(&mut fields)? {
                        "ascii" => Encoding::Ascii,
                        "binary_little_endian" => Encoding::Little,
                        "binary_big_endian" => Encoding::Big,
                        _ => return Err(Error::Input),
                    });
                    if fields.next() != Some("1.0") {
                        return Err(Error::Input);
                    }
                }
                "obj_info" => match fields.next() {
                    Some("num_rows") => rows = number(take(&mut fields)?)?,
                    Some("num_cols") => columns = number(take(&mut fields)?)?,
                    _ => (),
                },
                "comment" => {
                    let (token, path) = command(value);
                    if token.eq_ignore_ascii_case("TextureFile") {
                        let path = path.split('#').next().unwrap_or_default().trim_end();
                        let path = path
                            .strip_prefix('"')
                            .and_then(|v| v.strip_suffix('"'))
                            .unwrap_or(path);
                        textures.push(path.to_string());
                    }
                }
                "element" => {
                    let kind = match take(&mut fields)? {
                        "vertex" => Kind::Vertex,
                        "face" => Kind::Face,
                        "edge" => Kind::Edge,
                        "range_grid" => Kind::Grid,
                        _ => Kind::Other,
                    };
                    let records = number(take(&mut fields)?)?;
                    if records > limit {
                        return Err(Error::Input);
                    }
                    elements.push(Element {
                        kind,
                        records,
                        columns: Vec::new(),
                    });
                }
                "property" => {
                    let first = take(&mut fields)?;
                    let count = if first == "list" {
                        Some(Scalar::parse(take(&mut fields)?)?)
                    } else {
                        None
                    };
                    let scalar = Scalar::parse(if count.is_some() {
                        take(&mut fields)?
                    } else {
                        first
                    })?;
                    let name = take(&mut fields)?;
                    let field = Field::parse(name);
                    elements
                        .last_mut()
                        .ok_or(Error::Input)?
                        .columns
                        .push(Column {
                            field,
                            scalar,
                            count,
                            singular: name == "vertex_index",
                        });
                }
                "end_header" => break,
                _ => (),
            }
        }
        let grid = elements
            .iter()
            .find(|e| e.kind == Kind::Grid)
            .map_or(0, |e| e.records);
        if grid != 0 && rows.checked_mul(columns) != Some(grid)
            || rows > i32::MAX as usize
            || columns > i32::MAX as usize
        {
            return Err(Error::Input);
        }
        let corners = elements.iter().any(|e| {
            e.kind == Kind::Face
                && e.records > 0
                && e.columns
                    .iter()
                    .any(|p| matches!(p.field, Field::Color(_) | Field::Coordinates))
        });
        Ok(Self {
            elements,
            textures,
            format: format.ok_or(Error::Input)?,
            rows,
            columns,
            grid,
            corners,
        })
    }
}
