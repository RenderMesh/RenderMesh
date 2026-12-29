use crate::animation::sampling::Track;
use crate::formats::scene::{Label, Scene};
use crate::schema::{Error, Result};

pub struct MaterialTrack {
    pub material: u32,
    pub path: Label,
    pub width: u32,
    pub key: u32,
    pub emission: [f32; 4],
}

#[derive(Default)]
pub struct Clip {
    pub joints: Vec<Track>,
    pub morphs: Vec<[u32; 3]>,
    pub materials: Vec<MaterialTrack>,
    pub pool: Vec<u32>,
    pub duration: f32,
    pub looping: bool,
}

impl Clip {
    pub fn finish(mut self, scene: &mut Scene, name: Label) -> Result<()> {
        if self.joints.is_empty() && self.morphs.is_empty() && self.materials.is_empty() {
            return Ok(());
        }
        self.joints.sort_unstable_by_key(Track::index);
        self.morphs.sort_unstable_by_key(|m| m[0]);
        if self.joints.windows(2).any(|v| v[0].index() == v[1].index()) {
            return Err(Error::Input);
        }
        let mut end = 0u32;
        let mut width = 0u32;
        for &[first, count, _] in &self.morphs {
            if first < end || count == 0 {
                return Err(Error::Input);
            }
            end = first.checked_add(count).ok_or(Error::Input)?;
            width += count;
        }
        let joint_count = self.joints.last().map_or(0, |track| track.index() + 1);
        if joint_count as usize > scene.rig.bones.len() || end as usize > scene.rig.targets.len() {
            return Err(Error::Input);
        }
        let data = &mut scene.animations;
        data.extend([
            name.start,
            name.length,
            self.duration.to_bits(),
            u32::from(self.looping) | (u32::from(!self.materials.is_empty()) << 1),
            joint_count,
            end,
            self.morphs.len() as u32,
            self.pool.len() as u32,
        ]);
        if !self.materials.is_empty() {
            data.push(self.materials.len() as u32);
            for track in &self.materials {
                data.extend([
                    track.material,
                    track.path.start,
                    track.path.length,
                    track.width,
                ]);
                data.extend(track.emission.map(f32::to_bits));
                width = width.checked_add(track.width).ok_or(Error::Capacity)?;
            }
        }
        for &[first, count, _] in &self.morphs {
            data.extend([first, count]);
        }
        data.extend([self.joints.len() as u32, width]);
        data.extend_from_slice(bytemuck::cast_slice(&self.joints));
        data.extend(self.morphs.iter().map(|m| m[2]));
        data.extend(self.materials.iter().map(|m| m.key));
        data.extend(self.pool);
        Ok(())
    }
}
