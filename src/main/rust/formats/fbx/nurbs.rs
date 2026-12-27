use super::{Node, rig::Skin};
use crate::formats::{
    scene::{Scene, Topology},
    transform::{Transform, length_squared},
};
use crate::schema::{Error, Result, Vertex};
use glam::{DVec4, Mat4, Vec3};

struct Curve<'a> {
    points: &'a [[f64; 4]],
    knots: &'a [f64],
    rational: bool,
    tolerance: f32,
    closed: bool,
    work: Vec<DVec4>,
}

impl Curve<'_> {
    fn sample(&mut self, span: usize, t: f64) -> Result<Vec3> {
        let order = self.work.len();
        for (j, out) in self.work.iter_mut().enumerate() {
            let [x, y, z, w] = self.points[(span + 1 - order + j) % self.points.len()];
            let w = if self.rational { w } else { 1. };
            *out = DVec4::new(x * w, y * w, z * w, w);
        }
        for level in 1..order {
            for j in (level..order).rev() {
                let k = span + 1 - order + j;
                let start = self.knots[k];
                let length = self.knots[k + order - level] - start;
                let weight = if length == 0. {
                    0.
                } else {
                    (t - start) / length
                };
                let a = self.work[j - 1];
                self.work[j] = a + (self.work[j] - a) * weight;
            }
        }
        let p = self.work[order - 1];
        if p.w == 0. {
            return Err(Error::Input);
        }
        Ok((p.truncate() / p.w).as_vec3())
    }
}

pub(super) fn emit(node: &Node, scene: &mut Scene, world: Mat4, joint: Option<u32>) -> Result<()> {
    let order = node.require("Order")?.id(0)? as usize;
    let points = node.require("Points")?.doubles()?;
    let (points, tail) = points.as_chunks::<4>();
    let knots = node.require("KnotVector")?.doubles()?;
    if !(2..=64).contains(&order) || points.len() < order || !tail.is_empty() || knots.len() < order
    {
        return Err(Error::Input);
    }
    let extra = match node.get("Form").map_or("Open", |n| n.text(0)) {
        "Open" => 0,
        "Closed" => 1,
        "Periodic" => order - 1,
        _ => return Err(Error::Input),
    };
    let end = knots.len() - order;
    if end != points.len() && end != points.len() + extra
        || !knots.iter().all(|t| t.is_finite())
        || !knots.is_sorted()
        || knots[end] <= knots[order - 1]
    {
        return Err(Error::Input);
    }
    let mut low = Vec3::splat(f32::INFINITY);
    let mut high = -low;
    for p in points {
        let point = DVec4::from_array(*p).truncate().as_vec3();
        low = low.min(point);
        high = high.max(point);
    }
    let tolerance = length_squared(high - low).sqrt() * f32::EPSILON.sqrt();
    let mut curve = Curve {
        points,
        knots: &knots,
        rational: node.get("Rational").map(|n| n.id(0)).transpose()? != Some(0),
        tolerance,
        closed: extra != 0,
        work: vec![DVec4::ZERO; order],
    };
    let start = curve.sample(order - 1, knots[order - 1])?;
    let transform = Transform::new(world, false);
    let vertex = |scene: &mut Scene, p: Vec3| -> Result<u32> {
        let id = scene.push(Vertex {
            position: transform.point(p.to_array()).to_array(),
            color: u32::MAX,
            uv: [0.; 2],
            normal: [0; 4],
        })?;
        Skin::default().emit(scene, 0, id, joint)?;
        Ok(id)
    };
    let first = vertex(scene, start)?;
    let mut last = first;
    let mut previous = start;
    let mut pending = Vec::with_capacity(13);
    for span in order - 1..end {
        let (a, b) = (knots[span], knots[span + 1]);
        if a == b {
            continue;
        }
        let left = curve.sample(span, a)?;
        if length_squared(left - previous).sqrt() > tolerance {
            last = vertex(scene, left)?;
        }
        previous = curve.sample(span, b)?;
        pending.push((a, b, left, previous, 0));
        while let Some((a, b, left, right, depth)) = pending.pop() {
            let mid = (a + b) * 0.5;
            let p = curve.sample(span, mid)?;
            let chord = left + (right - left) * 0.5;
            if depth < 12
                && (length_squared(chord - p).sqrt() > curve.tolerance || depth == 0 && order > 3)
            {
                pending.push((mid, b, p, right, depth + 1));
                pending.push((a, mid, left, p, depth + 1));
            } else {
                let close = curve.closed
                    && b == knots[end]
                    && length_squared(right - start).sqrt() <= tolerance;
                let next = if close { first } else { vertex(scene, right)? };
                if next != last {
                    scene.indexed(Topology::Lines, &[last, next])?;
                }
                last = next;
            }
        }
    }
    Ok(())
}
