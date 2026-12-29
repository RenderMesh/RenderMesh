use super::{
    super::volume::{Block, Volume},
    Cell, Frame, Link, Particle,
};
use crate::schema::{Error, Result, read, write};
use glam::DVec3;

type Word = [u32; 4];
const WORD: usize = size_of::<Word>();
const GROUP: u32 = 128;

fn vector(v: DVec3, tail: u32) -> Word {
    let [x, y, z] = v.as_vec3().to_array().map(f32::to_bits);
    [x, y, z, tail]
}

fn bits(value: f64) -> u32 {
    (value as f32).to_bits()
}

pub fn storage(layout: &[u8], state: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let (frame, triangles) = Frame::parse(layout)?;
    let count = frame.count as usize;
    let (points, rest) = state
        .split_at_checked(count * size_of::<Particle>())
        .ok_or(Error::Layout)?;
    let points = read::<Particle>(points)?;
    let cells = if frame.self_collision() {
        count * size_of::<Cell>()
    } else {
        0
    };
    let links = read::<Link>(
        rest.get(..rest.len().checked_sub(cells).ok_or(Error::Layout)?)
            .ok_or(Error::Layout)?,
    )?;
    let positions = 5 + count;
    let rest = positions + 3 * count;
    let grid = rest + count;
    let links_at = grid + if cells == 0 { 0 } else { count * 3 };
    let spans = links_at + 2 * links.len();
    let neighbors = spans + count;
    let groups_at = neighbors + triangles.len() * 3;
    let maximum = (groups_at + links.len()) * WORD;
    if maximum > i32::MAX as usize {
        return Err(Error::Capacity);
    }
    if output.is_empty() {
        return Ok(maximum);
    }
    let words = write::<Word>(output)?;
    if words.len() * WORD < maximum {
        return Err(Error::Capacity);
    }
    let mut pin = 0;
    for (p, value) in points.iter().zip(&mut words[rest..grid]) {
        if p.pinned != 0 {
            pin += 1;
        }
        *value = vector(p.rest, if p.pinned != 0 { pin } else { 0 });
    }
    let mut occupied = vec![0u64; count];
    let mut groups: Vec<Vec<&Link>> = Vec::new();
    for link in links {
        let a = link.first as usize;
        let b = link.second as usize;
        if a >= count || b >= count || a == b {
            return Err(Error::Input);
        }
        let available = !(occupied[a] | occupied[b]);
        let color = if available == 0 {
            groups.len()
        } else {
            available.trailing_zeros() as usize
        };
        if color == groups.len() {
            groups.push(Vec::new());
        }
        groups[color].push(link);
        if color < 64 {
            if points[a].pinned == 0 {
                occupied[a] |= 1 << color;
            }
            if points[b].pinned == 0 {
                occupied[b] |= 1 << color;
            }
        }
    }
    let mut i = 0;
    for (id, group) in groups.iter().enumerate() {
        words[groups_at + id] = [i as u32, group.len() as u32, 0, 0];
        for edge in group {
            words[links_at + i] = [
                edge.first,
                edge.second,
                bits(edge.length),
                bits(edge.compliance),
            ];
            i += 1;
        }
    }
    let ranges = &mut words[spans..neighbors];
    ranges.fill([0; 4]);
    for &v in triangles.as_flattened() {
        ranges.get_mut(v as usize).ok_or(Error::Input)?[1] += 1;
    }
    let mut cursor = 0;
    for range in ranges {
        range[0] = cursor;
        cursor += range[1];
        range[1] = 0;
    }
    for &[a, b, c] in triangles {
        for (v, x, y) in [(a, b, c), (b, c, a), (c, a, b)] {
            let row = &mut words[spans + v as usize];
            let entry = (row[0] + row[1]) as usize;
            row[1] += 1;
            words[neighbors + entry] = [x, y, 0, 0];
        }
    }
    let size = groups_at + groups.len();
    words[0] = [
        frame.count,
        size as u32,
        groups_at as u32,
        groups.len() as u32,
    ];
    words[1] = [
        links_at as u32,
        (links_at + links.len()) as u32,
        spans as u32,
        neighbors as u32,
    ];
    words[2] = [
        positions as u32,
        (positions + count) as u32,
        (positions + 2 * count) as u32,
        rest as u32,
    ];
    words[3] = [
        grid as u32,
        (grid + count) as u32,
        (grid + 2 * count) as u32,
        pin,
    ];
    Ok(size * WORD)
}

