use super::{Boxes, Face, Uv};
use crate::formats::scene::Scene;
use crate::schema::{Error, Result};
use glam::{Mat4, Vec3};

impl Boxes {
    pub fn sprite(
        &mut self,
        scene: &mut Scene,
        transform: Mat4,
        material: u32,
        joint: i32,
        pixel_depth: bool,
        image: &[u8],
    ) -> Result<()> {
        let (header, rgba) = image.split_first_chunk::<8>().ok_or(Error::Input)?;
        let [w, h] = bytemuck::pod_read_unaligned::<[u32; 2]>(header);
        if w == 0 || h == 0 || u64::from(w) * u64::from(h) != (rgba.len() / 4) as u64 {
            return Err(Error::Input);
        }
        let (sx, sy) = (w.div_ceil(1024), h.div_ceil(1024));
        let (width, height) = (w.div_ceil(sx) as usize, h.div_ceil(sy) as usize);
        let mut spans = vec![[0u16; 2]; 2 * (width + height)];
        crate::formats::texture::edges(
            rgba,
            &[],
            bytemuck::cast_slice(&[w, h, sx, sy]),
            bytemuck::cast_slice_mut(&mut spans),
        )?;
        let dx = 16. / width as f32;
        let dy = 16. / height as f32;
        let depth = if pixel_depth { 0.5 } else { dx * 0.5 };
        let mapping = |rect| {
            Some(Uv {
                material,
                rect,
                rotation: 0,
            })
        };
        self.push(
            scene,
            transform,
            Vec3::new(0., 0., -depth),
            Vec3::new(16., 16., depth),
            joint,
            |face, _| {
                Ok(match face {
                    Face::North => mapping([1., 0., 0., 1.]),
                    Face::South => mapping([0., 0., 1., 1.]),
                    _ => None,
                })
            },
        )?;
        for (face, base, horizontal) in [
            (Face::West, 0, false),
            (Face::East, width, false),
            (Face::Up, 2 * width, true),
            (Face::Down, 2 * width + height, true),
        ] {
            let (rows, size) = if horizontal {
                (height, width)
            } else {
                (width, height)
            };
            for (row, &[first, limit]) in spans[base..base + rows].iter().enumerate() {
                if limit == 0 {
                    continue;
                }
                let center = (row as f32 + 0.5) / rows as f32;
                let (first, limit) = (f32::from(first), f32::from(limit));
                let (start, end) = (first / size as f32, limit / size as f32);
                let (lo, hi, rect) = if horizontal {
                    let y = 16. - (row + usize::from(face == Face::Down)) as f32 * dy;
                    (
                        Vec3::new(first * dx, y, -depth),
                        Vec3::new(limit * dx, y, depth),
                        [start, center, end, center],
                    )
                } else {
                    let x = (row + usize::from(face == Face::East)) as f32 * dx;
                    (
                        Vec3::new(x, 16. - limit * dy, -depth),
                        Vec3::new(x, 16. - first * dy, depth),
                        [center, start, center, end],
                    )
                };
                self.push(scene, transform, lo, hi, joint, |side, _| {
                    Ok(if side == face { mapping(rect) } else { None })
                })?;
            }
        }
        Ok(())
    }
}
