use crate::formats::scene::Label;
use crate::schema::{Directions, Error, MorphDelta, Result};
use bytemuck::{Pod, Zeroable, cast_slice, cast_slice_mut};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Bone {
    pub name: Label,
    pub role: Label,
    pub parent: i32,
    pub bound: u32,
    pub rest: [f32; 16],
    pub inverse: [f32; 16],
}

impl Bone {
    pub fn at(name: Label, parent: i32, origin: glam::Vec3) -> Self {
        Self {
            name,
            parent,
            rest: glam::Mat4::from_translation(origin).to_cols_array(),
            ..Self::zeroed()
        }
    }
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Target {
    pub name: Label,
    pub radius: f32,
    pub weight: f32,
    pub first: u32,
    pub end: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Body {
    pub name: Label,
    pub bone: i32,
    pub group: u32,
    pub excluded: u32,
    pub shape: u32,
    pub size: [f32; 3],
    pub position: [f32; 3],
    pub rotation: [f32; 3],
    pub mass: f32,
    pub damping: f32,
    pub angular_damping: f32,
    pub rebound: f32,
    pub friction: f32,
    pub mode: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
pub struct Constraint {
    pub name: Label,
    pub kind: u32,
    pub first: i32,
    pub second: i32,
    pub position: [f32; 3],
    pub rotation: [f32; 3],
    pub min_travel: [f32; 3],
    pub max_travel: [f32; 3],
    pub min_angle: [f32; 3],
    pub max_angle: [f32; 3],
    pub linear: [f32; 3],
    pub angular: [f32; 3],
}

#[derive(Default)]
pub struct Rig {
    pub bones: Vec<Bone>,
    pub bounds: [u32; 2],
    pub weights: Vec<[u32; 4]>,
    pub additional: Vec<u32>,
    pub tangents: Vec<[i8; 4]>,
    pub modes: Vec<u32>,
    pub uv: Vec<[f32; 2]>,
    pub targets: Vec<Target>,
    pub ends: Vec<u32>,
    pub ranges: Vec<u32>,
    pub offsets: Vec<MorphDelta>,
    pub directions: Vec<Directions>,
    pub attributes: Vec<Directions>,
    pub expressions: Vec<u32>,
    pub bodies: Vec<Body>,
    pub constraints: Vec<Constraint>,
    pub cloth: Vec<u32>,
}

impl Rig {
    pub fn end(&mut self, name: Label, weight: f32) {
        self.ends.push(self.offsets.len() as u32);
        self.targets.push(Target {
            name,
            weight,
            ..Target::zeroed()
        });
    }

    pub fn finish(&mut self, vertices: usize) -> Result<()> {
        if !self.additional.is_empty() {
            let entries = std::mem::take(&mut self.additional);
            let mut source = entries.as_slice();
            self.additional = vec![0; vertices];
            self.additional.reserve(entries.len());
            while let &[vertex, info, ref rest @ ..] = source {
                let next = self.additional.len() as u32;
                *self
                    .additional
                    .get_mut(vertex as usize)
                    .ok_or(Error::Input)? = next;
                let (data, remaining) = rest
                    .split_at_checked((info & 65535) as usize)
                    .ok_or(Error::Input)?;
                self.additional.push(info);
                self.additional.extend_from_slice(data);
                source = remaining;
            }
            if !source.is_empty() {
                return Err(Error::Input);
            }
        }
        if !self.weights.is_empty()
            && (self.weights.len() != vertices || self.bounds[0] as usize >= self.bones.len())
        {
            return Err(Error::Input);
        }
        if self.offsets.is_empty() {
            return Ok(());
        }
        let count = self.offsets.len();
        if count > i32::MAX as usize / size_of::<MorphDelta>()
            || self.ends.len() != self.targets.len()
        {
            return Err(Error::Capacity);
        }
        let mut radii = vec![0.0; self.targets.len()];
        self.ranges.resize(vertices + 1, 0);
        let mut offsets = vec![MorphDelta::zeroed(); count];
        let mut directions = vec![[0; 8]; self.directions.len()];
        let mut attributes = vec![[0; 8]; self.attributes.len()];
        let written = crate::bake::morphs::bake_channels(
            [
                cast_slice(&self.ends),
                cast_slice(&self.offsets),
                cast_slice(&self.directions),
                cast_slice(&self.attributes),
            ],
            cast_slice_mut(&mut self.ranges),
            cast_slice_mut(&mut offsets),
            cast_slice_mut(&mut directions),
            cast_slice_mut(&mut attributes),
            cast_slice_mut(&mut radii),
        )?;
        let length = written / size_of::<MorphDelta>();
        offsets.truncate(length);
        directions.truncate(length);
        attributes.truncate(length);
        self.offsets = offsets;
        self.directions = directions;
        self.attributes = attributes;
        for (target, radius) in self.targets.iter_mut().zip(radii) {
            target.radius = radius;
        }
        Ok(())
    }
}

const _: () = assert!(size_of::<Bone>() == 152);
const _: () = assert!(size_of::<Target>() == 24);
const _: () = assert!(size_of::<Body>() == 84);
const _: () = assert!(size_of::<Constraint>() == 116);
