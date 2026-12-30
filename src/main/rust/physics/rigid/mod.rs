mod body;
pub(crate) mod checkpoint;
pub mod compute;
mod contact;
mod joint;

use crate::physics::volume::{Block, Blocks, Volume};
use crate::schema::{Error, Result, read, write};
use body::{Binding, Bodies, Goal, Matrix, Motion};
use bytemuck::{Pod, Zeroable};
use glam::{DAffine3, DMat3, DVec3};
use joint::Constraint;

const HERTZ: f64 = 120.0;
const ITERATIONS: usize = 6;

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Layout {
    bodies: u32,
    joints: u32,
    scale: f64,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Frame {
    layout: Layout,
    world: DAffine3,
    gravity: DVec3,
    seconds: f64,
    reset: u32,
    constraints: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Impulse {
    layout: Layout,
    index: u64,
    point: DVec3,
    force: DVec3,
}

struct Rig<'a> {
    bodies: Bodies<'a>,
    transforms: &'a mut [DAffine3],
    bindings: &'a mut [Binding],
    goals: &'a mut [Goal],
    joints: &'a mut [Constraint],
    order: &'a mut [u32],
}

fn take<'a, T: Pod>(data: &mut &'a mut [u8], count: usize) -> Result<&'a mut [T]> {
    let bytes = count.checked_mul(size_of::<T>()).ok_or(Error::Layout)?;
    let (items, tail) = std::mem::take(data)
        .split_at_mut_checked(bytes)
        .ok_or(Error::Capacity)?;
    *data = tail;
    write(items)
}

impl Layout {
    fn validate(&self) -> Result<()> {
        if !self.scale.is_finite() || self.scale <= 0.0 {
            return Err(Error::Input);
        }
        Ok(())
    }

    fn bytes(&self) -> usize {
        let count = self.bodies as usize;
        let stride =
            size_of::<Volume>() + size_of::<Motion>() + size_of::<Binding>() + size_of::<Goal>();
        (count + 1) * stride
            + count * (size_of::<DAffine3>() + size_of::<u32>())
            + self.joints as usize * size_of::<Constraint>()
    }

    fn open<'a>(&self, mut data: &'a mut [u8]) -> Result<Rig<'a>> {
        self.validate()?;
        if self.bytes() != data.len() {
            return Err(Error::Layout);
        }
        let count = self.bodies as usize;
        let volumes = take(&mut data, count + 1)?;
        let transforms = take(&mut data, count)?;
        let motion = take(&mut data, count + 1)?;
        Ok(Rig {
            bodies: Bodies { volumes, motion },
            transforms,
            bindings: take(&mut data, count + 1)?,
            goals: take(&mut data, count + 1)?,
            joints: take(&mut data, self.joints as usize)?,
            order: take(&mut data, count)?,
        })
    }
}

pub fn prepare(
    definitions: &[u8],
    constraints: &[u8],
    header: &[u8],
    storage: &mut [u8],
) -> Result<usize> {
    let [layout] = read::<Layout>(header)? else {
        return Err(Error::Layout);
    };
    let definitions = read::<body::Definition>(definitions)?;
    let constraints = read::<joint::Definition>(constraints)?;
    if layout.bodies as usize != definitions.len() || layout.joints as usize != constraints.len() {
        return Err(Error::Layout);
    }
    if storage.is_empty() {
        layout.validate()?;
        return Ok(layout.bytes());
    }
    let mut rig = layout.open(storage)?;
    for (i, def) in definitions.iter().enumerate() {
        def.initialize(layout.scale, rig.bodies.get(i), &mut rig.bindings[i])?;
        rig.order[i] = i as u32;
        rig.transforms[i] = rig.bindings[i].inverse;
    }
    rig.bodies.get(definitions.len()).anchor();
    rig.bindings[definitions.len()] = Binding::anchor();
    let mut count = 0;
    for item in constraints {
        if let Some(joint) = item.bind(layout.scale, rig.bindings, &rig.bodies)? {
            rig.joints[count] = joint;
            count += 1;
        }
    }
    Ok(count)
}

pub fn sweep(header: &[u8], frame: &[u8], storage: &mut [u8], out: &mut [u8]) -> Result<usize> {
    let [layout] = read::<Layout>(header)? else {
        return Err(Error::Layout);
    };
    let mut rig = layout.open(storage)?;
    let mut sweep = super::terrain::Sweep::new(frame)?;
    for i in 0..layout.bodies as usize {
        let body = rig.bodies.get(i);
        sweep.body(body.volume.center, body.motion.velocity, body.volume.reach);
    }
    sweep.finish(out)
}

