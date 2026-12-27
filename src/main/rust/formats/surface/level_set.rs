use super::{Surface, clip::Clip, program::Program};
use crate::formats::workers::Helpers;
use crate::schema::{Error, Result, read};
use glam::{Vec3, Vec4};
use std::{ops::Range, sync::mpsc::sync_channel, thread};

struct Domain {
    lower: Vec3,
    upper: Vec3,
    boundary: Option<Clip>,
    step: Vec3,
    dimensions: [usize; 3],
}

impl Domain {
    fn from_mesh(bytes: &[u8], bbox: bool, feature: f32) -> Result<Self> {
        let mut lower = Vec3::splat(f32::INFINITY);
        let mut upper = Vec3::splat(f32::NEG_INFINITY);
        for &p in read::<[f32; 3]>(bytes)? {
            let xyz = Vec3::from_array(p);
            if !xyz.is_finite() {
                return Err(Error::Input);
            }
            lower = lower.min(xyz);
            upper = upper.max(xyz);
        }
        let extent = upper - lower;
        if !extent.is_finite()
            || extent.min_element() <= 0.0
            || feature < 0.0
            || !feature.is_finite()
        {
            return Err(Error::Input);
        }
        let longest = extent.max_element();
        let resolution = if feature > 0.0 {
            (longest * 3.0 / feature).clamp(32.0, 240.0)
        } else {
            160.0
        };
        let shape = (extent / longest * resolution).ceil().max(Vec3::splat(4.0));
        Ok(Self {
            lower,
            upper,
            step: extent / shape,
            dimensions: shape.to_array().map(|a| a as usize + 2),
            boundary: if bbox {
                None
            } else {
                Some(Clip::parse(bytes, 1)?)
            },
        })
    }

    fn distance(&self, point: Vec3) -> f32 {
        let bbox = (self.lower - point).max(point - self.upper).max_element();
        if let Some(boundary) = &self.boundary {
            bbox.max(boundary.distance(point))
        } else {
            bbox
        }
    }

    fn sample_plane(&self, program: &mut Program<'_>, z: usize, plane: &mut [f32]) {
        let [width, _, _] = self.dimensions;
        let origin = self.lower - self.step * 0.5;
        let lanes = Vec4::new(0.0, 1.0, 2.0, 3.0);
        let pz = origin.z + self.step.z * z as f32;
        for (y, row) in plane.chunks_exact_mut(width).enumerate() {
            let py = origin.y + self.step.y * y as f32;
            let yz = (self.lower.y - py)
                .max(py - self.upper.y)
                .max((self.lower.z - pz).max(pz - self.upper.z));
            for (x, group) in row.chunks_mut(4).enumerate() {
                let px = (lanes + (x * 4) as f32) * self.step.x + origin.x;
                let field = program.eval(px, Vec4::splat(py), Vec4::splat(pz));
                if self.boundary.is_some() {
                    for (k, value) in group.iter_mut().enumerate() {
                        *value = field[k].max(self.distance(Vec3::new(px[k], py, pz)));
                    }
                } else {
                    let bounds = (Vec4::splat(self.lower.x) - px)
                        .max(px - self.upper.x)
                        .max(Vec4::splat(yz));
                    group.copy_from_slice(&field.max(bounds).to_array()[..group.len()]);
                }
            }
        }
    }

    fn scan(&self, program: &Program<'_>, layers: Range<usize>) -> Vec<Cell> {
        let mut program = program.clone();
        let [width, height, _] = self.dimensions;
        let size = width * height;
        let mut near = vec![0.; size];
        let mut far = vec![0.; size];
        self.sample_plane(&mut program, layers.start, &mut near);
        let mut cells = Vec::new();
        for z in layers {
            self.sample_plane(&mut program, z + 1, &mut far);
            for y in 0..height - 1 {
                for x in 0..width - 1 {
                    let i = y * width + x;
                    let field = [
                        near[i],
                        near[i + 1],
                        near[i + width],
                        near[i + width + 1],
                        far[i],
                        far[i + 1],
                        far[i + width],
                        far[i + width + 1],
                    ];
                    let sign = field[0] < 0.;
                    if field[1..].iter().all(|&v| (v < 0.) == sign) {
                        continue;
                    }
                    let (local, normal) = crossing(&field);
                    let origin =
                        self.lower + self.step * (Vec3::new(x as f32, y as f32, z as f32) - 0.5);
                    let (point, normal) =
                        self.refine(local, origin, normal / self.step, &field, &mut program);
                    let edges = std::array::from_fn(|axis| (field[1 << axis] < 0.) != sign);
                    cells.push(Cell {
                        index: (z * size + i) as u32,
                        point,
                        normal,
                        edges,
                        sign,
                    });
                }
            }
            std::mem::swap(&mut near, &mut far);
        }
        cells
    }

