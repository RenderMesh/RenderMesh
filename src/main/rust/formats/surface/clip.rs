use super::Surface;
use crate::schema::{Error, Result, read};
use glam::Vec3;

#[derive(Copy, Clone)]
pub(super) struct Corner {
    pub point: Vec3,
    pub normal: Vec3,
    pub color: u32,
}

impl Corner {
    fn interpolate(self, other: Self, t: f32) -> Self {
        let a = self.color.to_le_bytes();
        let b = other.color.to_le_bytes();
        let color =
            std::array::from_fn(|i| (a[i] as f32 + t * (b[i] as f32 - a[i] as f32)).round() as u8);
        Self {
            point: self.point.lerp(other.point, t),
            normal: self.normal.lerp(other.normal, t).normalize_or_zero(),
            color: u32::from_le_bytes(color),
        }
    }
}

#[derive(Default)]
pub(super) struct Solid {
    pub vertices: Vec<Corner>,
    pub faces: Vec<[usize; 3]>,
    clipped: bool,
}

impl Solid {
    pub fn clear(&mut self) {
        self.vertices.clear();
        self.faces.clear();
    }

    fn emit(&self, surface: &mut Surface<'_>) -> Result<()> {
        if self.faces.is_empty() {
            return Ok(());
        }
        let first = surface.base + surface.vertex_count as u32;
        for vertex in &self.vertices {
            surface.vertex(vertex.point, vertex.normal, vertex.color)?;
        }
        for face in &self.faces {
            let [a, b, c] = face.map(|i| first + i as u32);
            if self.clipped {
                surface.oriented_triangle(a, b, c)?;
            } else {
                surface.triangle(a, b, c)?;
            }
        }
        Ok(())
    }

    fn slice(&self, plane: Plane) -> Self {
        let mut result = Solid {
            clipped: true,
            ..Solid::default()
        };
        let mut rim = Vec::new();
        for &face in &self.faces {
            let start = result.vertices.len();
            let triangle = face.map(|i| self.vertices[i]);
            let mut previous = triangle[2];
            let mut distance = plane.distance(previous.point);
            for current in triangle {
                let next = plane.distance(current.point);
                if (distance < 0.0 && next > 0.0) || (distance > 0.0 && next < 0.0) {
                    let point = previous.interpolate(current, distance / (distance - next));
                    rim.push(point);
                    result.vertices.push(point);
                }
                if next <= 0.0 {
                    result.vertices.push(current);
                    if next == 0.0 {
                        rim.push(current);
                    }
                }
                previous = current;
                distance = next;
            }
            let n = result.vertices.len() - start;
            if n < 3 {
                result.vertices.truncate(start);
                continue;
            }
            for i in 2..n {
                result.faces.push([start, start + i - 1, start + i]);
            }
        }
        if rim.len() >= 3 {
            let center = rim.iter().map(|v| v.point).sum::<Vec3>() / rim.len() as f32;
            let u = plane.normal.any_orthonormal_vector();
            let v = plane.normal.cross(u);
            let azimuth = |p: Vec3| (p - center).dot(v).atan2((p - center).dot(u));
            rim.sort_unstable_by(|a, b| azimuth(a.point).total_cmp(&azimuth(b.point)));
            let tolerance = plane.tolerance * plane.tolerance;
            rim.dedup_by(|a, b| a.point.distance_squared(b.point) <= tolerance);
            if rim.len() > 2 && rim[0].point.distance_squared(rim[rim.len() - 1].point) <= tolerance
            {
                rim.pop();
            }
            if rim.len() > 2 {
                let start = result.vertices.len();
                result.vertices.push(Corner {
                    point: center,
                    normal: plane.normal,
                    color: rim[0].color,
                });
                for (i, corner) in rim.iter().enumerate() {
                    result.vertices.push(Corner {
                        normal: plane.normal,
                        ..*corner
                    });
                    result
                        .faces
                        .push([start, start + 1 + i, start + 1 + (i + 1) % rim.len()]);
                }
            }
        }
        result
    }
}

#[derive(Clone, Copy)]
struct Plane {
    normal: Vec3,
    offset: f32,
    tolerance: f32,
}

impl Plane {
    fn distance(self, point: Vec3) -> f32 {
        let d = self.normal.dot(point) - self.offset;
        if d.abs() < self.tolerance { 0.0 } else { d }
    }
    fn reverse(self) -> Self {
        Self {
            normal: -self.normal,
            offset: -self.offset,
            ..self
        }
    }
}

pub(super) struct Clip(Region);

enum Region {
    Reject,
    Keep,
    Split {
        plane: Plane,
        back: Box<Self>,
        front: Box<Self>,
    },
}

impl Clip {
    pub fn distance(&self, point: Vec3) -> f32 {
        self.0.distance(point)
    }