pub fn push(data: &[u8], _: &[u8], _: &[u8], storage: &mut [u8]) -> Result<usize> {
    let [input] = read::<Impulse>(data)? else {
        return Err(Error::Layout);
    };
    let mut rig = input.layout.open(storage)?;
    if input.index >= u64::from(input.layout.bodies)
        || !input.point.is_finite()
        || !input.force.is_finite()
    {
        return Err(Error::Input);
    }
    rig.bodies
        .get(input.index as usize)
        .push(input.point, input.force);
    Ok(0)
}

pub fn step(
    data: &[u8],
    palette: &[u8],
    overrides: &mut [u8],
    storage: &mut [u8],
) -> Result<usize> {
    let (header, blocks) = data
        .split_at_checked(size_of::<Frame>())
        .ok_or(Error::Layout)?;
    let [frame] = read::<Frame>(header)? else {
        return Err(Error::Layout);
    };
    let inverse = frame.world.inverse();
    if !frame.world.is_finite()
        || !inverse.is_finite()
        || !frame.gravity.is_finite()
        || !(0.0..=1.0).contains(&frame.seconds)
        || frame.reset > 1
        || frame.constraints > frame.layout.joints
    {
        return Err(Error::Input);
    }
    let blocks = Block::parse(blocks)?;
    let palette = read::<Matrix>(palette)?;
    let overrides = write::<Matrix>(overrides)?;
    let mut rig = frame.layout.open(storage)?;
    let count = frame.layout.bodies as usize;
    let dynamic = rig.bodies.motion[..count].iter().any(|m| m.active != 0);
    let steps = if dynamic {
        (frame.seconds * HERTZ).ceil() as usize
    } else {
        0
    };
    if steps > 0 && rig.order.iter().any(|&i| i as usize >= count) {
        return Err(Error::Layout);
    }
    let blocks = Blocks::new(blocks, count * steps);
    let dt = if steps == 0 {
        0.0
    } else {
        frame.seconds / steps as f64
    };
    let joints = &mut rig.joints[..frame.constraints as usize];
    let reset = frame.reset != 0 || !dynamic;
    if steps > 0 || reset {
        for i in 0..=count {
            let mut body = rig.bodies.get(i);
            let goal = rig.bindings[i].target(frame.world, body.motion, palette, dt, reset)?;
            if reset {
                body.reset(&goal);
            }
            rig.goals[i] = goal;
        }
    }
    for step in 0..steps {
        let fraction = 1.0 / (steps - step) as f64;
        for (i, goal) in rig.goals.iter().enumerate() {
            rig.bodies.get(i).begin(goal, frame.gravity, dt, fraction);
        }
        for joint in &mut *joints {
            joint.reset();
        }
        for pass in 0..ITERATIONS {
            for joint in &mut *joints {
                joint.solve(&mut rig.bodies, dt)?;
            }
            if pass % 2 == 1 {
                contact::resolve(&mut rig.bodies, rig.order, &blocks, pass == 1)?;
            }
        }
        for i in 0..count {
            rig.bodies.get(i).finish(dt)?;
        }
    }
    publish(&mut rig, frame, inverse, overrides)
}

fn publish(
    rig: &mut Rig<'_>,
    frame: &Frame,
    inverse: DAffine3,
    overrides: &mut [Matrix],
) -> Result<usize> {
    let count = frame.layout.bodies as usize;
    overrides.fill([0.0; 16]);
    let mut driven = 0;
    for i in 0..count {
        let body = rig.bodies.get(i);
        let basis = DMat3::from_quat(body.motion.rotation);
        body.volume.axes = basis;
        let transform = DAffine3 {
            matrix3: basis * frame.layout.scale,
            translation: body.volume.center,
        } * rig.bindings[i].inverse;
        rig.transforms[i] = transform;
        if body.active() && body.motion.bone >= 0 {
            let target = overrides
                .get_mut(body.motion.bone as usize)
                .ok_or(Error::Layout)?;
            rig.bindings[i].write(transform, inverse, target)?;
            driven += 1;
        }
    }
    Ok(driven)
}

const _: () = assert!(size_of::<Frame>() == 152);
const _: () = assert!(size_of::<Impulse>() == 72);
const _: () = assert!(size_of::<DAffine3>() == 96);
