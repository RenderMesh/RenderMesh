use crate::schema::{Error, Result, Vertex};
use glam::Vec3;

struct Grid<'a> {
    vertices: &'a [Vertex],
    samples: &'a [u32],
    columns: usize,
}

impl Grid<'_> {
    fn position(&self, index: u32) -> Vec3 {
        Vec3::from_array(self.vertices[index as usize - 1].position)
    }

    fn distance(&self, a: u32, b: u32) -> f32 {
        if a == 0 || b == 0 {
            return f32::INFINITY;
        }
        self.position(a).distance_squared(self.position(b))
    }

    fn edge_limit(&self) -> f32 {
        let mut lengths = Vec::new();
        for (i, &a) in self.samples.iter().enumerate() {
            if a == 0 {
                continue;
            }
            for next in [i + 1, i + self.columns] {
                if next == i + 1 && next.is_multiple_of(self.columns) {
                    continue;
                }
                if let Some(&b) = self.samples.get(next) {
                    let distance = self.distance(a, b);
                    if distance.is_finite() && distance > 0.0 {
                        lengths.push(distance.sqrt());
                    }
                }
            }
        }
        if lengths.len() < 4 {
            return f32::INFINITY;
        }
        let quartile = lengths.len() / 4;
        let (lower, high, _) = lengths.select_nth_unstable_by(3 * quartile, f32::total_cmp);
        let low = *lower.select_nth_unstable_by(quartile, f32::total_cmp).1;
        let limit = *high + 3.0 * (*high - low);
        2.0 * limit * limit
    }
}

pub fn reconstruct(
    rows: usize,
    columns: usize,
    samples: &[u32],
    vertices: &mut [Vertex],
    indices: &mut Vec<u32>,
) -> Result<u32> {
    if rows < 2
        || columns < 2
        || rows.checked_mul(columns) != Some(samples.len())
        || samples.iter().any(|&index| index as usize > vertices.len())
    {
        return Err(Error::Input);
    }
    let grid = Grid {
        vertices,
        samples,
        columns,
    };
    let limit = grid.edge_limit();
    if (rows - 1) * (columns - 1) > i32::MAX as usize / 24 {
        return Err(Error::Capacity);
    }
    indices
        .try_reserve((rows - 1) * (columns - 1) * 6)
        .map_err(|_| Error::Capacity)?;
    let mut sums = vec![Vec3::ZERO; vertices.len()];
    let mut emit = |a: u32, b: u32, c: u32| -> Result<()> {
        if a == 0 || b == 0 || c == 0 {
            return Ok(());
        }
        let p = grid.position(a);
        let u = grid.position(b) - p;
        let v = grid.position(c) - p;
        if u.length_squared()
            .max(v.length_squared())
            .max((u - v).length_squared())
            > limit
        {
            return Ok(());
        }
        let normal = u.cross(v);
        if !normal.is_finite() || normal.length_squared() == 0.0 {
            return Ok(());
        }
        let face = [a - 1, b - 1, c - 1];
        indices.extend_from_slice(&face);
        for &index in face.iter() {
            sums[index as usize] += normal;
        }
        Ok(())
    };
    for row in 1..rows {
        let below = &samples[row * columns..];
        let above = &samples[(row - 1) * columns..];
        for col in 1..columns {
            let (a, b, c, d) = (above[col - 1], above[col], below[col], below[col - 1]);
            if grid.distance(a, c) <= grid.distance(b, d) {
                emit(a, b, c)?;
                emit(a, c, d)?;
            } else {
                emit(a, b, d)?;
                emit(b, c, d)?;
            }
        }
    }
    let mut filled = 0;
    for (vertex, sum) in vertices.iter_mut().zip(sums) {
        if vertex.normal == [0; 4]
            && let Some(n) = sum.try_normalize()
        {
            let [x, y, z] = n.to_array().map(|v| (v * 127.0).round() as i8);
            vertex.normal = [x, y, z, 0];
            filled += 1;
        }
    }
    Ok(filled)
}
