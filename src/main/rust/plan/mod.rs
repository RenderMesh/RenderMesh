pub mod blocks;
pub mod capture;
pub mod depth;
pub mod draw;
pub mod emission;
pub mod entity;
mod light_grid;
pub mod lighting;
pub mod sky;
mod view;

use crate::plan::view::{Batch, Camera, Instance, Rows, View};
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Range {
    first: u32,
    count: u32,
    clipped: u32,
    fogged: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Draw {
    distance_squared: f64,
    batch: u32,
    source: u32,
    row: u32,
    compatible: u32,
}

#[derive(PartialEq)]
struct PoseGroup {
    model: u32,
    light: i32,
    tint: [f32; 3],
}

struct PoseRun {
    key: PoseGroup,
    owner: u32,
    first: usize,
}

struct Scene<'a> {
    camera: &'a Camera,
    batches: &'a [Batch],
    instances: &'a [Instance],
}

impl<'a> Scene<'a> {
    fn read(input: &'a [u8], frame: &'a [u8]) -> Result<Self> {
        let (header, groups) = frame
            .split_at_checked(size_of::<Camera>())
            .ok_or(Error::Layout)?;
        let camera = &read::<Camera>(header)?[0];
        let batches = read::<Batch>(groups)?;
        let instances = read::<Instance>(input)?;
        if instances.len() > i32::MAX as usize || batches.len() > i32::MAX as usize {
            return Err(Error::Capacity);
        }
        if batches.iter().map(|b| b.count as usize).sum::<usize>() != instances.len() {
            return Err(Error::Input);
        }
        Ok(Self {
            camera,
            batches,
            instances,
        })
    }

    fn groups(&self) -> impl Iterator<Item = (&'a Batch, &'a [Instance])> {
        let mut pending = self.instances;
        self.batches.iter().map(move |batch| {
            let (members, rest) = pending.split_at(batch.count as usize);
            pending = rest;
            (batch, members)
        })
    }
}

pub fn prepare(input: &[u8], frame: &[u8], result: &mut [u8], gpu: &mut [u8]) -> Result<usize> {
    let (frame, boxes) = if frame.len() >= size_of::<Camera>()
        && read::<Camera>(&frame[..size_of::<Camera>()])?[0].entity_pass == 2
    {
        let len = frame.len() - size_of::<Camera>();
        if !len.is_multiple_of(size_of::<Batch>() * 2) {
            return Err(Error::Layout);
        }
        let (data, bounds) = frame.split_at(size_of::<Camera>() + len / 2);
        (data, read::<[f32; 6]>(bounds)?)
    } else {
        (frame, &[][..])
    };
    let scene = Scene::read(input, frame)?;
    let Scene {
        camera,
        batches,
        instances,
    } = scene;
    let (ranges, order) = result
        .split_at_mut_checked(batches.len() * size_of::<Range>())
        .ok_or(Error::Capacity)?;
    let ranges = write::<Range>(ranges)?;
    let order = write::<Draw>(order)?;
    let rows = write::<Rows>(gpu)?;
    if instances.len() > rows.len() || instances.len() > order.len() {
        return Err(Error::Capacity);
    }
    let view = View::new(camera);
    let entities = camera.entity_pass != 0;
    let mut visible = 0;
    let mut draws = 0;
    let mut actors: Option<PoseRun> = None;
    for (batch_id, ((batch, members), range)) in scene.groups().zip(ranges).enumerate() {
        *range = Range {
            first: visible as u32,
            ..Range::zeroed()
        };
        if entities && !members.is_empty() {
            let model = batch.flags >> 3;
            if model == 0 || members.len() != 1 {
                actors = None;
            } else {
                let key = PoseGroup {
                    model,
                    light: members[0].light,
                    tint: members[0].tint,
                };
                if actors.as_ref().is_none_or(|run| run.key != key) {
                    actors = Some(PoseRun {
                        key,
                        owner: batch_id as u32,
                        first: draws,
                    });
                }
            }
        }
        let mut variant = None;
        for instance in members {
            let Some(item) = view.visible(batch, instance) else {
                continue;
            };
            if item.clipped
                && camera.shadow_distance == 0.0
                && !boxes.is_empty()
                && !view.intersects_box(&boxes[batch_id], instance)
            {
                continue;
            }
            range.count += 1;
            range.clipped += u32::from(item.clipped);
            range.fogged |= u32::from(item.fogged);
            if entities {
                let key = (instance.light, instance.tint);
                if *variant.get_or_insert(key) != key {
                    order[range.first as usize].compatible = 0;
                }
            }
            if entities || batch.sorted() {
                order[draws] = Draw {
                    distance_squared: item.distance_squared,
                    batch: batch_id as u32,
                    source: instance.index,
                    row: visible as u32,
                    compatible: u32::from(entities),
                };
                if let Some(run) = &actors
                    && run.first < draws
                {
                    order[run.first].row = run.owner;
                    order[run.first].compatible += 1;
                }
                draws += 1;
            }
            rows[visible] = item.rows;
            visible += 1;
        }
    }
    if !entities && draws > 1 {
        order[..draws].sort_unstable_by(|a, b| {
            b.distance_squared
                .total_cmp(&a.distance_squared)
                .then(a.row.cmp(&b.row))
        });
    }
    Ok(visible | (draws << 32))
}

const _: () = assert!(size_of::<Range>() == 16);
const _: () = assert!(size_of::<Draw>() == 24);
