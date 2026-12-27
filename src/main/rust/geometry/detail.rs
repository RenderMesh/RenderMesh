use crate::schema::{Error, Result, Vertex, read, write};
use meshopt::{SimplifyOptions, VertexDataAdapter};
use std::collections::HashMap;

use super::{Corner, Layout, Part};

struct Geometry {
    positions: Vec<[f32; 3]>,
    attributes: Vec<[f32; 5]>,
    locked: Vec<bool>,
}

impl Geometry {
    fn points(&self) -> Result<VertexDataAdapter<'_>> {
        VertexDataAdapter::new(bytemuck::cast_slice(&self.positions), 12, 0)
            .map_err(|_| Error::Layout)
    }

    fn simplify(&self, source: &[u32], extent: f32) -> Result<(Vec<u32>, f32)> {
        let mut deviation = 0.0;
        let mut result = meshopt::simplify_with_attributes_and_locks(
            source,
            &self.points()?,
            bytemuck::cast_slice(&self.attributes),
            &[0.08, 0.08, 0.08, 0.2, 0.2],
            20,
            &self.locked,
            source.len() / 9 * 3,
            extent * 0.001,
            SimplifyOptions::LockBorder | SimplifyOptions::ErrorAbsolute,
            Some(&mut deviation),
        );
        if !result.is_empty() && result.len() < source.len() && deviation.is_finite() {
            meshopt::optimize_vertex_cache_in_place(&mut result, self.positions.len());
            Ok((result, deviation))
        } else {
            Ok((Vec::new(), 0.0))
        }
    }
}

struct Domain {
    extrema: [u32; 6],
    wedge: Vec<u32>,
    local: Vec<u32>,
}

impl Domain {
    fn new(mesh: &mut Geometry) -> Self {
        let positions = &mesh.positions;
        let mut extrema = [0; 6];
        let mut primary = HashMap::with_capacity(positions.len());
        let mut wedge: Vec<_> = (0..positions.len() as u32).collect();
        for (index, &position) in positions.iter().enumerate() {
            let id = index as u32;
            for axis in 0..3 {
                if position[axis] < positions[extrema[axis] as usize][axis] {
                    extrema[axis] = id;
                }
                if position[axis] > positions[extrema[axis + 3] as usize][axis] {
                    extrema[axis + 3] = id;
                }
            }
            let key = position.map(|v| if v == 0.0 { 0 } else { v.to_bits() });
            let first = *primary.entry(key).or_insert(index);
            if first != index {
                let second = wedge[first] as usize;
                if second == first {
                    wedge[first] = id;
                } else {
                    mesh.locked[first] = true;
                    mesh.locked[second] = true;
                    mesh.locked[index] = true;
                }
                wedge[index] = first as u32;
            }
        }
        Self {
            extrema,
            wedge,
            local: vec![u32::MAX; positions.len()],
        }
    }

    fn simplify(
        &mut self,
        mesh: &Geometry,
        source: &[u32],
        extent: f32,
    ) -> Result<(Vec<u32>, f32)> {
        let mut ids = Vec::from(self.extrema);
        for &id in source {
            let index = id as usize;
            if self.local[index] == u32::MAX {
                self.local[index] = 0;
                ids.push(id);
                if self.wedge[index] != id {
                    ids.push(self.wedge[index]);
                }
            }
        }
        ids.sort_unstable();
        ids.dedup();
        for (local, &id) in ids.iter().enumerate() {
            self.local[id as usize] = local as u32;
        }
        let subset = Geometry {
            positions: ids.iter().map(|&i| mesh.positions[i as usize]).collect(),
            attributes: ids.iter().map(|&i| mesh.attributes[i as usize]).collect(),
            locked: ids.iter().map(|&i| mesh.locked[i as usize]).collect(),
        };
        let indices: Vec<_> = source.iter().map(|&id| self.local[id as usize]).collect();
        for &id in &ids {
            self.local[id as usize] = u32::MAX;
        }
        let (mut result, deviation) = subset.simplify(&indices, extent)?;
        for index in &mut result {
            *index = ids[*index as usize];
        }
        Ok((result, deviation))
    }
}

