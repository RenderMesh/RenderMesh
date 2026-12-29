use super::{
    motion,
    volume::{Block, Node},
};
use crate::schema::{Error, Result, read, write};
use bytemuck::cast_slice;

const MAGIC: u32 = u32::from_le_bytes(*b"RMF1");
const LEAF: usize = 8;
const _: () = assert!(size_of::<Node>() == 64);

fn nodes(count: usize) -> usize {
    (2 * count.div_ceil(LEAF)).saturating_sub(1)
}

fn size(count: usize) -> usize {
    8 + count * (size_of::<Block>() + size_of::<u32>()) + nodes(count) * size_of::<Node>()
}

pub fn build(obstacles: &[u8], second: &[u8], request: &[u8], output: &mut [u8]) -> Result<usize> {
    if !second.is_empty() || !request.is_empty() {
        return Err(Error::Layout);
    }
    let blocks = Block::parse(obstacles)?;
    let n = u32::try_from(blocks.len()).map_err(|_| Error::Layout)?;
    let bytes = size(blocks.len());
    let out = output.get_mut(..bytes).ok_or(Error::Capacity)?;
    let (header, rest) = out.split_at_mut(8);
    let (boxes, rest) = rest.split_at_mut(obstacles.len());
    let (tree, ids) = rest.split_at_mut(nodes(blocks.len()) * size_of::<Node>());
    let tree = write::<Node>(tree)?;
    let ids = write::<u32>(ids)?;
    for (slot, i) in ids.iter_mut().zip(0..n) {
        *slot = i;
    }
    if n > 0 {
        partition(blocks, tree, ids, 0, 0);
    }
    boxes.copy_from_slice(obstacles);
    header.copy_from_slice(cast_slice(&[MAGIC, n]));
    Ok(bytes)
}

fn partition(blocks: &[Block], tree: &mut [Node], ids: &mut [u32], index: usize, start: usize) {
    let bounds = ids[1..].iter().fold(blocks[ids[0] as usize], |acc, &i| {
        acc.union(blocks[i as usize])
    });
    let leaves = ids.len().div_ceil(LEAF);
    tree[index] = Node {
        bounds,
        end: start + ids.len(),
        next: index + 2 * leaves - 1,
    };
    if leaves > 1 {
        let axis = (bounds.max - bounds.min).max_position();
        let middle = (leaves / 2) * LEAF;
        let center = |&i: &u32| {
            let b = blocks[i as usize];
            b.min[axis] * 0.5 + b.max[axis] * 0.5
        };
        ids.select_nth_unstable_by(middle, |a, b| center(a).total_cmp(&center(b)));
        let (left, right) = ids.split_at_mut(middle);
        partition(blocks, tree, left, index + 1, start);
        partition(
            blocks,
            tree,
            right,
            index + 2 * (leaves / 2),
            start + middle,
        );
    }
}

struct Field<'a> {
    blocks: &'a [Block],
    tree: &'a [Node],
    ids: &'a [u32],
}

impl<'a> Field<'a> {
    fn open(bytes: &'a [u8]) -> Result<Self> {
        let (header, rest) = bytes.split_at_checked(8).ok_or(Error::Layout)?;
        let &[MAGIC, n] = read::<u32>(header)? else {
            return Err(Error::Layout);
        };
        let count = n as usize;
        if bytes.len() != size(count) {
            return Err(Error::Layout);
        }
        let (blocks, rest) = rest.split_at(count * size_of::<Block>());
        let (tree, ids) = rest.split_at(nodes(count) * size_of::<Node>());
        Ok(Self {
            blocks: read(blocks)?,
            tree: read(tree)?,
            ids: read(ids)?,
        })
    }

    fn visit_sparse(&self, region: Block, visit: &mut dyn FnMut(&Block)) -> Result<bool> {
        let mut matched = [0u32; 128];
        let mut count = 0;
        let mut start = 0;
        let mut index = 0;
        while index < self.tree.len() {
            let node = self.tree[index];
            index += 1;
            if node.next < index
                || node.next > self.tree.len()
                || node.end <= start
                || node.end > self.blocks.len()
                || !node.bounds.min.cmple(node.bounds.max).all()
            {
                return Err(Error::Input);
            }
            if !region.overlaps(&node.bounds) {
                index = node.next;
                start = node.end;
                continue;
            }
            if index != node.next {
                continue;
            }
            if node.end - start > LEAF {
                return Err(Error::Input);
            }
            for &id in &self.ids[start..node.end] {
                let wall = self.blocks.get(id as usize).ok_or(Error::Input)?;
                if !wall.valid() {
                    return Err(Error::Input);
                }
                if region.overlaps(wall) {
                    if count == matched.len() {
                        return Ok(false);
                    }
                    matched[count] = id;
                    count += 1;
                }
            }
            start = node.end;
        }
        if start != self.blocks.len() {
            return Err(Error::Input);
        }
        let hits = &mut matched[..count];
        hits.sort_unstable();
        for &id in hits.iter() {
            visit(&self.blocks[id as usize]);
        }
        Ok(true)
    }
}

