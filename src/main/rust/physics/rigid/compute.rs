use super::{Block, Frame, HERTZ, ITERATIONS, Impulse, Matrix, publish};
use crate::schema::{Bone, Error, Result, read, write};
use glam::{DAffine3, DQuat, DVec3, Mat4};

type Word = [u32; 4];
const WORD: usize = size_of::<Word>();
const LANES: u32 = 128;
const TILE: usize = 8;

fn vector(v: DVec3, tail: u32) -> Word {
    let [x, y, z] = v.as_vec3().to_array().map(f32::to_bits);
    [x, y, z, tail]
}

fn scalar(x: f64) -> u32 {
    (x as f32).to_bits()
}

fn unpack(data: &[u8]) -> Result<(&Frame, &[Block])> {
    let (header, blocks) = data
        .split_at_checked(size_of::<Frame>())
        .ok_or(Error::Layout)?;
    let frame = &read::<Frame>(header)?[0];
    if !frame.world.is_finite()
        || !frame.world.inverse().is_finite()
        || !frame.gravity.is_finite()
        || !(0.0..=1.0).contains(&frame.seconds)
        || frame.reset > 1
        || frame.constraints > frame.layout.joints
    {
        return Err(Error::Input);
    }
    Ok((frame, Block::parse(blocks)?))
}

fn affine(dst: &mut [Word], transform: DAffine3) {
    for (i, row) in dst[..3].iter_mut().enumerate() {
        *row = vector(transform.matrix3.row(i), scalar(transform.translation[i]));
    }
}

fn rows(dst: &mut [Word], matrix: &Matrix) {
    let cols = Mat4::from_cols_array(matrix).transpose().to_cols_array_2d();
    for (row, v) in dst[..3].iter_mut().zip(cols) {
        *row = v.map(f32::to_bits);
    }
}

pub fn storage(data: &[u8], skeleton: &[u8], state: &mut [u8], output: &mut [u8]) -> Result<usize> {
    let (frame, _) = unpack(data)?;
    let rig = frame.layout.open(state)?;
    let n = frame.layout.bodies as usize + 1;
    let joints = &rig.joints[..frame.constraints as usize];
    let bones = read::<Bone>(skeleton)?;
    if bones.len() > 65536 {
        return Err(Error::Input);
    }
    let motion = 3 + 2 * n + 8 * bones.len() + 8 * n;
    let properties = motion + 6 * n;
    let temporary = properties + 4 * n;
    let tiles = temporary + 4 * n;
    let links = tiles + 2 * n.div_ceil(TILE);
    let groups = links + 10 * joints.len();
    let metadata = 6 * n + 10 * bones.len();
    let maximum = (groups + joints.len() + metadata) * WORD;
    if maximum > i32::MAX as usize {
        return Err(Error::Capacity);
    }
    if output.is_empty() {
        return Ok(maximum);
    }
    if output.len() < maximum {
        return Err(Error::Capacity);
    }
    let words = write::<Word>(output)?;
    for (i, (volume, m)) in rig
        .bodies
        .volumes
        .iter()
        .zip(rig.bodies.motion.iter())
        .enumerate()
    {
        let base = properties + i * 4;
        words[base] = vector(volume.half, scalar(volume.radius));
        words[base + 1] = vector(m.inertia, scalar(m.weight));
        words[base + 2] = [
            scalar(volume.reach),
            scalar(m.friction),
            scalar(m.rebound),
            m.active,
        ];
        words[base + 3] = [volume.group, volume.excluded, m.bone as u32, 0];
    }
    let mut masks = vec![0u64; n];
    let mut colors = Vec::<Vec<_>>::new();
    for joint in joints {
        let a = joint.first as usize;
        let b = joint.second as usize;
        if a >= n || b >= n || a == b {
            return Err(Error::Input);
        }
        let free = !(masks[a] | masks[b]);
        let id = if free == 0 {
            colors.len()
        } else {
            free.trailing_zeros() as usize
        };
        if id == colors.len() {
            colors.push(Vec::new());
        }
        colors[id].push(joint);
        if id < 64 {
            if rig.bodies.motion[a].active != 0 {
                masks[a] |= 1 << id;
            }
            if rig.bodies.motion[b].active != 0 {
                masks[b] |= 1 << id;
            }
        }
    }
    let mut cursor = links;
    for (id, list) in colors.iter().enumerate() {
        words[groups + id] = [cursor as u32, list.len() as u32, 0, 0];
        for joint in list {
            words[cursor] = vector(joint.origin_a, joint.first);
            words[cursor + 1] = vector(joint.origin_b, joint.second);
            words[cursor + 2] = joint.local_a.as_quat().to_array().map(f32::to_bits);
            words[cursor + 3] = joint.local_b.as_quat().to_array().map(f32::to_bits);
            for (k, axis) in joint.axes.iter().enumerate() {
                words[cursor + 4 + k] = [
                    scalar(axis.low),
                    scalar(axis.high),
                    scalar(axis.stiffness),
                    0,
                ];
            }
            cursor += 10;
        }
    }
    let table = groups + colors.len();
    let size = table + metadata;
    let mut drivers = vec![u32::MAX; bones.len()];
    for (i, (binding, m)) in rig
        .bindings
        .iter()
        .zip(rig.bodies.motion.iter())
        .enumerate()
    {
        let at = table + 6 * i;
        affine(&mut words[at..], binding.rest);
        affine(&mut words[at + 3..], binding.inverse);
        if m.bone >= 0 {
            let driver = drivers.get_mut(m.bone as usize).ok_or(Error::Input)?;
            if m.active != 0 {
                *driver = i as u32;
            }
        }
    }
    let mut seen = vec![false; bones.len()];
    for (slot, bone) in bones.iter().enumerate() {
        let index = bone.index as usize;
        if index >= bones.len()
            || std::mem::replace(&mut seen[index], true)
            || bone.parent < -1
            || bone.parent >= slot as i32
        {
            return Err(Error::Input);
        }
        let parent = if bone.parent < 0 {
            u32::MAX
        } else {
            bones[bone.parent as usize].index
        };
        let at = table + 6 * n + 10 * index;
        words[at] = [parent, drivers[index], bone.bound, 0];
        rows(&mut words[at + 1..], &bone.rest);
        rows(&mut words[at + 4..], &bone.inverse);
        rows(&mut words[at + 7..], &bone.binding);
    }
    words[0] = [n as u32, size as u32, motion as u32, properties as u32];
    words[1] = [
        groups as u32,
        colors.len() as u32,
        temporary as u32,
        tiles as u32,
    ];
    words[2] = [
        TILE as u32,
        ITERATIONS as u32,
        bones.len() as u32,
        table as u32,
    ];
    Ok(size * WORD)
}

