mod corners;
mod header;
mod materials;
mod record;

use crate::formats::binary::Reader;
use crate::formats::scene::{Scene, Topology};
use crate::formats::vertices::{color, snorm};
use crate::schema::{Error, Result, Vertex};
use corners::Corners;
use glam::Vec3;
use header::{Element, Field, Header, Kind};
use materials::Materials;
use record::{Encoding, Record};

#[derive(Default)]
struct Lists {
    polygon: Vec<u32>,
    coordinates: Vec<f32>,
}

struct Entry {
    position: [f32; 3],
    normal: [f32; 3],
    uv: [f32; 2],
    color: [f32; 4],
    texture: i32,
    edge: [u32; 2],
    radius: f32,
}

impl Entry {
    fn read(
        element: &Element,
        data: &mut Record<'_, '_>,
        lists: &mut Lists,
        scene: &mut Scene,
        count: usize,
        row: usize,
    ) -> Result<Self> {
        lists.polygon.clear();
        lists.coordinates.clear();
        let mut value = Self {
            position: [0.0; 3],
            normal: [0.0; 3],
            uv: [0.0; 2],
            color: [1.0; 4],
            texture: 0,
            edge: [u32::MAX; 2],
            radius: 0.0,
        };
        for (i, column) in element.columns.iter().enumerate() {
            let field = column.field;
            let ty = column.scalar;
            if let Some(length) = column.count {
                if element.kind == Kind::Vertex
                    && i + 1 == element.columns.len()
                    && field == Field::Indices
                    && data.format == Encoding::Ascii
                    && data.words.clone().next().is_none()
                {
                    let key = if column.singular {
                        "vertex_index"
                    } else {
                        "vertex_indices"
                    };
                    scene.report(0, &format!("Ignored absent PLY vertex list {key}"))?;
                    continue;
                }
                let n = data.index(length)? as usize;
                if data.format == Encoding::Ascii {
                    if n > data.line_bytes {
                        return Err(Error::Input);
                    }
                } else if n > data.source.remaining() / ty.width() {
                    return Err(Error::Input);
                }
                match (element.kind, field) {
                    (Kind::Grid, Field::Indices) => {
                        let Some(cell) = scene.document.get_mut(3 + row) else {
                            return Err(Error::Input);
                        };
                        if n > 0 {
                            let first = data.index(ty)?;
                            if first as usize >= scene.vertices.len() {
                                return Err(Error::Input);
                            }
                            *cell = first + 1;
                        }
                        for _ in 1..n {
                            let id = data.index(ty)?;
                            if id as usize >= scene.vertices.len() {
                                return Err(Error::Input);
                            }
                            scene.document.extend([row as u32, id]);
                        }
                    }
                    (Kind::Face, Field::Indices) => {
                        if n == 0 || n > count + 1 {
                            return Err(Error::Input);
                        }
                        lists.polygon.clear();
                        for _ in 0..n {
                            lists.polygon.push(data.index(ty)?);
                        }
                    }
                    (Kind::Face, Field::Coordinates) => {
                        if !n.is_multiple_of(2) || n / 2 > count + 1 {
                            return Err(Error::Input);
                        }
                        lists.coordinates.clear();
                        for _ in 0..n {
                            lists.coordinates.push(data.scalar(ty)? as f32);
                        }
                    }
                    _ => {
                        if data.format == Encoding::Ascii {
                            for _ in 0..n {
                                data.scalar(ty)?;
                            }
                        } else {
                            data.source.slice(n * ty.width())?;
                        }
                    }
                }
                continue;
            }
            if element.kind == Kind::Edge && matches!(field, Field::Start | Field::End) {
                value.edge[usize::from(field == Field::End)] = data.index(ty)?;
                continue;
            }
            let v = data.scalar(ty)? as f32;
            match field {
                Field::Position(k) => value.position[k] = v,
                Field::Normal(k) => value.normal[k] = v,
                Field::U => value.uv[0] = v,
                Field::V => value.uv[1] = 1.0 - v,
                Field::Color(k) => value.color[k] = v / ty.scale(),
                Field::Texture => value.texture = v as i32,
                Field::Radius => value.radius = v,
                _ => (),
            }
        }
        Ok(value)
    }

    fn vertex(&self) -> Result<Vertex> {
        let n = Vec3::from_array(self.normal);
        if !n.is_finite() {
            return Err(Error::Input);
        }
        Ok(Vertex {
            position: self.position,
            normal: snorm(n, 0.0),
            uv: self.uv,
            color: color(self.color),
        })
    }
}

