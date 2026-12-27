use crate::formats::scene::{Scene, TextureLookup};
use crate::schema::Result;

pub struct Materials<'a> {
    paths: &'a [String],
    ids: Vec<[Option<u32>; 2]>,
    current: u32,
    name: &'a str,
}

impl<'a> Materials<'a> {
    pub fn new(scene: &mut Scene, paths: &'a [String]) -> Self {
        let current = scene.material(u32::MAX, false);
        let mut ids = vec![[None; 2]; paths.len() + 1];
        ids[0][0] = Some(current);
        Self {
            paths,
            ids,
            current,
            name: "",
        }
    }

    pub fn select(&mut self, scene: &mut Scene, index: i32, blend: bool) -> Result<()> {
        let key = if (index as usize) < self.paths.len()
            && !self.paths[index as usize].trim().is_empty()
        {
            index as usize + 1
        } else {
            0
        };
        let path = if key == 0 { "" } else { &self.paths[key - 1] };
        let slot = &mut self.ids[key][usize::from(blend)];
        let next = match *slot {
            Some(id) => id,
            None => {
                let id = scene.material(u32::MAX, blend);
                let label = scene.label(path)?;
                scene.texture(id, label, TextureLookup::Packed);
                scene.name(id, label);
                *slot = Some(id);
                id
            }
        };
        if next != self.current {
            self.end(scene)?;
            self.current = next;
            self.name = path;
        }
        Ok(())
    }

    pub fn end(&self, scene: &mut Scene) -> Result<()> {
        scene.end(self.current, self.name, "")
    }
}
