use crate::formats::scene::{Scene, Topology};
use crate::formats::text::{self, Lines};
use crate::formats::vertices::snorm;
use crate::schema::{Error, Result, Vertex};
use glam::Vec3;

fn component(bytes: &[u8]) -> f32 {
    f32::from_le_bytes(bytes[..4].try_into().unwrap())
}

fn vector(bytes: &[u8]) -> Vec3 {
    Vec3::new(
        component(bytes),
        component(&bytes[4..]),
        component(&bytes[8..]),
    )
}

fn attribute_color(attribute: u16, header: Option<u32>) -> u32 {
    let custom = attribute & 0x8000 != 0;
    if custom == header.is_some() {
        return header.unwrap_or(u32::MAX);
    }
    let channel = |shift: u32| {
        let bits = (u32::from(attribute) >> shift) & 31;
        (bits << 3) | (bits >> 2)
    };
    let (red, blue) = if header.is_some() { (0, 10) } else { (10, 0) };
    let alpha = header.unwrap_or(u32::MAX) & 0xff00_0000;
    alpha | channel(red) | (channel(5) << 8) | (channel(blue) << 16)
}

pub fn decode(input: &[u8], offset: &mut usize, scene: &mut Scene) -> Result<()> {
    if let Some(count) = input.get(80..84) {
        let count = u32::from_le_bytes(count.try_into().unwrap()) as usize;
        if count > 0 && input.len() == 84 + count * 50 {
            return binary(input, offset, scene, count);
        }
    }
    let source = text::source(input)?;
    let mut lines = Lines::new(&source, offset);
    let material = scene.material(u32::MAX, false);
    let mut name = lines.expect("solid")?;
    while let Some(line) = lines.next() {
        let (key, value) = text::command(line);
        if key.eq_ignore_ascii_case("solid") {
            scene.end(material, name, "")?;
            name = value;
        } else if !key.eq_ignore_ascii_case("endsolid") {
            let (tag, coordinates) = text::command(value);
            if !key.eq_ignore_ascii_case("facet") || !tag.eq_ignore_ascii_case("normal") {
                return Err(Error::Input);
            }
            let n = text::vector(&mut coordinates.split_ascii_whitespace())?;
            if !lines.expect("outer")?.eq_ignore_ascii_case("loop") {
                return Err(Error::Input);
            }
            let mut points = [Vec3::ZERO; 3];
            for point in &mut points {
                *point = text::vector(&mut lines.expect("vertex")?.split_ascii_whitespace())?;
            }
            lines.expect("endloop")?;
            lines.expect("endfacet")?;
            emit(scene, points, n, u32::MAX)?;
        }
    }
    scene.end(material, name, "")
}

fn binary(input: &[u8], offset: &mut usize, scene: &mut Scene, faces: usize) -> Result<()> {
    scene.reserve(faces * 3)?;
    let header = input[..80]
        .windows(10)
        .find(|v| v.starts_with(b"COLOR="))
        .map(|v| u32::from_le_bytes(v[6..10].try_into().unwrap()));
    for (i, face) in input[84..].as_chunks::<50>().0.iter().enumerate() {
        *offset = 84 + i * 50;
        let points = [
            vector(&face[12..]),
            vector(&face[24..]),
            vector(&face[36..]),
        ];
        let color = attribute_color(u16::from_le_bytes([face[48], face[49]]), header);
        emit(scene, points, vector(face), color)?;
    }
    let material = scene.material(u32::MAX, scene.summary.translucent());
    scene.end(material, "", "")
}

fn emit(scene: &mut Scene, points: [Vec3; 3], mut n: Vec3, color: u32) -> Result<()> {
    if !n.is_finite() {
        return Err(Error::Input);
    }
    if n.length_squared() == 0.0 {
        n = (points[1] - points[0])
            .cross(points[2] - points[0])
            .normalize_or_zero();
    }
    let normal = snorm(n, 0.0);
    for p in points {
        scene.push(Vertex {
            position: p.to_array(),
            uv: [0.0; 2],
            color,
            normal,
        })?;
    }
    scene.sequential(Topology::Triangles, 3)
}