    fn refine(
        &self,
        local: Vec3,
        origin: Vec3,
        normal: Vec3,
        field: &[f32; 8],
        program: &mut Program<'_>,
    ) -> (Vec3, Vec3) {
        let point = origin + self.step * local;
        let h = self.step * 0.002;
        let v = program.eval(
            Vec4::splat(point.x) + Vec4::X * h.x,
            Vec4::splat(point.y) + Vec4::Y * h.y,
            Vec4::splat(point.z) + Vec4::Z * h.z,
        );
        let d = v.w.max(self.distance(point));
        let gradient = (Vec3::new(
            v.x.max(self.distance(point + Vec3::X * h.x)),
            v.y.max(self.distance(point + Vec3::Y * h.y)),
            v.z.max(self.distance(point + Vec3::Z * h.z)),
        ) - d)
            / h;
        let norm = gradient.length_squared();
        let low = origin.max(self.lower);
        let high = (origin + self.step).min(self.upper);
        if norm > 0.0 && norm.is_finite() {
            let delta = gradient * (d / norm);
            if delta.is_finite() {
                let candidate = (point - delta).clamp(low, high);
                let mut evaluate = |p: Vec3| {
                    program
                        .eval(Vec4::splat(p.x), Vec4::splat(p.y), Vec4::splat(p.z))
                        .x
                        .max(self.distance(p))
                };
                let residual = evaluate(candidate);
                let direction = gradient.normalize();
                if residual.abs() <= self.step.max_element() * 0.0001 {
                    return (candidate, direction);
                }
                let closest = field
                    .iter()
                    .enumerate()
                    .filter(|(_, value)| (**value < 0.0) != (residual < 0.0))
                    .map(|(index, _)| origin + self.step * corner(index))
                    .min_by(|a, b| {
                        a.distance_squared(candidate)
                            .total_cmp(&b.distance_squared(candidate))
                    });
                if let Some(mut other) = closest {
                    let mut current = candidate;
                    for _ in 0..16 {
                        let mid = (current + other) * 0.5;
                        if (evaluate(mid) < 0.0) == (residual < 0.0) {
                            current = mid;
                        } else {
                            other = mid;
                        }
                    }
                    return (current.clamp(low, high), direction);
                }
                return (candidate, direction);
            }
        }
        (point.clamp(low, high), normal.normalize_or_zero())
    }
}

fn corner(index: usize) -> Vec3 {
    Vec3::new(
        (index & 1) as f32,
        ((index >> 1) & 1) as f32,
        (index >> 2) as f32,
    )
}

fn crossing(field: &[f32; 8]) -> (Vec3, Vec3) {
    let mut sum = Vec3::ZERO;
    let mut count = 0;
    let mut normal = Vec3::ZERO;
    for axis in 0..3 {
        let bit = 1 << axis;
        for i in 0..8 {
            if i & bit != 0 {
                continue;
            }
            let a = field[i];
            let b = field[i | bit];
            normal[axis] += b - a;
            if (a < 0.0) != (b < 0.0) {
                let mut point = corner(i);
                point[axis] = a / (a - b);
                sum += point;
                count += 1;
            }
        }
    }
    (sum / count as f32, normal)
}

struct Cell {
    point: Vec3,
    normal: Vec3,
    index: u32,
    edges: [bool; 3],
    sign: bool,
}

struct Mesh<'a, 'b> {
    surface: &'a mut Surface<'b>,
    color: u32,
    stride: [usize; 3],
    ids: Vec<u32>,
}

impl Mesh<'_, '_> {
    fn emit(&mut self, cells: Vec<Cell>) -> Result<()> {
        let size = self.ids.len();
        for cell in cells {
            let id = self.surface.vertex(cell.point, cell.normal, self.color)?;
            let index = cell.index as usize;
            self.ids[index % size] = id;
            for (axis, crossed) in cell.edges.into_iter().enumerate() {
                if !crossed {
                    continue;
                }
                let u = self.stride[(axis + 1) % 3];
                let v = self.stride[(axis + 2) % 3];
                if index < u + v {
                    return Err(Error::Input);
                }
                let b = self.ids[(index - u) % size];
                let c = self.ids[(index - u - v) % size];
                let d = self.ids[(index - v) % size];
                if b == u32::MAX || c == u32::MAX || d == u32::MAX {
                    return Err(Error::Input);
                }
                let (b, d) = if cell.sign { (b, d) } else { (d, b) };
                self.surface.quad(id, b, c, d)?;
            }
        }
        Ok(())
    }
}

fn extract(
    domain: &Domain,
    program: &Program<'_>,
    color: u32,
    surface: &mut Surface<'_>,
) -> Result<()> {
    let [width, height, depth] = domain.dimensions;
    let size = width * height;
    let mut mesh = Mesh {
        surface,
        color,
        stride: [1, width, size],
        ids: vec![u32::MAX; size * 2],
    };
    let layers = depth - 1;
    let workers = (size * layers / (64 << 10)).clamp(1, 8).min(layers);
    let helpers = Helpers::claim(workers - 1);
    let count = helpers.count();
    let max_layers = ((1 << 20) / (size * count)).max(1);
    let rounds = layers.div_ceil(max_layers * count);
    let chunk = layers.div_ceil(rounds * count);
    let span = |z: usize| z..layers.min(z + chunk);
    thread::scope(|scope| {
        let mut jobs = Vec::with_capacity(count);
        jobs.push(None);
        for worker in 1..count {
            let (send, recv) = sync_channel(0);
            let task = thread::Builder::new().spawn_scoped(scope, move || {
                for z in (worker * chunk..layers).step_by(chunk * count) {
                    if send.send(domain.scan(program, span(z))).is_err() {
                        break;
                    }
                }
            });
            jobs.push(task.ok().map(|_| recv));
        }
        for (z, job) in (0..layers).step_by(chunk).zip(jobs.iter().cycle()) {
            let cells = match job {
                Some(recv) => recv.recv().map_err(|_| Error::Input)?,
                None => domain.scan(program, span(z)),
            };
            mesh.emit(cells)?;
        }
        Ok(())
    })
}

pub(crate) fn generate(
    surface: &mut Surface<'_>,
    code: &[[u32; 5]],
    domain: &[[f32; 3]],
    settings: [u32; 5],
) -> Result<()> {
    let [slot, bbox, color, feature, fallback] = settings;
    let domain = Domain::from_mesh(
        bytemuck::cast_slice(domain),
        bbox != 0,
        f32::from_bits(feature),
    )?;
    let program = Program::new(bytemuck::cast_slice(code), slot, f32::from_bits(fallback))?;
    extract(&domain, &program, color, surface)
}
