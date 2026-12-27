use crate::formats::transform::{Transform, length_squared};
use crate::formats::vertices::{color, snorm};
use crate::schema::{Error, Result, Vertex, read};
use glam::{Mat4, Vec3};

#[derive(Clone, Copy)]
pub(super) struct Source<'a> {
    pub slot: usize,
    pub count: usize,
    start: usize,
    step: usize,
    columns: [u32; 4],
    values: &'a [f32],
}

impl<'a> Source<'a> {
    fn new(
        [slot, count, start, step, x, y, z, w]: [u32; 8],
        bytes: &'a [u8],
        stride: u32,
    ) -> Result<Self> {
        let columns = [x, y, z, w];
        let values = read::<f32>(bytes)?;
        let width = columns
            .iter()
            .filter(|&&i| i != u32::MAX)
            .max()
            .map_or(0, |i| i + 1);
        if slot >= stride
            || step == 0
            || width > step
            || start as usize > values.len()
            || count > 0
                && u64::from(count - 1) * u64::from(step) + u64::from(width)
                    > (values.len() - start as usize) as u64
        {
            return Err(Error::Input);
        }
        Ok(Self {
            slot: slot as usize,
            count: count as usize,
            start: start as usize,
            step: step as usize,
            columns,
            values,
        })
    }

    fn value(self, row: usize, axis: usize) -> f32 {
        let column = self.columns[axis];
        if column == u32::MAX {
            return 0.0;
        }
        self.values[self.start + row * self.step + column as usize]
    }

    fn xyz(self, row: usize) -> [f32; 3] {
        [self.value(row, 0), self.value(row, 1), self.value(row, 2)]
    }
}

struct Projection {
    lower: Vec3,
    size: Vec3,
    axes: [usize; 2],
}

impl Projection {
    fn new(source: Source<'_>) -> Self {
        let mut lower = Vec3::splat(f32::INFINITY);
        let mut upper = Vec3::splat(f32::NEG_INFINITY);
        for row in 0..source.count {
            let point = Vec3::from_array(source.xyz(row));
            lower = lower.min(point);
            upper = upper.max(point);
        }
        let size = upper - lower;
        let mut axes = [0, 1, 2];
        axes.sort_by(|&i, &j| size[j].total_cmp(&size[i]));
        axes[..2].sort_unstable();
        Self {
            lower,
            size,
            axes: [axes[0], axes[1]],
        }
    }

    fn uv(&self, position: [f32; 3]) -> [f32; 2] {
        let [u, v] = self.axes.map(|axis| {
            if self.size[axis] > 0.0 {
                (position[axis] - self.lower[axis]) / self.size[axis]
            } else {
                0.0
            }
        });
        [u, 1.0 - v]
    }
}

pub(super) struct Attributes<'a> {
    sources: [Option<Source<'a>>; 4],
    position: Source<'a>,
    projection: Option<Projection>,
    pub transform: Transform,
}

impl<'a> Attributes<'a> {
    pub fn new(
        data: [&'a [u8]; 4],
        fields: &[[u32; 8]; 4],
        stride: u32,
        matrix: Mat4,
        orthogonal: bool,
    ) -> Result<Self> {
        let mut sources = [None; 4];
        for ((source, bytes), &field) in sources.iter_mut().zip(data).zip(fields) {
            if field[0] != u32::MAX {
                *source = Some(Source::new(field, bytes, stride)?);
            }
        }
        Ok(Self {
            position: sources[0].ok_or(Error::Layout)?,
            sources,
            projection: None,
            transform: Transform::new(matrix, orthogonal),
        })
    }

    pub fn projected(&self) -> bool {
        self.projection.is_some()
    }
    pub fn count(&self) -> usize {
        self.position.count
    }
    pub fn slots(&self) -> [Option<usize>; 4] {
        self.sources.map(|s| s.map(|v| v.slot))
    }

    pub fn vertex(&mut self, key: [u32; 4]) -> Result<Vertex> {
        let [p, n, t, c] = key.map(|i| i as usize);
        if p >= self.position.count {
            return Err(Error::Input);
        }
        let point = self.position.xyz(p);
        let position = self.transform.point(point).to_array();
        let normal = if let Some(source) = self.sources[1].filter(|s| n < s.count) {
            let direction = self.transform.normal(source.xyz(n));
            let squared = length_squared(direction);
            if direction.is_finite() && squared > 0.0 {
                snorm(direction * squared.sqrt().recip(), 0.0)
            } else {
                [0; 4]
            }
        } else {
            [0; 4]
        };
        let uv = if let Some(source) = self.sources[2] {
            if let Some(value) = (t < source.count)
                .then(|| [source.value(t, 0), 1.0 - source.value(t, 1)])
                .filter(|v| v[0].is_finite() && v[1].is_finite())
            {
                value
            } else {
                self.projection
                    .get_or_insert_with(|| Projection::new(self.position))
                    .uv(point)
            }
        } else {
            [0.0; 2]
        };
        let color = if let Some(source) = self.sources[3] {
            if c >= source.count {
                return Err(Error::Input);
            }
            let [r, g, b] = source.xyz(c);
            color([
                r,
                g,
                b,
                if source.columns[3] == u32::MAX {
                    1.0
                } else {
                    source.value(c, 3)
                },
            ])
        } else {
            u32::MAX
        };
        Ok(Vertex {
            position,
            normal,
            uv,
            color,
        })
    }
}
