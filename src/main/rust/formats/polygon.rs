use crate::schema::{Error, Result, Vertex};
use glam::{DVec2, DVec3};
use std::collections::VecDeque;

pub fn size(ids: &[u32]) -> usize {
    ids.len() - usize::from(ids.len() > 3 && ids.first() == ids.last())
}

pub fn emit(vertices: &[Vertex], ids: &[u32], mut triangle: impl FnMut([u32; 3])) -> Result<DVec3> {
    let n = ids.len();
    if n < 3 || ids.iter().any(|&i| i as usize >= vertices.len()) {
        return Err(Error::Input);
    }
    let position = |i: usize| DVec3::from_array(vertices[ids[i] as usize].position.map(f64::from));
    let mut normal = DVec3::ZERO;
    let mut a = position(n - 1);
    for i in 0..n {
        let b = position(i);
        normal.x += (a.y - b.y) * (a.z + b.z);
        normal.y += (a.z - b.z) * (a.x + b.x);
        normal.z += (a.x - b.x) * (a.y + b.y);
        a = b;
    }
    if !normal.is_finite() {
        return Err(Error::Input);
    }
    if n == 3 {
        triangle([ids[0], ids[1], ids[2]]);
        return Ok(normal);
    }
    let axis = normal.abs().max_position();
    if normal[axis] == 0.0 {
        return Ok(normal);
    }
    let u = (axis + 1) % 3;
    let v = (axis + 2) % 3;
    let sign = normal[axis].signum();
    let point = |i: usize| {
        let p = position(i);
        DVec2::new(p[u], p[v] * sign)
    };
    let cross = |a: DVec2, b: DVec2, c: DVec2| (b - a).perp_dot(c - a);
    let mut first = point(n - 2);
    let mut second = point(n - 1);
    let convex = (0..n).all(|i| {
        let third = point(i);
        let turn = cross(first, second, third);
        first = second;
        second = third;
        turn >= 0.0
    });
    if convex {
        for edge in ids[1..].windows(2) {
            triangle([ids[0], edge[0], edge[1]]);
        }
        return Ok(normal);
    }
    let mut ring: VecDeque<_> = ids
        .iter()
        .enumerate()
        .map(|(i, &id)| Corner {
            id,
            p: point(i),
            leaf: 0,
        })
        .collect();
    let mut tree = Bounds::build(&mut ring);
    while ring.len() > 3 {
        let n = ring.len();
        let ear = (0..n)
            .find(|&i| {
                let a = ring[(i + n - 1) % n].p;
                let b = ring[i].p;
                let c = ring[(i + 1) % n].p;
                if cross(a, b, c) < 0.0 {
                    return false;
                }
                if tree.is_empty() {
                    return !ring.iter().any(|&Corner { p, .. }| {
                        p != a
                            && p != b
                            && p != c
                            && cross(a, b, p) >= 0.0
                            && cross(b, c, p) >= 0.0
                            && cross(c, a, p) >= 0.0
                    });
                }
                !blocked(&tree, 1, a, b, c)
            })
            .ok_or(Error::Input)?;
        triangle([
            ring[(ear + n - 1) % n].id,
            ring[ear].id,
            ring[(ear + 1) % n].id,
        ]);
        Bounds::remove(&mut tree, ring.remove(ear).unwrap().leaf);
    }
    triangle([ring[0].id, ring[1].id, ring[2].id]);
    Ok(normal)
}

#[derive(Clone, Copy)]
struct Corner {
    id: u32,
    p: DVec2,
    leaf: usize,
}

#[derive(Clone, Copy, PartialEq)]
struct Bounds(DVec2, DVec2);

impl Bounds {
    const EMPTY: Self = Self(DVec2::INFINITY, DVec2::NEG_INFINITY);

    fn build(ring: &mut VecDeque<Corner>) -> Vec<Self> {
        let n = ring.len();
        const LINEAR_LIMIT: usize = 256;
        if n <= LINEAR_LIMIT {
            return vec![];
        }
        let mut tree = vec![Self::EMPTY; 2 * n];
        let mut leaves = n..2 * n;
        let mut a = ring[n - 1].p;
        for i in 0..n {
            let b = ring[i].p;
            let c = ring[(i + 1) % n].p;
            let leaf = if (b - a).perp_dot(c - a) < 0.0 {
                leaves.next_back()
            } else {
                leaves.next()
            }
            .unwrap();
            ring[i].leaf = leaf;
            tree[leaf] = Self(b, b);
            a = b;
        }
        for i in (1..n).rev() {
            tree[i] = tree[2 * i].join(tree[2 * i + 1]);
        }
        tree
    }

    fn remove(tree: &mut [Self], mut i: usize) {
        if i == 0 {
            return;
        }
        tree[i] = Self::EMPTY;
        while i > 1 {
            i /= 2;
            let next = tree[2 * i].join(tree[2 * i + 1]);
            if tree[i] == next {
                break;
            }
            tree[i] = next;
        }
    }