pub fn upload(
    [data, palette, impulses]: [&[u8]; 3],
    state: &mut [u8],
    output: &mut [u8],
) -> Result<usize> {
    let (frame, blocks) = unpack(data)?;
    let rig = frame.layout.open(state)?;
    let palette = read::<Matrix>(palette)?;
    let impulses = read::<Impulse>(impulses)?;
    let n = rig.bindings.len();
    let size = 3 + n * 3 + blocks.len() * 2 + impulses.len() * 2 + 6 + palette.len() * 4;
    if size > i32::MAX as usize / WORD {
        return Err(Error::Capacity);
    }
    if output.is_empty() {
        return Ok((size + 2) * WORD);
    }
    let (history, bytes) = output.split_at_mut_checked(32).ok_or(Error::Capacity)?;
    let last = write::<f64>(history)?;
    let dst = write::<Word>(bytes)?;
    if dst.len() < size {
        return Err(Error::Capacity);
    }
    let origin = frame.world.translation;
    let delta = DVec3::from_slice(last) - origin;
    let steps = (frame.seconds * HERTZ).ceil() as u32;
    let dt = if steps == 0 {
        0.0
    } else {
        frame.seconds / f64::from(steps)
    };
    let reset = frame.reset != 0;
    dst[0] = [
        steps,
        frame.reset,
        blocks.len() as u32,
        impulses.len() as u32,
    ];
    dst[1] = vector(frame.gravity, scalar(dt));
    dst[2] = vector(if reset { DVec3::ZERO } else { delta }, 0);
    for (i, (binding, m)) in rig
        .bindings
        .iter()
        .zip(rig.bodies.motion.iter())
        .enumerate()
    {
        let k = 3 + i * 3;
        if m.bone >= 0 {
            if m.bone as usize >= palette.len() {
                return Err(Error::Input);
            }
            dst[k] = [0, 0, 0, scalar(binding.resistance.powf(dt))];
            dst[k + 1] = [0, 0, 0, 1f32.to_bits()];
            dst[k + 2] = [scalar(binding.angular.powf(dt)), 0, 0, 0];
            continue;
        }
        let goal = binding.target(frame.world, m, &[], dt, reset)?;
        dst[k] = vector(goal.position - origin, scalar(goal.drag));
        dst[k + 1] = goal.rotation.as_quat().to_array().map(f32::to_bits);
        dst[k + 2] = [scalar(goal.angular), 0, 0, 0];
    }
    let mut at = 3 + n * 3;
    for block in blocks {
        let v = block.volume();
        dst[at] = vector(v.center - origin, scalar(v.reach));
        dst[at + 1] = vector(v.half, 0);
        at += 2;
    }
    for push in impulses {
        if push.index >= u64::from(frame.layout.bodies)
            || !push.point.is_finite()
            || !push.force.is_finite()
        {
            return Err(Error::Input);
        }
        dst[at] = vector(push.point - origin, push.index as u32);
        dst[at + 1] = vector(push.force, 0);
        at += 2;
    }
    let mut root = frame.world;
    root.translation = DVec3::ZERO;
    affine(&mut dst[at..], root);
    let mut inverse = root.inverse();
    inverse.matrix3 *= frame.layout.scale;
    affine(&mut dst[at + 3..], inverse);
    dst[2][3] = scalar(frame.layout.scale.recip());
    for (bone, target) in palette
        .iter()
        .zip(dst[at + 6..].as_chunks_mut::<4>().0.iter_mut())
    {
        for (i, col) in bone.as_chunks::<4>().0.iter().enumerate() {
            target[i] = [
                col[0].to_bits(),
                col[1].to_bits(),
                col[2].to_bits(),
                col[3].to_bits(),
            ];
        }
    }
    last[..3].copy_from_slice(&origin.to_array());
    Ok((size * WORD) | ((steps as usize) << 32))
}

