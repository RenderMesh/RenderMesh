use glam::Vec3;

pub(super) type Texel = [f32; 4];

const MIN_LIGHTS: usize = 16;
const MAX_CELLS: usize = 65_536;
const MAX_ADDRESS: usize = 1 << f32::MANTISSA_DIGITS;

pub(super) fn capacity(count: usize) -> usize {
    if count < MIN_LIGHTS {
        0
    } else {
        count.min(MAX_CELLS / 4) * 32 + 2
    }
}

struct Grid {
    low: Vec3,
    scale: f32,
    size: [usize; 3],
}

impl Grid {
    fn fit(records: &[Texel], squared: bool, budget: usize) -> Option<Self> {
        let mut low = Vec3::splat(f32::INFINITY);
        let mut high = -low;
        let mut local = 0;
        let mut sum = 0.0;
        for &[x, y, z, r] in records.iter().step_by(4) {
            if r < 0.0 {
                continue;
            }
            let point = Vec3::new(x, y, z);
            if !point.is_finite() || !r.is_finite() || r <= 0.0 {
                return None;
            }
            low = low.min(point);
            high = high.max(point);
            local += 1;
            sum += if squared { r.sqrt() } else { r };
        }
        if local < MIN_LIGHTS || !sum.is_finite() {
            return None;
        }
        let span = high - low;
        let mut width = (sum / local as f32) * (2.0 / 3.0);
        if !span.is_finite() || span.max_element() < width {
            return None;
        }
        width = width.max(span.max_element() * (1.0 / 256.0));
        let limit = MAX_CELLS.min(budget / 2);
        while width.is_normal() && limit >= 2 {
            let scale = width.recip();
            let size = (span * scale)
                .to_array()
                .map(|v| (v.ceil() as usize).max(1));
            if size.iter().product::<usize>() <= limit {
                return Some(Self { low, scale, size });
            }
            width *= 1.25;
        }
        None
    }

    fn visits(&self, bounds: Texel, squared: bool) -> ([usize; 3], [usize; 3]) {
        let limit = self.size.map(|n| n - 1);
        let [x, y, z, r] = bounds;
        if r < 0.0 {
            return ([0; 3], limit);
        }
        let radius = if squared { r.sqrt() } else { r };
        let center = Vec3::new(x, y, z);
        let distance = center - self.low;
        let padding = (distance.abs() + center.abs() + radius) * (8.0 * f32::EPSILON);
        let edge = |v: Vec3| {
            let cell = (v * self.scale).to_array();
            std::array::from_fn(|k| (cell[k] as usize).min(limit[k]))
        };
        (
            edge(distance - radius - padding),
            edge(distance + radius + padding),
        )
    }

    fn rows(
        &self,
        min: [usize; 3],
        max: [usize; 3],
        mut visit: impl FnMut(std::ops::Range<usize>),
    ) {
        for z in min[2]..=max[2] {
            for y in min[1]..=max[1] {
                let offset = (z * self.size[1] + y) * self.size[0];
                visit(offset + min[0]..offset + max[0] + 1);
            }
        }
    }
}

fn build(
    records: &[Texel],
    squared: bool,
    start: usize,
    extra: &mut [Texel],
) -> Option<(Grid, usize)> {
    let grid = Grid::fit(records, squared, extra.len())?;
    let total = grid.size.iter().product();
    let (cells, indices) = extra.split_at_mut(total);
    cells.fill([0.0; 4]);
    let mut references = 0;
    let limit = (total * (records.len() / 4) / 2).min(indices.len() * 4 + 2 * total);
    for &bounds in records.iter().step_by(4) {
        let (min, max) = grid.visits(bounds, squared);
        references += (max[0] - min[0] + 1) * (max[1] - min[1] + 1) * (max[2] - min[2] + 1);
        if references > limit {
            return None;
        }
        grid.rows(min, max, |row| {
            for cell in &mut cells[row] {
                cell[0] += 1.0;
            }
        });
    }
    let mut cursor = 0;
    for cell in &mut *cells {
        let n = cell[0] as usize;
        if n > 2 {
            cell[1] = (start + total + cursor) as f32;
            cursor += (n - 2).div_ceil(4);
        }
        cell[0] = 0.0;
    }
    if cursor > indices.len() || start + total + cursor > MAX_ADDRESS {
        return None;
    }
    for (i, &bounds) in records.iter().step_by(4).enumerate() {
        let (min, max) = grid.visits(bounds, squared);
        let source = (1 + i * 4) as f32;
        grid.rows(min, max, |row| {
            for cell in &mut cells[row] {
                let rank = cell[0] as usize;
                if rank < 2 {
                    cell[rank + 2] = source;
                } else {
                    let first = cell[1] as usize - (start + total);
                    indices[first + (rank - 2) / 4][(rank - 2) % 4] = source;
                }
                cell[0] += 1.0;
            }
        });
    }
    Some((grid, total + cursor))
}

pub(super) fn index(data: &mut [Texel], count: usize, faces: usize, squared: bool) -> usize {
    let head = 1 + 4 * count;
    let plain = head + 4 * faces;
    data[0][0] = count as f32;
    if count < MIN_LIGHTS || plain + 2 >= data.len() || head > MAX_ADDRESS {
        return plain;
    }
    let start = plain + 2;
    let (packed, extra) = data.split_at_mut(start);
    let Some((grid, length)) = build(&packed[1..head], squared, start, extra) else {
        return plain;
    };
    packed[0][0] = -(count as f32);
    packed.copy_within(head..plain, head + 2);
    packed[head] = grid.low.extend(grid.scale).to_array();
    let [x, y, z] = grid.size;
    packed[head + 1] = [x as f32, y as f32, z as f32, start as f32];
    start + length
}
