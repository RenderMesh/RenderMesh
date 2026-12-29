use crate::physics::{dot, squared};
use crate::schema::{Error, Result, read};
use bytemuck::{Pod, Zeroable};
use glam::{DMat3, DVec3};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(crate) struct Volume {
    pub center: DVec3,
    pub radius: f64,
    pub half: DVec3,
    pub reach: f64,
    pub axes: DMat3,
    pub group: u32,
    pub excluded: u32,
}

impl Volume {
    pub fn nearest(&self, point: DVec3) -> DVec3 {
        let offset = self.axes.transpose() * (point - self.center);
        self.axes * offset.clamp(-self.half, self.half) + self.center
    }

    pub fn extent(&self, axis: DVec3) -> f64 {
        self.radius
            + self.half.x * dot(self.axes.x_axis, axis).abs()
            + self.half.y * dot(self.axes.y_axis, axis).abs()
            + self.half.z * dot(self.axes.z_axis, axis).abs()
    }

    pub fn sphere(&self, center: DVec3, radius: f64) -> Option<(DVec3, f64)> {
        let mut normal = center - self.nearest(center);
        let distance = squared(normal);
        let thickness = radius + self.radius;
        if distance >= thickness * thickness && distance > 0.0 {
            return None;
        }
        let mut depth = f64::INFINITY;
        if distance > 1e-18 {
            let length = distance.sqrt();
            normal *= length.recip();
            depth = thickness - length;
        } else {
            let delta = center - self.center;
            for i in 0..3 {
                let axis = self.axes.col(i);
                let projection = dot(delta, axis);
                let gap = self.half[i] + thickness - projection.abs();
                if gap < depth {
                    depth = gap;
                    normal = if projection < 0.0 { -axis } else { axis };
                }
            }
        }
        (depth > 0.0).then_some((normal, depth))
    }
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(crate) struct Block {
    pub min: DVec3,
    pub max: DVec3,
}

impl Block {
    pub fn parse(bytes: &[u8]) -> Result<&[Self]> {
        let blocks = read::<Self>(bytes)?;
        for block in blocks {
            if !block.valid() {
                return Err(Error::Input);
            }
        }
        Ok(blocks)
    }

    pub(super) fn valid(&self) -> bool {
        self.min.cmple(self.max).all() && (self.max - self.min).is_finite()
    }

    pub(super) fn overlaps(&self, other: &Self) -> bool {
        self.max.cmpge(other.min).all() && self.min.cmple(other.max).all()
    }

    pub(super) fn union(self, other: Self) -> Self {
        Self {
            min: self.min.min(other.min),
            max: self.max.max(other.max),
        }
    }

    pub fn near(&self, point: DVec3, padding: DVec3) -> bool {
        !point.cmplt(self.min - padding).any() && !point.cmpgt(self.max + padding).any()
    }

    pub fn volume(&self) -> Volume {
        let half = (self.max - self.min) * 0.5;
        Volume {
            center: self.min + half,
            half,
            reach: squared(half).sqrt(),
            axes: DMat3::IDENTITY,
            ..Volume::zeroed()
        }
    }
}

pub(super) struct Bands {
    minimum: DVec3,
    scale: DVec3,
    padding: DVec3,
    words: usize,
    rows: Vec<u64>,
}

impl Bands {
    const COUNT: usize = 64;

    pub(super) fn new(
        centers: impl ExactSizeIterator<Item = DVec3>,
        min: DVec3,
        size: DVec3,
        padding: f64,
    ) -> Option<Self> {
        let count = centers.len();
        let words = count.div_ceil(64);
        let padding = DVec3::splat(padding);
        let mut bands = Self {
            minimum: min,
            scale: (size / Self::COUNT as f64).max(padding).recip(),
            padding,
            words,
            rows: vec![0; 3 * Self::COUNT * words],
        };
        for (i, center) in centers.enumerate() {
            bands.include(i, center);
        }
        let dense = bands.rows.chunks_exact(Self::COUNT * words).all(|axis| {
            axis.chunks_exact(words).any(|row| {
                row.iter()
                    .map(|word| word.count_ones() as usize)
                    .sum::<usize>()
                    > count / 2
            })
        });
        (!dense).then_some(bands)
    }

    fn keys(&self, point: DVec3) -> [usize; 3] {
        let relative = (point - self.minimum) * self.scale;
        let key = |v: f64| (v as usize).min(Self::COUNT - 1);
        [
            key(relative.x),
            Self::COUNT + key(relative.y),
            2 * Self::COUNT + key(relative.z),
        ]
    }

