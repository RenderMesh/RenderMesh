mod mtl;

use crate::formats::resources::{Requests, Resources};
use crate::formats::scene::{Scene, Topology};
use crate::formats::smoothing::Corners;
use crate::formats::text::{self, Lines, command, decimal, number, take};
use crate::formats::vertices::{color, snorm};
use crate::schema::{Error, Result, Vertex};
use glam::Vec3;
pub use mtl::images;
use std::collections::HashMap;
use std::str::SplitAsciiWhitespace;

fn filename(value: &str) -> String {
    value.trim_matches('"').replace('\\', "/")
}

pub fn libraries(bytes: &[u8], requests: &mut Requests<'_>) -> Result<()> {
    let source = text::source(bytes)?;
    for (position, _) in source.match_indices("mtllib") {
        let before = &source[..position];
        if before
            .rsplit(['\r', '\n'])
            .next()
            .is_some_and(|s| !s.trim().is_empty())
        {
            continue;
        }
        let rest = &source[position + 6..];
        if !rest.starts_with(|c: char| c <= ' ') {
            continue;
        }
        let path = filename(
            rest.split(['\r', '\n', '#'])
                .next()
                .unwrap_or_default()
                .trim(),
        );
        let count = path.split(' ').filter(|v| !v.is_empty()).count();
        if count == 0 {
            continue;
        }
        requests.document(&path, if count > 1 { count } else { 0 })?;
        if count > 1 {
            for part in path.split(' ').filter(|v| !v.is_empty()) {
                requests.document(part, 0)?;
            }
        }
    }
    Ok(())
}

fn offset(token: &str, count: usize) -> Result<usize> {
    let i: i32 = number(token)?;
    let index = if i < 0 {
        count as i64 + i64::from(i)
    } else {
        i64::from(i) - 1
    };
    if index < 0 || index as usize >= count {
        return Err(Error::Input);
    }
    Ok(index as usize)
}

#[derive(Default)]
struct Source {
    points: Vec<([f32; 3], u32)>,
    normals: Vec<[i8; 4]>,
    uv: Vec<[f32; 2]>,
}

fn vector(words: &mut SplitAsciiWhitespace<'_>, scene: &mut Scene) -> Result<[f32; 3]> {
    let mut read = || decimal(take(words)?, scene);
    let xyz = [read()?, read()?, read()?];
    if !xyz.into_iter().all(f32::is_finite) {
        return Err(Error::Input);
    }
    Ok(xyz)
}

impl Source {
    fn vertex(&self, point: usize, texture: Option<usize>, direction: Option<usize>) -> Vertex {
        let (position, color) = self.points[point];
        Vertex {
            position,
            color,
            uv: texture.map_or([0.0; 2], |i| self.uv[i]),
            normal: direction.map_or([0; 4], |i| self.normals[i]),
        }
    }

    fn corner(
        &self,
        word: &str,
        group: u32,
        scene: &mut Scene,
        corners: &mut Corners,
    ) -> Result<u32> {
        let mut values = word.split('/');
        let point = offset(values.next().ok_or(Error::Input)?, self.points.len())?;
        let mut index = |count| {
            values
                .next()
                .filter(|s| !s.is_empty())
                .map(|s| offset(s, count))
                .transpose()
        };
        let texture = index(self.uv.len())?;
        let normal = index(self.normals.len())?;
        if values.next().is_some() {
            return Err(Error::Input);
        }
        let id = |slot: Option<usize>| slot.map_or(u32::MAX, |i| i as u32);
        let mask = if normal.is_some() { 0 } else { group };
        corners.index(scene, [point as u32, id(texture), id(normal), mask], || {
            self.vertex(point, texture, normal)
        })
    }

