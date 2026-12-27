use crate::formats::scene::{Scene, TextureLookup, Topology};
use crate::formats::text::{self, Lines, number, take};
use crate::formats::vertices::snorm;
use crate::schema::{Error, Result, Vertex};
use glam::Vec3;
use std::collections::HashMap;
use std::str::SplitAsciiWhitespace;

struct Header<'a> {
    tag: &'a str,
    texture: Option<&'a str>,
    dimension: usize,
    first: usize,
    second: usize,
}

fn header<'a>(lines: &mut Lines<'a, '_>) -> Result<Header<'a>> {
    let mut tokens = "".split_ascii_whitespace();
    let mut next = || -> Result<&'a str> {
        loop {
            if let Some(word) = tokens.next() {
                return Ok(word);
            }
            tokens = lines.next().ok_or(Error::Input)?.split_ascii_whitespace();
        }
    };
    let mut tag = next()?;
    let mut texture = None;
    while tag == "appearance" || tag == "{" {
        if tag == "appearance" {
            if next()? != "{" {
                return Err(Error::Input);
            }
            let mut depth = 1usize;
            while depth > 0 {
                match next()? {
                    "{" => depth += 1,
                    "}" => depth -= 1,
                    "file" => texture = Some(next()?.trim_matches('"')),
                    _ => (),
                }
            }
        }
        tag = next()?;
    }
    let implicit = tag.parse::<usize>().ok();
    if implicit.is_none() && !tag.ends_with("OFF") && !tag.ends_with("MESH") {
        return Err(Error::Input);
    }
    let dimension = if tag.contains('n') {
        number(next()?)?
    } else {
        3
    };
    if !(2..=64).contains(&dimension) {
        return Err(Error::Input);
    }
    let first = if let Some(value) = implicit {
        value
    } else {
        number(next()?)?
    };
    let second = number(next()?)?;
    Ok(Header {
        tag,
        texture,
        dimension,
        first,
        second,
    })
}

struct Projection {
    width: usize,
    dimensions: usize,
    divide: bool,
    kind: u32,
    bound: f64,
}

impl Projection {
    fn new(width: usize, homogeneous: bool, data: &[f32]) -> Self {
        let mut min = f32::INFINITY;
        let mut max = f32::NEG_INFINITY;
        let mut radius = 0.0_f64;
        if homogeneous || width > 3 {
            for p in data.chunks_exact(width) {
                let w = p[width - 1];
                min = min.min(w);
                max = max.max(w);
                if width > 3 {
                    let length: f64 = p.iter().map(|&x| f64::from(x) * f64::from(x)).sum();
                    radius = radius.max(length);
                }
            }
        }
        let divide = homogeneous && (min > 0.0 || max < 0.0);
        let dimensions = width - usize::from(divide);
        let kind = if dimensions > 3 || (homogeneous && !divide) {
            2
        } else {
            u32::from(divide)
        };
        let bound = radius.sqrt()
            / if divide {
                f64::from(min.abs().min(max.abs()))
            } else {
                1.0
            };
        Self {
            width,
            dimensions,
            divide,
            kind,
            bound,
        }
    }

    fn point(&self, data: &[f32], scratch: &mut [f64; 65]) -> [f32; 3] {
        let w = if self.divide {
            f64::from(data[self.width - 1])
        } else {
            1.0
        };
        for axis in 0..self.dimensions {
            scratch[axis] = f64::from(data[axis]) / w;
        }
        if self.bound > 0.0 {
            for axis in (3..self.dimensions).rev() {
                for i in 0..axis {
                    let tangent = 1.0 / (axis + i + 1) as f64;
                    let cosine = 1.0 / (1.0 + tangent * tangent).sqrt();
                    let (a, b) = (scratch[i], scratch[axis]);
                    scratch[i] = (a - b * tangent) * cosine;
                    scratch[axis] = (b + a * tangent) * cosine;
                }
                let scale = 1.0 / (1.0 - scratch[axis] / (2.0 * self.bound));
                for v in &mut scratch[..axis] {
                    *v *= scale;
                }
            }
        }
        [
            scratch[0] as f32,
            scratch[1] as f32,
            if self.dimensions > 2 {
                scratch[2] as f32
            } else {
                0.0
            },
        ]
    }
}

fn color(rgb: [&str; 3], alpha: Option<&str>) -> Result<u32> {
    let scale = if rgb
        .iter()
        .copied()
        .chain(alpha)
        .all(|v| v.parse::<i32>().is_ok())
    {
        255.0
    } else {
        1.0
    };
    let channels: [f32; 4] = [
        number(rgb[0])?,
        number(rgb[1])?,
        number(rgb[2])?,
        alpha.map(number).transpose()?.unwrap_or(scale),
    ];
    Ok(crate::formats::vertices::color(channels.map(|v| v / scale)))
}

struct Attributes {
    normals: bool,
    colors: bool,
    uv: bool,
    grid: bool,
}