    pub fn parse(bytes: &[u8], mode: u32) -> Result<Self> {
        if mode == 0 {
            return Ok(Self(Region::Keep));
        }
        let data = read::<[[f32; 3]; 3]>(bytes)?;
        if data.is_empty() || mode > 2 {
            return Err(Error::Input);
        }
        let mut polygons = Vec::with_capacity(data.len());
        let mut scale = 0.0_f32;
        for face in data {
            let points = face.map(Vec3::from_array);
            for p in points {
                if !p.is_finite() {
                    return Err(Error::Input);
                }
                scale = scale.max(p.abs().max_element());
            }
            polygons.push(points.to_vec());
        }
        let tolerance = scale * 4.0 * f32::EPSILON;
        let mut budget = 4_000_000;
        Ok(Self(Region::partition(
            polygons,
            mode == 1,
            tolerance,
            0,
            &mut budget,
        )?))
    }

    pub fn emit(&self, solid: &Solid, surface: &mut Surface<'_>) -> Result<()> {
        self.0.emit(solid, surface)
    }
}

impl Region {
    fn distance(&self, point: Vec3) -> f32 {
        match self {
            Self::Reject => f32::INFINITY,
            Self::Keep => f32::NEG_INFINITY,
            Self::Split { plane, back, front } => {
                let d = plane.distance(point);
                let a = back.distance(point);
                let b = front.distance(point);
                if a < 0.0 && b < 0.0 {
                    a.max(b)
                } else {
                    a.max(d).min(b.max(-d))
                }
            }
        }
    }

    fn partition(
        mut faces: Vec<Vec<Vec3>>,
        inside: bool,
        tolerance: f32,
        depth: u32,
        budget: &mut usize,
    ) -> Result<Self> {
        if depth >= 512 || *budget < faces.len() {
            return Err(Error::Capacity);
        }
        *budget -= faces.len();
        let plane = loop {
            let face = faces.pop().ok_or(Error::Input)?;
            let origin = face[0];
            let area = face[1..]
                .windows(2)
                .map(|w| (w[0] - origin).cross(w[1] - origin))
                .sum::<Vec3>();
            if let Some(normal) = area.try_normalize() {
                break Plane {
                    normal,
                    offset: normal.dot(origin),
                    tolerance,
                };
            }
        };
        let mut back = Vec::new();
        let mut front = Vec::new();
        for face in faces {
            let mut neg = false;
            let mut pos = false;
            for &p in &face {
                let d = plane.distance(p);
                neg |= d < 0.0;
                pos |= d > 0.0;
            }
            match (neg, pos) {
                (false, false) => {}
                (true, false) => back.push(face),
                (false, true) => front.push(face),
                (true, true) => {
                    let mut a = Vec::new();
                    let mut b = Vec::new();
                    let mut previous = face[face.len() - 1];
                    let mut d = plane.distance(previous);
                    for p in face {
                        let t = plane.distance(p);
                        if d * t < 0.0 {
                            let q = previous.lerp(p, d / (d - t));
                            a.push(q);
                            b.push(q);
                        }
                        if t <= 0.0 {
                            a.push(p);
                        }
                        if t >= 0.0 {
                            b.push(p);
                        }
                        previous = p;
                        d = t;
                    }
                    if a.len() >= 3 {
                        back.push(a);
                    }
                    if b.len() >= 3 {
                        front.push(b);
                    }
                }
            }
        }
        let mut child = |faces: Vec<Vec<Vec3>>, keep: bool| -> Result<Box<Self>> {
            Ok(Box::new(if faces.is_empty() {
                if keep { Self::Keep } else { Self::Reject }
            } else {
                Self::partition(faces, inside, tolerance, depth + 1, budget)?
            }))
        };
        Ok(Self::Split {
            plane,
            back: child(back, inside)?,
            front: child(front, !inside)?,
        })
    }

    fn emit(&self, solid: &Solid, surface: &mut Surface<'_>) -> Result<()> {
        match self {
            Self::Keep => solid.emit(surface),
            Self::Reject => Ok(()),
            Self::Split { plane, back, front } => {
                let mut negative = false;
                let mut positive = false;
                for p in &solid.vertices {
                    let d = plane.distance(p.point);
                    negative |= d < 0.0;
                    positive |= d > 0.0;
                    if negative && positive {
                        break;
                    }
                }
                if !positive {
                    return back.emit(solid, surface);
                }
                if !negative {
                    return front.emit(solid, surface);
                }
                if !matches!(**back, Self::Reject) {
                    back.emit(&solid.slice(*plane), surface)?;
                }
                if !matches!(**front, Self::Reject) {
                    front.emit(&solid.slice(plane.reverse()), surface)?;
                }
                Ok(())
            }
        }
    }
}
