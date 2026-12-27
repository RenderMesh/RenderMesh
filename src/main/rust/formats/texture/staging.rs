use crate::formats::material::Texture;
use crate::formats::scene::Label;
use crate::formats::workers::Helpers;
use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};
use std::collections::HashMap;
use std::thread;

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Entry {
    source: Label,
    width: u32,
    height: u32,
    offset: u32,
    flags: u32,
}

fn source(data: &[u8], region: Label) -> Result<&[u8]> {
    let start = region.start as usize;
    data.get(start..start + region.length as usize)
        .filter(|bytes| !bytes.is_empty())
        .ok_or(Error::Input)
}

pub fn plan(data: &[u8], maps: &[u8], budget: &[u8], output: &mut [u8]) -> Result<usize> {
    let &[limit] = read::<u32>(budget)? else {
        return Err(Error::Layout);
    };
    let mut entries = write::<Entry>(output)?.iter_mut();
    let mut seen = HashMap::new();
    let mut bytes = 0u32;
    for map in read::<Texture>(maps)?
        .iter()
        .filter(|map| map.external == 2)
    {
        let region = map.bytes;
        if let Some(size) = seen.insert(region.start, region.length) {
            if size != region.length {
                return Err(Error::Input);
            }
            continue;
        }
        let extent = super::dimensions(source(data, region)?, &[], &[], &mut [])?;
        let width = extent as u32;
        let height = (extent >> 32) as u32;
        let size = width * height * 4;
        let offset = if size > 0 && size <= limit - bytes {
            bytes += size;
            bytes - size
        } else {
            u32::MAX
        };
        *entries.next().ok_or(Error::Capacity)? = Entry {
            source: region,
            width,
            height,
            offset,
            flags: u32::MAX,
        };
    }
    Ok((seen.len() << 32) | bytes as usize)
}

struct Job<'a> {
    source: &'a [u8],
    output: &'a mut [u8],
    flags: &'a mut u32,
}

impl Job<'_> {
    fn cost(&self) -> usize {
        self.source.len() * 4 + self.output.len()
    }

    fn run(&mut self) -> Result<()> {
        *self.flags = super::decode(self.source, &[], &[], self.output)? as u32;
        Ok(())
    }
}

fn run(jobs: &mut [Job<'_>], workers: usize) -> Result<()> {
    if workers < 2 || jobs.len() < 2 {
        return jobs.iter_mut().try_for_each(Job::run);
    }
    let half = jobs.iter().map(Job::cost).sum::<usize>() / 2;
    let mut cost = 0;
    let mut split = 0;
    for job in jobs.iter().take(jobs.len() - 1) {
        if cost >= half {
            break;
        }
        cost += job.cost();
        split += 1;
    }
    let (left, right) = jobs.split_at_mut(split);
    let n = workers
        .div_ceil(2)
        .min(left.len())
        .max(workers.saturating_sub(right.len()));
    let parallel = thread::scope(|scope| {
        let handle = thread::Builder::new()
            .spawn_scoped(scope, || run(left, n))
            .ok()?;
        let result = run(right, workers - n);
        Some(handle.join().unwrap_or(Err(Error::Input)).and(result))
    });
    parallel.unwrap_or_else(|| jobs.iter_mut().try_for_each(Job::run))
}

pub fn decode(data: &[u8], _: &[u8], layout: &mut [u8], output: &mut [u8]) -> Result<usize> {
    let size = output.len();
    let mut jobs = Vec::new();
    let mut tail = output;
    for entry in write::<Entry>(layout)? {
        if entry.offset == u32::MAX {
            continue;
        }
        let count = u64::from(entry.width) * u64::from(entry.height);
        if entry.offset as usize != size - tail.len()
            || count == 0
            || count > super::MAX_BYTES as u64 / 4
        {
            return Err(Error::Layout);
        }
        let (pixels, remaining) = tail
            .split_at_mut_checked(count as usize * 4)
            .ok_or(Error::Capacity)?;
        jobs.push(Job {
            source: source(data, entry.source)?,
            output: pixels,
            flags: &mut entry.flags,
        });
        tail = remaining;
    }
    if !tail.is_empty() {
        return Err(Error::Layout);
    }
    let workers = jobs.len().min(size / (512 << 10)).min(8);
    let helpers = Helpers::claim(workers.saturating_sub(1));
    run(&mut jobs, helpers.count())?;
    Ok(size)
}