    fn position(&mut self, mut words: SplitAsciiWhitespace<'_>, scene: &mut Scene) -> Result<()> {
        let p = vector(&mut words, scene)?;
        let tint = if let (Some(r), Some(g)) = (words.next(), words.next()) {
            color([
                decimal(r, scene)?,
                decimal(g, scene)?,
                decimal(take(&mut words)?, scene)?,
                words
                    .next()
                    .map(|v| decimal(v, scene))
                    .transpose()?
                    .unwrap_or(1.0),
            ])
        } else {
            u32::MAX
        };
        self.points.push((p, tint));
        Ok(())
    }

    fn points(&self, scene: &mut Scene) -> Result<()> {
        let count = self.points.len();
        scene.reserve(count)?;
        for i in 0..count {
            scene.push(self.vertex(
                i,
                (self.uv.len() == count).then_some(i),
                (self.normals.len() == count).then_some(i),
            ))?;
        }
        scene.sequential(Topology::Points, count)
    }
}

pub fn decode(
    input: &[u8],
    offset: &mut usize,
    scene: &mut Scene,
    resources: Resources<'_>,
) -> Result<()> {
    let text = text::source(input)?;
    let mut lines = Lines::new(&text, offset);
    let mut source = Source::default();
    let mut corners = Corners::new(scene, false);
    let mut indices = Vec::with_capacity(8);
    let mut materials = HashMap::new();
    let mut active = scene.material(u32::MAX, false);
    let mut smoothing = 0;
    let mut name = "";
    let mut groups = String::new();
    while let Some(line) = lines.next() {
        let (key, value) = command(line);
        let mut words = value.split_ascii_whitespace();
        match key {
            "v" => source.position(words, scene)?,
            "vn" => source
                .normals
                .push(snorm(Vec3::from_array(vector(&mut words, scene)?), 0.0)),
            "vt" => {
                let u = decimal(take(&mut words)?, scene)?;
                let v = words
                    .next()
                    .map(|w| decimal(w, scene))
                    .transpose()?
                    .unwrap_or(0.0);
                source.uv.push([u, 1.0 - v]);
            }
            "s" => {
                smoothing = if value.eq_ignore_ascii_case("on") {
                    1
                } else {
                    value.parse().unwrap_or(0)
                }
            }
            "mtllib" => {
                let path = filename(value);
                if let Some(&bytes) = resources.documents.get(path.as_str()) {
                    mtl::read(&path, bytes, scene, &resources, &mut materials)?;
                } else {
                    for part in path.split(' ').filter(|s| !s.is_empty()) {
                        if let Some(&bytes) = resources.documents.get(part) {
                            mtl::read(part, bytes, scene, &resources, &mut materials)?;
                        }
                    }
                }
            }
            "o" | "g" | "usemtl" => {
                scene.end(active, name, &groups)?;
                match key {
                    "o" => name = value,
                    "g" => {
                        groups.clear();
                        for label in words {
                            if !groups.is_empty() {
                                groups.push('\0');
                            }
                            groups.push_str(label);
                        }
                    }
                    _ => {
                        active = if let Some(&id) = materials.get(value) {
                            id
                        } else {
                            let id = scene.material(u32::MAX, false);
                            let label = scene.label(value)?;
                            scene.name(id, label);
                            materials.insert(value.to_owned(), id);
                            id
                        };
                    }
                }
            }
            "p" | "l" | "f" => {
                indices.clear();
                let group = if key == "f" { smoothing } else { 0 };
                for word in words {
                    indices.push(source.corner(word, group, scene, &mut corners)?);
                }
                match key {
                    "p" if !indices.is_empty() => scene.indexed(Topology::Points, &indices)?,
                    "l" if indices.len() >= 2 => {
                        for edge in indices.windows(2) {
                            scene.indexed(Topology::Lines, edge)?;
                        }
                    }
                    "f" if indices.len() >= 3 => corners.face(scene, &indices, group != 0)?,
                    _ => return Err(Error::Input),
                }
            }
            _ => (),
        }
    }
    corners.finish(scene);
    if scene.vertices.is_empty() {
        source.points(scene)?;
    }
    scene.end(active, name, &groups)
}