pub fn dispatches(data: &[u8], program: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let (frame, _) = unpack(data)?;
    let words = read::<Word>(program)?;
    let n = frame.layout.bodies.checked_add(1).ok_or(Error::Layout)?;
    if words.len() < 3 || words[0][0] != n {
        return Err(Error::Layout);
    }
    let groups = words
        .get(words[1][0] as usize..words[2][3] as usize)
        .filter(|g| g.len() == words[1][1] as usize)
        .ok_or(Error::Layout)?;
    let commands = write::<Word>(output)?;
    let mut cursor = 0;
    let mut add = |count: u32, op: u32, x: u32, y: u32| -> Result<()> {
        if !commands.is_empty() {
            *commands.get_mut(cursor).ok_or(Error::Capacity)? = [count.div_ceil(LANES), op, x, y];
        }
        cursor += 1;
        Ok(())
    };
    let steps = (frame.seconds * HERTZ).ceil() as u32;
    let bones = words[2][2];
    if n <= LANES {
        add(LANES, 0, 0, 0)?;
    } else {
        if bones != 0 {
            add(n, 10, 0, 0)?;
        }
        add(n, 1, 0, 0)?;
        for left in (1..=steps).rev() {
            add(n, 2, left, 0)?;
            for pass in 0..ITERATIONS {
                for (id, group) in groups.iter().enumerate() {
                    add(group[1], 3, pass as u32, id as u32)?;
                }
                if pass % 2 == 1 {
                    add((n - 1).div_ceil(TILE as u32), 4, 0, 0)?;
                    add(n - 1, 5, u32::from(pass == 1), 0)?;
                    add(n - 1, 6, 0, 0)?;
                }
            }
            add(n, 7, 0, 0)?;
        }
        add(n, 8, 0, 0)?;
        add(n.max(bones), 9, 0, 0)?;
    }
    Ok(cursor * WORD)
}

pub fn collect(
    data: &[u8],
    snapshot: &[u8],
    overrides: &mut [u8],
    state: &mut [u8],
) -> Result<usize> {
    let (frame, _) = unpack(data)?;
    let mut rig = frame.layout.open(state)?;
    let results = read::<[[f32; 4]; 2]>(snapshot)?;
    if results.len() != frame.layout.bodies as usize {
        return Err(Error::Layout);
    }
    for (i, [p, q]) in results.iter().enumerate() {
        let body = rig.bodies.get(i);
        body.volume.center =
            frame.world.translation + DVec3::from_array([p[0] as f64, p[1] as f64, p[2] as f64]);
        body.motion.rotation = DQuat::from_array(q.map(f64::from)).normalize();
        if !body.volume.center.is_finite() || !body.motion.rotation.is_finite() {
            return Err(Error::Input);
        }
    }
    publish(
        &mut rig,
        frame,
        frame.world.inverse(),
        write::<Matrix>(overrides)?,
    )
}
