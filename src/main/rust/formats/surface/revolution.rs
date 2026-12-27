use super::Surface;
use crate::schema::{Error, Result, read};
use glam::{DVec2, DVec3};
use std::f64::consts::{PI, TAU};

struct Profile {
    radii: DVec2,
    slope: f64,
    minor: f64,
    outward: f64,
    steps: f64,
}

impl Profile {
    fn parse(settings: &[u32]) -> Result<Self> {
        let &[x, y, slope, minor, reverse, steps] = settings else {
            return Err(Error::Layout);
        };
        let values = [x, y, slope, minor].map(|x| f32::from_bits(x) as f64);
        let [x, y, slope, minor] = values;
        if !values.into_iter().all(f64::is_finite)
            || x < 0.0
            || y < 0.0
            || minor < 0.0
            || (minor == 0.0 && slope == 0.0 && x.min(y) == 0.0)
            || (minor > 0.0 && (slope != 0.0 || x != y))
            || (slope != 0.0 && x != y)
            || reverse > 1
            || !(4..=1024).contains(&steps)
        {
            return Err(Error::Input);
        }
        Ok(Self {
            radii: DVec2::new(x, y),
            slope,
            minor,
            outward: if reverse == 0 { 1.0 } else { -1.0 },
            steps: steps as f64 / TAU,
        })
    }

    fn divisions(&self, angle: f64) -> Result<usize> {
        if !angle.is_finite() || angle > TAU * 2.0 {
            return Err(Error::Input);
        }
        Ok((angle * self.steps - 1e-7).ceil().max(1.0) as usize)
    }

    fn sample(&self, radial: DVec2, v: f64) -> (DVec3, DVec3, f64) {
        if self.minor > 0.0 {
            let profile = direction(v);
            let normal = (radial * profile.x).extend(profile.y);
            let position = (self.radii * radial).extend(0.0) + self.minor * normal;
            let uv = if self.radii.x == 0.0 {
                v / PI + 0.5
            } else {
                v / TAU
            };
            (position, normal, uv)
        } else if self.slope != 0.0 {
            let radius = self.radii.x + v * self.slope;
            let r = if radius.abs() <= self.radii.x * f32::EPSILON as f64 {
                0.0
            } else {
                radius
            };
            (
                (radial * r).extend(v),
                radial.extend(-self.slope).normalize(),
                v,
            )
        } else {
            (
                (self.radii * radial).extend(v),
                (radial / self.radii).normalize().extend(0.0),
                v,
            )
        }
    }

    fn strip(
        &self,
        surface: &mut Surface<'_>,
        u: DVec2,
        lo: DVec2,
        hi: DVec2,
        column: &mut Vec<u32>,
    ) -> Result<()> {
        let width = self.divisions(u.y - u.x)?;
        let height = if self.minor > 0.0 {
            self.divisions((hi - lo).abs().max_element())?
        } else {
            1
        };
        if surface.vertex_count + (width + 1) * (height + 1)
            > (512 << 20) / size_of::<crate::schema::Vertex>()
        {
            return Err(Error::Capacity);
        }
        column.resize(height + 1, 0);
        for i in 0..=width {
            let t = i as f64 / width as f64;
            let angle = interpolate(u, t);
            let radial = direction(angle);
            let range = DVec2::new(interpolate(lo, t), interpolate(hi, t));
            let mut previous = 0;
            for (j, last) in column.iter_mut().enumerate() {
                let v = interpolate(range, j as f64 / height as f64);
                let (point, normal, uv) = self.sample(radial, v);
                let index =
                    surface.vertex(point.as_vec3(), (normal * self.outward).as_vec3(), u32::MAX)?;
                if let super::Output::Fixed(block, _) = &mut surface.output
                    && let Some(vertex) = block.vertices.get_mut((index - surface.base) as usize)
                {
                    vertex.uv = [(angle / TAU) as f32, uv as f32];
                }
                if i != 0 && j != 0 {
                    surface.oriented_triangle(previous, index - 1, index)?;
                    surface.oriented_triangle(previous, index, *last)?;
                }
                previous = std::mem::replace(last, index);
            }
        }
        Ok(())
    }
}

fn direction(angle: f64) -> DVec2 {
    let (s, c) = angle.sin_cos();
    let snap = |x: f64| if x.abs() < 1e-12 { 0.0 } else { x };
    DVec2::new(snap(c), snap(s))
}

fn interpolate(range: DVec2, t: f64) -> f64 {
    range.x * (1.0 - t) + range.y * t
}

struct Segment {
    left: DVec2,
    right: DVec2,
}

impl Segment {
    fn limits(&self, u: DVec2) -> DVec2 {
        let t = (u - self.left.x) / (self.right.x - self.left.x);
        self.left.y * (DVec2::ONE - t) + self.right.y * t
    }
}

pub fn generate(
    [contours, counts, header]: [&[u8]; 3],
    vertices: &mut [u8],
    indices: &mut [u8],
) -> Result<usize> {
    super::generate(header, vertices, indices, |surface, settings| {
        let profile = Profile::parse(settings)?;
        let mut points = read::<[f64; 2]>(contours)?;
        let mut segments = Vec::new();
        let mut cuts = Vec::with_capacity(points.len());
        for &size in read::<u32>(counts)? {
            let (loop_points, rest) = points
                .split_at_checked(size as usize)
                .ok_or(Error::Layout)?;
            if size < 3 {
                return Err(Error::Input);
            }
            points = rest;
            let mut a = DVec2::from_array(loop_points[size as usize - 1]);
            for &p in loop_points {
                let b = DVec2::from_array(p);
                if !b.is_finite() {
                    return Err(Error::Input);
                }
                cuts.push(b.x);
                if a.x != b.x {
                    let (left, right) = if a.x < b.x { (a, b) } else { (b, a) };
                    segments.push(Segment { left, right });
                }
                a = b;
            }
        }
        if !points.is_empty() || segments.len() < 2 {
            return Err(Error::Layout);
        }
        cuts.sort_unstable_by(f64::total_cmp);
        cuts.dedup();
        segments.sort_unstable_by(|a, b| a.left.x.total_cmp(&b.left.x));
        let mut pending = segments.iter().peekable();
        let mut active = Vec::<&Segment>::new();
        let mut spans = Vec::new();
        let mut column = Vec::new();
        for &pair in cuts.array_windows::<2>() {
            let u = DVec2::from_array(pair);
            active.retain(|edge| edge.right.x > u.x);
            while let Some(edge) = pending.next_if(|edge| edge.left.x <= u.x) {
                active.push(edge);
            }
            spans.clear();
            spans.extend(active.iter().map(|edge| edge.limits(u)));
            spans.sort_unstable_by(|a, b| a.element_sum().total_cmp(&b.element_sum()));
            if !spans.len().is_multiple_of(2) {
                return Err(Error::Input);
            }
            for &[lo, hi] in spans.as_chunks::<2>().0 {
                profile.strip(surface, u, lo, hi, &mut column)?;
            }
        }
        Ok(())
    })
}