pub fn solve(parts: &[u8], field: &[u8], request: &[u8], output: &mut [u8]) -> Result<usize> {
    let field = Field::open(field)?;
    motion::solve_indexed(parts, request, output, |region, visit| {
        if !field.visit_sparse(region, visit)? {
            let dense = field
                .blocks
                .iter()
                .step_by(field.blocks.len().div_ceil(16))
                .all(|wall| region.overlaps(wall));
            for wall in field.blocks {
                if !wall.valid() {
                    return Err(Error::Input);
                }
                if dense || region.overlaps(wall) {
                    visit(wall);
                }
            }
        }
        Ok(())
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use bytemuck::{bytes_of, bytes_of_mut, cast_slice, cast_slice_mut};

    type Box3 = [f64; 6];
    const UNIT: Box3 = [0., 0., 0., 1., 1., 1.];

    fn packed(walls: &[Box3]) -> (Vec<u64>, usize) {
        let mut data = vec![0u64; (walls.len() * 68 + 64).div_ceil(8)];
        let size = build(cast_slice(walls), &[], &[], cast_slice_mut(&mut data)).unwrap();
        assert!(size <= walls.len() * 68 + 64);
        (data, size)
    }

    fn query(field: &[u8], parts: &[Box3], request: [f64; 4]) -> [f64; 11] {
        let mut out = [f64::NAN; 11];
        assert_eq!(
            solve(
                cast_slice(parts),
                field,
                bytes_of(&request),
                bytes_of_mut(&mut out)
            )
            .unwrap(),
            88
        );
        out
    }

    #[test]
    fn order_survives_partitioning_and_byte_copy() {
        let mut walls = vec![[100., 100., 100., 101., 101., 101.]; 257];
        walls[10] = [2., -20., -2., 3., 4., 4.];
        walls[211] = [-30., 2., -2., 4., 3., 4.];
        for axis in [1, 0] {
            let (data, n) = packed(&walls);
            let copied = data.clone();
            drop(data);
            let hit = query(&cast_slice(&copied)[..n], &[UNIT], [1., 1., 0., 0.25]);
            assert_eq!(hit[axis + 6], -1.);
            assert_eq!(hit[axis + 3], -0.25);
            assert_eq!(hit[9], 1.);
            walls.swap(10, 211);
        }
    }

    #[test]
    fn empty_fields_and_malformed_storage_do_not_publish_partial_results() {
        let (empty, len) = packed(&[]);
        assert_eq!(len, 8);
        let request = [1., 0., 0., 0.];
        assert_eq!(
            query(&cast_slice(&empty)[..len], &[UNIT], request)[9],
            f64::INFINITY
        );
        let mut storage = [19_u64; 16];
        let out = cast_slice_mut(&mut storage);
        assert!(matches!(build(&[0], &[], &[], out), Err(Error::Layout)));
        assert!(matches!(build(&[], &[0], &[], out), Err(Error::Layout)));
        assert!(matches!(build(&[], &[], &[0], out), Err(Error::Layout)));
        assert!(matches!(
            build(&[], &[], &[], &mut out[..7]),
            Err(Error::Capacity)
        ));
        assert!(matches!(
            build(bytes_of(&[1., 0., 0., 0., 0., 0.0_f64]), &[], &[], out),
            Err(Error::Input)
        ));
        assert_eq!(storage, [19; 16]);
        let wall = [1.5, 0., 0., 2., 1., 1.];
        let (data, n) = packed(&[wall]);
        let reject = |bytes: &[u8]| {
            let mut output = [7_f64; 11];
            assert!(
                solve(
                    bytes_of(&UNIT),
                    bytes,
                    bytes_of(&request),
                    bytes_of_mut(&mut output)
                )
                .is_err()
            );
            assert_eq!(output, [7.; 11]);
        };
        for end in 0..n {
            reject(&cast_slice(&data)[..end]);
        }
        for word in [0, 1, 7, 13, 14, 15] {
            let mut corrupt = data.clone();
            corrupt[word] = u64::MAX;
            reject(&cast_slice(&corrupt)[..n]);
        }
    }

    #[test]
    fn shuffled_trees_match_linear_solver_with_rebounds_and_dense_ties() {
        let mut seed = 2073_u64;
        let mut roll = |n| {
            seed = seed
                .wrapping_mul(2862933555777941757)
                .wrapping_add(3037000493);
            (seed >> 32) as usize % n
        };
        for n in [
            0, 1, 7, 8, 9, 15, 16, 17, 32, 63, 64, 65, 127, 128, 129, 257, 1025, 10000,
        ] {
            let mut walls: Vec<Box3> = (0..n)
                .map(|i| {
                    let x = (i % 25) as f64 - 12.;
                    let y = (i / 25 % 20) as f64 - 10.;
                    let z = (i / 500) as f64 - 10.;
                    [x, y, z, x + 0.75, y + 0.875, z + 1.]
                })
                .collect();
            for i in 0..n {
                walls.swap(i, roll(i + 1));
            }
            for dense in [false, true] {
                if dense {
                    for (i, wall) in walls.iter_mut().enumerate() {
                        *wall = if i % 2 == 0 {
                            [2., -2., -2., 3., 4., 4.]
                        } else {
                            [-2., 2., -2., 4., 3., 4.]
                        };
                    }
                }
                let (data, len) = packed(&walls);
                let field = &cast_slice(&data)[..len];
                for step in 0..if n == 10000 { 16 } else { 96 } {
                    let mut draw = || (roll(200) as f64 - 100.) / 4.;
                    let input = if step == 0 {
                        [1., 1., 0., 0.25]
                    } else {
                        [draw(), draw(), draw(), [0., 0.25, 1.][step % 3]]
                    };
                    let body = [UNIT, [2., 1., -1., 3., 2., 0.]];
                    let parts = &body[..1 + step % 2];
                    let mut expected = [0f64; 11];
                    motion::solve(
                        cast_slice(parts),
                        cast_slice(&walls),
                        bytes_of(&input),
                        bytes_of_mut(&mut expected),
                    )
                    .unwrap();
                    assert_eq!(
                        query(field, parts, input).map(f64::to_bits),
                        expected.map(f64::to_bits),
                        "n={n} dense={dense} step={step}"
                    );
                }
            }
        }
    }
}