pub fn upload([layout, points, pins, scene]: [&[u8]; 4], output: &mut [u8]) -> Result<usize> {
    let (frame, _) = Frame::parse(layout)?;
    let particles = read::<Particle>(points)?;
    let pins = read::<u32>(pins)?;
    let (rigid, blocks) = scene
        .split_at_checked(frame.bodies as usize * size_of::<Volume>())
        .ok_or(Error::Layout)?;
    let bodies = read::<Volume>(rigid)?;
    let blocks = Block::parse(blocks)?;
    let reset = frame.flags & Frame::RESET != 0;
    if particles.len() != frame.count as usize
        || frame.steps > 60
        || !(1..=16).contains(&frame.iterations)
        || (frame.steps != 0 && !(frame.dt > 0.0 && frame.dt.is_finite()))
    {
        return Err(Error::Input);
    }
    let targets = if reset { particles.len() } else { pins.len() };
    let needed = (11 + targets + 5 * (bodies.len() + blocks.len())) * WORD;
    if output.is_empty() {
        return Ok(needed);
    }
    let (history, bytes) = output.split_at_mut_checked(32).ok_or(Error::Capacity)?;
    let origin = frame.inverse.inverse().translation;
    let last = write::<f64>(history)?;
    let delta = if reset {
        DVec3::ZERO
    } else {
        DVec3::from_slice(last) - origin
    };
    last[..3].copy_from_slice(&origin.to_array());
    let d = write::<Word>(bytes)?;
    if d.len() * WORD + 32 < needed {
        return Err(Error::Capacity);
    }
    d[1] = [
        bits(frame.dt),
        bits(frame.previous_dt),
        bits(frame.damping),
        bits(frame.inverse_mass),
    ];
    d[2] = vector(frame.gravity, bits(frame.margin * frame.scale));
    d[3] = vector(frame.wind, bits(frame.drag));
    d[4] = [
        bits(frame.lift),
        bits(frame.friction),
        bits(frame.margin * 2.0),
        bits(if frame.self_collision() {
            frame.margin * frame.scale * 2.0
        } else {
            0.0
        }),
    ];
    for i in 0..3 {
        d[5 + i] = vector(frame.inverse.matrix3.row(i), 0);
    }
    d[8] = vector(delta, 0);
    let mut at = 9;
    for v in bodies
        .iter()
        .filter(|v| v.excluded & frame.group == 0 && frame.excluded & v.group == 0)
        .copied()
        .chain(blocks.iter().map(Block::volume))
    {
        d[at] = vector(v.center - origin, bits(v.radius));
        d[at + 1] = vector(v.half, bits(v.reach));
        for i in 0..3 {
            d[at + 2 + i] = vector(v.axes.col(i), 0);
        }
        at += 5;
    }
    d[0] = [
        frame.steps,
        frame.iterations,
        u32::from(reset),
        ((at - 9) / 5) as u32,
    ];
    let offset = if frame.linked_bodies == 0 {
        origin
    } else {
        DVec3::ZERO
    };
    for i in 0..targets {
        let index = if reset { i } else { pins[i] as usize };
        let p = particles.get(index).ok_or(Error::Input)?;
        d[at + i] = vector(p.target - offset, 0);
    }
    if frame.linked_bodies != 0 {
        d[5][3] = frame.linked_bodies;
        d[6][3] = frame.group;
        d[7][3] = frame.excluded;
        d[8][3] = (at + targets) as u32;
    }
    Ok((at + targets) * WORD)
}

pub fn dispatches(layout: &[u8], program: &[u8], scene: &[u8], output: &mut [u8]) -> Result<usize> {
    let (frame, _) = Frame::parse(layout)?;
    let words = read::<Word>(program)?;
    let &[n, _, start, colors] = words.first().ok_or(Error::Layout)?;
    if n != frame.count || frame.steps > 60 || !(1..=16).contains(&frame.iterations) {
        return Err(Error::Input);
    }
    let groups = words
        .get(start as usize..)
        .filter(|g| g.len() == colors as usize)
        .ok_or(Error::Layout)?;
    let commands = write::<Word>(output)?;
    let mut next = 0;
    let mut add = |count: u32, op, step, arg| -> Result<()> {
        if !commands.is_empty() {
            *commands.get_mut(next).ok_or(Error::Capacity)? =
                [count.div_ceil(GROUP), op, step, arg];
        }
        next += 1;
        Ok(())
    };
    if n <= GROUP * 4 {
        add(GROUP, 0, 0, 0)?;
    } else {
        add(n, 1, 0, 0)?;
        if frame.flags & Frame::RESET != 0 {
            add(n, 8, 0, 0)?;
        }
        for step in (1..=frame.steps).rev() {
            add(n, 2, step, 0)?;
            for pass in 0..frame.iterations {
                for (i, g) in groups.iter().enumerate() {
                    add(g[1], 3, pass, i as u32)?;
                }
                if pass == frame.iterations / 2 || pass + 1 == frame.iterations {
                    if frame.self_collision() {
                        add(n, 4, 0, 0)?;
                        add(n, 5, 0, 0)?;
                        add(n, 6, 0, 0)?;
                    }
                    if frame.self_collision() || !scene.is_empty() || frame.linked_bodies != 0 {
                        add(n, 7, 0, 0)?;
                    }
                }
            }
            add(n, 8, 0, 0)?;
        }
        add(n, 9, 0, 0)?;
    }
    Ok(next * WORD)
}