pub fn reduce(
    [vertices, layout, weights, indices, sections]: [&[u8]; 5],
    target: &mut [u8],
) -> Result<usize> {
    let vertices = read::<Vertex>(vertices)?;
    let weights = read::<[u32; 4]>(weights)?;
    let (header, layout) = layout
        .split_at_checked(size_of::<Layout>())
        .ok_or(Error::Layout)?;
    let info = read::<Layout>(header)?[0];
    let parts = info.parts as usize;
    let corners = read::<Corner>(
        layout
            .get(parts * size_of::<Part>()..)
            .ok_or(Error::Layout)?,
    )?;
    let [width, ranges @ ..] = read::<u32>(sections)? else {
        return Err(Error::Layout);
    };
    if weights.len() != vertices.len()
        || corners.is_empty()
        || ranges.is_empty()
        || corners.len() > i32::MAX as usize
    {
        return Err(Error::Layout);
    }
    let (sizes, out) = target
        .split_at_mut_checked(4 * ranges.len())
        .ok_or(Error::Capacity)?;
    let sizes = write::<u32>(sizes)?;
    let mut indices = match width {
        2 => read::<u16>(indices)?
            .iter()
            .copied()
            .map(u32::from)
            .collect::<Vec<_>>(),
        4 => read::<u32>(indices)?.to_vec(),
        _ => return Err(Error::Layout),
    };
    if ranges.iter().map(|&n| n as usize).sum::<usize>() != indices.len()
        || indices.iter().any(|&v| v as usize >= corners.len())
    {
        return Err(Error::Input);
    }
    let mut positions = Vec::with_capacity(corners.len());
    let mut attributes = Vec::with_capacity(corners.len());
    for &corner in corners {
        let v = vertices.get(corner.vertex() as usize).ok_or(Error::Input)?;
        if !v.position.iter().chain(&v.uv).all(|x| x.is_finite()) {
            return Ok(0);
        }
        positions.push(v.position);
        let [x, y, z, _] = v.normal.map(|value| f32::from(value) / 127.0);
        attributes.push([x, y, z, v.uv[0], v.uv[1]]);
    }
    let mut locked = vec![false; corners.len()];
    let binding = |id: u32| {
        let index = corners[id as usize].vertex() as usize;
        let color = if info.flags & Layout::COLORS == 0 {
            0
        } else {
            vertices[index].color
        };
        (weights[index], color, corners[id as usize].tangent >> 24)
    };
    for &[a, b, c] in indices.as_chunks::<3>().0 {
        if binding(a) != binding(b) || binding(a) != binding(c) {
            for id in [a, b, c] {
                locked[id as usize] = true;
            }
        }
    }
    let mut mesh = Geometry {
        positions,
        attributes,
        locked,
    };
    let extent = meshopt::simplify_scale(&mesh.points()?);
    if !extent.is_finite() || extent <= 0.0 {
        return Ok(0);
    }
    const MIN_INDICES: u32 = 3072;
    let mut domain =
        (ranges.iter().filter(|&&n| n >= MIN_INDICES).count() >= 4).then(|| Domain::new(&mut mesh));
    let mut error = 0.0f32;
    let mut offset = 0;
    let mut written = 0;
    for (&range, size) in ranges.iter().zip(sizes) {
        let start = offset;
        let end = start + range as usize;
        let source = &indices[start..end];
        offset = end;
        if !range.is_multiple_of(3) {
            return Err(Error::Layout);
        }
        if range >= MIN_INDICES && !source.iter().all(|&i| mesh.locked[i as usize]) {
            let (simplified, deviation) = match &mut domain {
                Some(domain) => domain.simplify(&mesh, source, extent)?,
                None => mesh.simplify(source, extent)?,
            };
            if !simplified.is_empty() {
                indices[written..written + simplified.len()].copy_from_slice(&simplified);
                *size = simplified.len() as u32;
                written += simplified.len();
                error = error.max(deviation);
                continue;
            }
        }
        if written != start {
            indices.copy_within(start..end, written);
        }
        *size = range;
        written += range as usize;
    }
    if written > indices.len() * 9 / 10 || written > i32::MAX as usize {
        return Ok(0);
    }
    let result = &indices[..written];
    if *width == 2 {
        let dst = write::<u16>(out)?
            .get_mut(..result.len())
            .ok_or(Error::Capacity)?;
        for (word, &index) in dst.iter_mut().zip(result) {
            *word = index as u16;
        }
    } else {
        write::<u32>(out)?
            .get_mut(..result.len())
            .ok_or(Error::Capacity)?
            .copy_from_slice(result);
    }
    Ok(result.len() | ((error.to_bits() as usize) << 32))
}

#[test]
fn section_reduction_matches_whole_mesh_with_seams_and_distant_extrema() {
    let mut source = Vec::new();
    for y in 0..23 {
        for x in 0..23 {
            let i = 24 * y + x + 2;
            source.extend([i, i + 1, i + 24, i + 24, i + 1, i + 25]);
        }
    }
    for copies in 0..4 {
        let mut positions = vec![[-125.0, 0.0, -1.0], [250.0, 25.0, 1.0]];
        for i in 0..576 {
            positions.push([(i % 24) as f32, (i / 24) as f32, (i % 7) as f32 * 0.001]);
        }
        for _ in 0..copies {
            for i in (2..578).step_by(7) {
                let [x, y, _] = positions[i];
                positions.push([x, y, -0.0]);
            }
        }
        let mut mesh = Geometry {
            attributes: positions
                .iter()
                .map(|&[x, y, _]| [0., 0., 1., x * 0.03, y * 0.02])
                .collect(),
            locked: (0..positions.len()).map(|i| i % 41 == 0).collect(),
            positions,
        };
        let extent = meshopt::simplify_scale(&mesh.points().unwrap());
        let (expected, error) = mesh.simplify(&source, extent).unwrap();
        assert!(!expected.is_empty());
        let mut domain = Domain::new(&mut mesh);
        for _ in 0..2 {
            let (result, deviation) = domain.simplify(&mesh, &source, extent).unwrap();
            assert_eq!(result, expected);
            assert_eq!(deviation.to_bits(), error.to_bits());
        }
    }
}