    pub(super) fn include(&mut self, i: usize, point: DVec3) {
        let low = self.keys(point - self.padding);
        let high = self.keys(point + self.padding);
        for (start, end) in low.into_iter().zip(high) {
            for band in start..=end {
                self.rows[band * self.words + i / 64] |= 1 << (i % 64);
            }
        }
    }

    pub(super) fn next(&self, point: DVec3, start: usize) -> usize {
        let [x, y, z] = self.keys(point).map(|key| key * self.words);
        let mut mask = u64::MAX << (start % 64);
        for word in start / 64..self.words {
            let hits = self.rows[x + word] & self.rows[y + word] & self.rows[z + word] & mask;
            if hits != 0 {
                return word * 64 + hits.trailing_zeros() as usize;
            }
            mask = u64::MAX;
        }
        usize::MAX
    }
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub(super) struct Node {
    pub(super) bounds: Block,
    pub(super) end: usize,
    pub(super) next: usize,
}

pub(super) struct Blocks<'a> {
    data: &'a [Block],
    nodes: Vec<Node>,
}

impl<'a> Blocks<'a> {
    pub(super) fn new(data: &'a [Block], queries: usize) -> Self {
        let mut nodes = Vec::new();
        if data.len() >= 32 && queries >= 8 {
            nodes.reserve(data.len().div_ceil(4).next_power_of_two());
            Self::build(data, data.len(), &mut nodes);
        }
        Self { data, nodes }
    }

    pub(super) fn is_empty(&self) -> bool {
        self.data.is_empty()
    }

    fn build(data: &[Block], end: usize, nodes: &mut Vec<Node>) -> Block {
        let index = nodes.len();
        nodes.push(Node {
            bounds: data[0],
            end,
            next: 0,
        });
        let bounds = if data.len() <= 8 {
            data[1..].iter().copied().fold(data[0], Block::union)
        } else {
            let (left, right) = data.split_at(data.len() / 2);
            Block::union(
                Self::build(left, end - right.len(), nodes),
                Self::build(right, end, nodes),
            )
        };
        nodes[index].bounds = bounds;
        nodes[index].next = nodes.len();
        bounds
    }

    pub(super) fn visit(
        &self,
        mut point: DVec3,
        padding: DVec3,
        mut hit: impl FnMut(&Block) -> DVec3,
    ) {
        let mut start = 0;
        let mut index = 0;
        while start < self.data.len() {
            let mut end = self.data.len();
            if let Some(node) = self.nodes.get(index) {
                index += 1;
                if !node.bounds.near(point, padding) {
                    index = node.next;
                    start = node.end;
                    continue;
                }
                if index != node.next {
                    continue;
                }
                end = node.end;
            }
            for block in &self.data[start..end] {
                if block.near(point, padding) {
                    point = hit(block);
                }
            }
            start = end;
        }
    }
}

const _: () = assert!(size_of::<Volume>() == 144);
const _: () = assert!(size_of::<Block>() == 48);

#[test]
fn block_search_tracks_corrections_in_source_order() {
    let blocks: Vec<_> = (0..65)
        .map(|i| {
            let min = DVec3::X * i as f64;
            Block {
                min,
                max: min + DVec3::ONE,
            }
        })
        .collect();
    let tree = Blocks::new(&blocks, 100);
    let mut hits = Vec::new();
    tree.visit(DVec3::splat(0.5), DVec3::ZERO, |block| {
        hits.push(block.min.x as usize);
        block.min + DVec3::splat(0.5) + DVec3::X * 8.0
    });
    assert_eq!(hits, (0..65).step_by(8).collect::<Vec<_>>());
}

#[test]
fn block_search_matches_linear_scan_at_padded_boundaries() {
    for n in [0, 9, 31, 32, 33, 64, 127] {
        let blocks: Vec<_> = (0..n)
            .map(|i| {
                let min = DVec3::new(f64::from(i * 37 % n) - 15.0, -2.0, 1.0);
                Block {
                    min,
                    max: min + DVec3::ONE,
                }
            })
            .collect();
        let tree = Blocks::new(&blocks, 32);
        for i in -16..n {
            let point = DVec3::new(f64::from(i), -1.5, 0.5);
            let padding = DVec3::splat(0.5);
            let expected: Vec<_> = blocks
                .iter()
                .filter(|b| b.near(point, padding))
                .map(|b| b.min)
                .collect();
            let mut hits = Vec::new();
            tree.visit(point, padding, |block| {
                hits.push(block.min);
                point
            });
            assert_eq!(hits, expected);
        }
    }
}