fn line<'a>(reader: &mut Reader<'a>, offset: &mut usize) -> Result<Option<&'a str>> {
    while reader.remaining() > 0 {
        *offset = reader.offset;
        let bytes = reader.line().ok_or(Error::Input)?;
        let line = std::str::from_utf8(bytes)
            .map_err(|_| Error::Input)?
            .trim_matches(|c: char| c <= ' ');
        if !line.is_empty() && !line.starts_with('#') {
            return Ok(Some(line));
        }
    }
    Ok(None)
}

pub fn decode(bytes: &[u8], offset: &mut usize, scene: &mut Scene) -> Result<()> {
    let mut reader = Reader::new(bytes);
    let header = Header::parse(&mut reader, offset)?;
    let mut corners = header.corners.then(Corners::default);
    let mut materials = Materials::new(scene, &header.textures);
    let mut lists = Lists::default();
    let mut translucent = false;
    if header.grid != 0 {
        if header.grid > reader.remaining() || header.grid > i32::MAX as usize / 4 - 3 {
            return Err(Error::Input);
        }
        scene.document.extend([
            header.rows as u32,
            header.columns as u32,
            header.grid as u32,
        ]);
        scene.document.resize(3 + header.grid, 0);
    }
    for element in &header.elements {
        if element.kind == Kind::Vertex {
            if !(0..3).all(|i| element.has(Field::Position(i)))
                || element.records > reader.remaining() / 3
            {
                return Err(Error::Input);
            }
            if header.format != Encoding::Ascii {
                let minimum: usize = element
                    .columns
                    .iter()
                    .map(|p| p.count.unwrap_or(p.scalar).width())
                    .sum();
                if element.records > reader.remaining() / minimum {
                    return Err(Error::Input);
                }
            }
            if element.has(Field::Radius) {
                if scene.document.is_empty() {
                    scene
                        .document
                        .extend([header.rows as u32, header.columns as u32, 0]);
                }
                scene.samples.resize(element.records, 0.0);
            }
            if let Some(ref mut corners) = corners {
                if element.records > i32::MAX as usize / size_of::<Vertex>() {
                    return Err(Error::Capacity);
                }
                corners
                    .vertices
                    .try_reserve_exact(element.records)
                    .map_err(|_| Error::Capacity)?;
            } else {
                scene.reserve(element.records)?;
            }
        }
        for row in 0..element.records {
            *offset = reader.offset;
            let record = if header.format == Encoding::Ascii {
                line(&mut reader, offset)?
            } else {
                (reader.remaining() > 0).then_some("")
            };
            let Some(words) = record else {
                if !scene.has_indices() || !matches!(element.kind, Kind::Face | Kind::Edge) {
                    return Err(Error::Input);
                }
                let name = if element.kind == Kind::Face {
                    "face"
                } else {
                    "edge"
                };
                scene.report(
                    1,
                    &format!(
                        "PLY {name} list ended after {row} of {} records",
                        element.records
                    ),
                )?;
                break;
            };
            let mut data = Record {
                source: &mut reader,
                format: header.format,
                words: words.split_ascii_whitespace(),
                line_bytes: words.len(),
            };
            let total = corners
                .as_ref()
                .map_or(scene.vertices.len(), |c| c.vertices.len());
            let entry = Entry::read(element, &mut data, &mut lists, scene, total, row)?;
            match element.kind {
                Kind::Vertex => {
                    let vertex = entry.vertex()?;
                    translucent |= vertex.color >> 24 < 255;
                    if let Some(radius) = scene.samples.get_mut(row) {
                        *radius = entry.radius;
                    }
                    if let Some(ref mut c) = corners {
                        c.vertices.push(vertex);
                    } else {
                        scene.push(vertex)?;
                    }
                }
                Kind::Edge if !entry.edge.contains(&u32::MAX) => {
                    let mut edge = entry.edge;
                    if let Some(ref mut c) = corners {
                        c.map(scene, &mut edge, &[], u32::MAX)?;
                    }
                    scene.indexed(Topology::Lines, &edge)?;
                }
                Kind::Face if !lists.polygon.is_empty() => {
                    let tint = color(entry.color);
                    materials.select(scene, entry.texture, translucent || tint >> 24 < 255)?;
                    if let Some(ref mut c) = corners {
                        c.map(scene, &mut lists.polygon, &lists.coordinates, tint)?;
                    }
                    scene.face(&lists.polygon)?;
                }
                _ => (),
            }
        }
    }
    if !scene.has_indices() && !scene.vertices.is_empty() {
        materials.select(scene, 0, translucent)?;
        if header.grid != 0 && header.rows > 1 && header.columns > 1 {
            scene.grid(header.rows, header.columns, header.grid)?;
        }
        if !scene.has_indices() {
            scene.sequential(Topology::Points, scene.vertices.len())?;
        }
    }
    materials.end(scene)
}