    fn join(self, other: Self) -> Self {
        Self(self.0.min(other.0), self.1.max(other.1))
    }

    fn outside(self, a: DVec2, b: DVec2) -> bool {
        let dir = b - a;
        let p = DVec2::new(
            if dir.y > 0. { self.0.x } else { self.1.x },
            if dir.x < 0. { self.0.y } else { self.1.y },
        );
        dir.perp_dot(p - a) < 0.
    }
}

fn blocked(tree: &[Bounds], i: usize, a: DVec2, b: DVec2, c: DVec2) -> bool {
    let bounds = tree[i];
    if bounds.0.x > bounds.1.x
        || bounds.outside(a, b)
        || bounds.outside(b, c)
        || bounds.outside(c, a)
    {
        return false;
    }
    if bounds.0 == bounds.1 {
        return bounds.0 != a && bounds.0 != b && bounds.0 != c;
    }
    blocked(tree, i * 2, a, b, c) || blocked(tree, i * 2 + 1, a, b, c)
}

pub fn triangulate(input: &[u8], face: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let vertices = crate::schema::read(input)?;
    let ids = crate::schema::read(face)?;
    let triangles = crate::schema::write::<[u32; 3]>(output)?;
    if ids.len().checked_sub(2) != Some(triangles.len()) {
        return Err(Error::Capacity);
    }
    let mut count = 0;
    emit(vertices, ids, |tri| {
        triangles[count] = tri;
        count += 1;
    })?;
    Ok(count * 3)
}

#[cfg(test)]
mod tests {
    use super::*;
    use bytemuck::Zeroable;

    #[test]
    fn ears_preserve_winding_boundary_and_area_on_all_projection_planes() {
        use std::collections::BTreeMap;
        for n in [
            4, 7, 31, 63, 64, 65, 66, 101, 128, 255, 256, 257, 258, 511, 512, 513,
        ] {
            let mut points = vec![[0i32, 0], [n - 3, 0]];
            points.extend((0..n - 2).rev().map(|x| [x, 2 + (x * x + 3 * x) % 11]));
            let det = |i: u32, j: u32| {
                let [x, y] = points[i as usize];
                let [u, v] = points[j as usize];
                x * v - y * u
            };
            let mut ids: Vec<_> = (0..n as u32).collect();
            for axis in 0..3 {
                let vertices: Vec<_> = points
                    .iter()
                    .map(|&[x, y]| {
                        let mut v = Vertex::zeroed();
                        v.position[(axis + 1) % 3] = x as f32;
                        v.position[(axis + 2) % 3] = y as f32;
                        v
                    })
                    .collect();
                for shift in [0, 1, 2, n / 2, n - 1] {
                    ids.rotate_left(shift as usize);
                    for _ in 0..2 {
                        ids.reverse();
                        let mut triangles = Vec::new();
                        let normal = emit(&vertices, &ids, |t| triangles.push(t)).unwrap();
                        assert_eq!(triangles.len(), ids.len() - 2);
                        let mut edges = BTreeMap::new();
                        let mut boundary = 0;
                        let mut area = 0;
                        for (&i, &j) in ids.iter().zip(ids.iter().cycle().skip(1)) {
                            boundary += det(i, j);
                            *edges.entry((i, j)).or_insert(0) -= 1;
                        }
                        for [a, b, c] in triangles {
                            let signed = det(a, b) + det(b, c) + det(c, a);
                            assert!(signed == 0 || signed.signum() == boundary.signum());
                            area += signed;
                            for edge in [(a, b), (b, c), (c, a)] {
                                *edges.entry(edge).or_default() += 1;
                            }
                        }
                        assert_eq!(area, boundary);
                        assert_eq!(normal[axis], f64::from(area));
                        for (&(a, b), &count) in &edges {
                            assert_eq!(count, edges.get(&(b, a)).copied().unwrap_or_default());
                        }
                    }
                }
            }
        }
    }

    #[test]
    fn non_finite_positions_are_rejected_before_emitting_any_face() {
        let mut points = vec![Vertex::zeroed(); 5];
        for (v, p) in points
            .iter_mut()
            .zip([[0., 0.], [3., 0.], [1., 1.], [3., 3.], [0., 3.]])
        {
            v.position = [p[0], p[1], 0.];
        }
        for count in 3..=5 {
            for i in 0..count {
                let original = points[i];
                for axis in 0..3 {
                    for value in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
                        points[i].position[axis] = value;
                        let mut output = Vec::new();
                        let result = emit(&points, &[0, 1, 2, 3, 4][..count], |t| output.push(t));
                        assert!(matches!(result, Err(Error::Input)) && output.is_empty());
                        points[i] = original;
                    }
                }
            }
        }
    }
}