impl Attributes {
    fn read(&self, mut words: SplitAsciiWhitespace<'_>) -> Result<Vertex> {
        let direction = if self.normals {
            text::vector(&mut words)?
        } else {
            Vec3::ZERO
        };
        if !direction.is_finite() {
            return Err(Error::Input);
        }
        let mut uv = [0.0; 2];
        let color = if self.colors {
            let rgb = [take(&mut words)?, take(&mut words)?, take(&mut words)?];
            let expected = if self.uv {
                2 + usize::from(self.grid)
            } else {
                0
            };
            let count = words.clone().count();
            if count < expected || count > expected + 1 {
                return Err(Error::Input);
            }
            color(rgb, if count > expected { words.next() } else { None })?
        } else {
            u32::MAX
        };
        if self.uv {
            uv = [
                number(take(&mut words)?)?,
                1.0 - number::<f32>(take(&mut words)?)?,
            ];
        }
        Ok(Vertex {
            position: [0.0; 3],
            uv,
            color,
            normal: snorm(direction, 0.0),
        })
    }
}

pub fn decode(input: &[u8], offset: &mut usize, scene: &mut Scene) -> Result<()> {
    let source = text::source(input)?;
    let mut lines = Lines::new(&source, offset);
    let Header {
        tag,
        texture,
        dimension,
        first,
        second,
    } = header(&mut lines)?;
    let grid = tag.ends_with("MESH");
    let homogeneous = tag.contains('4') && tag.parse::<usize>().is_err();
    let width = dimension + usize::from(homogeneous);
    if first == 0 || grid && second == 0 {
        return Err(Error::Input);
    }
    let count = if grid {
        first.checked_mul(second).ok_or(Error::Input)?
    } else {
        first
    };
    let faces = if grid {
        (first - 1) * (second - 1)
    } else {
        second
    };
    if count > source.len() / width
        || faces > source.len() / 2
        || count > (i32::MAX as usize / 4) / width
    {
        return Err(Error::Input);
    }
    let attributes = Attributes {
        normals: tag.contains('N'),
        colors: tag.contains('C'),
        uv: if grid {
            tag.contains('U')
        } else {
            tag.contains("ST")
        },
        grid,
    };
    scene.reserve(count)?;
    scene
        .samples
        .try_reserve_exact(count * width)
        .map_err(|_| Error::Capacity)?;
    for _ in 0..count {
        let mut words = lines.next().ok_or(Error::Input)?.split_ascii_whitespace();
        for _ in 0..width {
            let value: f32 = number(take(&mut words)?)?;
            if !value.is_finite() {
                return Err(Error::Input);
            }
            scene.samples.push(value);
        }
        scene.vertices.push(attributes.read(words)?);
    }
    let projection = Projection::new(width, homogeneous, &scene.samples);
    let mut scratch = [0.0; 65];
    for (v, p) in scene
        .vertices
        .iter_mut()
        .zip(scene.samples.chunks_exact(width))
    {
        v.position = projection.point(p, &mut scratch);
        scene.summary.vertex(v)?;
    }
    let texture = scene.label(texture.unwrap_or(""))?;
    scene.document.extend([
        width as u32,
        u32::from(homogeneous),
        projection.kind,
        texture.start,
        texture.length,
    ]);
    let translucent = scene.summary.translucent();
    let mut materials = HashMap::new();
    let mut material = |scene: &mut Scene, color: u32| {
        *materials.entry(color).or_insert_with(|| {
            let id = scene.material(color, translucent || color >> 24 < 255);
            scene.texture(id, texture, TextureLookup::External);
            id
        })
    };
    let mut active = material(scene, u32::MAX);
    if faces == 0 {
        scene.sequential(Topology::Points, count)?;
    } else if grid {
        let columns = if tag.contains('u') { first } else { first - 1 };
        let rows = if tag.contains('v') {
            second
        } else {
            second - 1
        };
        for row in 0..rows {
            let next = (row + 1) % second;
            for col in 0..columns {
                let right = (col + 1) % first;
                let a = (row * first + col) as u32;
                let b = (row * first + right) as u32;
                let c = (next * first + right) as u32;
                let d = (next * first + col) as u32;
                scene.indexed(Topology::Triangles, &[a, b, c, a, c, d])?;
            }
        }
    } else {
        let mut ids = Vec::with_capacity(8);
        for face in 0..faces {
            let mut words = lines.next().ok_or(Error::Input)?.split_ascii_whitespace();
            let n: usize = number(take(&mut words)?)?;
            if n == 0 || n > count + 1 {
                return Err(Error::Input);
            }
            ids.clear();
            for _ in 0..n {
                ids.push(number(take(&mut words)?)?);
            }
            let tint = match (words.next(), words.next()) {
                (Some(r), Some(g)) => color([r, g, take(&mut words)?], words.next())?,
                (Some(index), None) => {
                    scene
                        .document
                        .extend([face as u32, number::<i32>(index)? as u32]);
                    u32::MAX
                }
                _ => u32::MAX,
            };
            let next = material(scene, tint);
            if next != active {
                scene.end(active, "", "")?;
                active = next;
            }
            scene.face(&ids)?;
        }
    }
    scene.end(active, "", "")
}
