use crate::formats::polygon;
use crate::schema::{Error, Result, Vertex};

#[derive(Clone, Copy, PartialEq)]
pub(super) enum Primitive {
    Cloud,
    Points,
    Lines,
    LineStrip,
    Triangles,
    Strip,
    Fan,
    Polygons,
    Polylist,
}

impl Primitive {
    pub fn parse(id: u32) -> Result<Self> {
        Ok(match id {
            0 => Self::Cloud,
            1 => Self::Points,
            2 => Self::Lines,
            3 => Self::LineStrip,
            4 => Self::Triangles,
            5 => Self::Strip,
            6 => Self::Fan,
            7 => Self::Polygons,
            8 => Self::Polylist,
            _ => return Err(Error::Layout),
        })
    }
}

pub(super) struct Elements<'a> {
    pub output: &'a mut [u32],
    pub used: usize,
    pub reverse: bool,
}

impl Elements<'_> {
    fn push(&mut self, ids: &[u32]) -> Result<()> {
        let end = self.used + ids.len();
        self.output
            .get_mut(self.used..end)
            .ok_or(Error::Capacity)?
            .copy_from_slice(ids);
        self.used = end;
        Ok(())
    }

    fn face(&mut self, vertices: &[Vertex], ids: &mut [u32]) -> Result<()> {
        if self.reverse {
            ids.reverse();
        }
        let size = polygon::size(ids);
        if size < 3 {
            return Err(Error::Input);
        }
        if size == 3 {
            return self.push(&ids[..3]);
        }
        if self.output.len() - self.used < 3 * (size - 2) {
            return Err(Error::Capacity);
        }
        polygon::emit(vertices, &ids[..size], |triangle| {
            self.output[self.used..self.used + 3].copy_from_slice(&triangle);
            self.used += 3;
        })?;
        Ok(())
    }

    pub fn emit(
        &mut self,
        mode: Primitive,
        vertices: &[Vertex],
        mut ids: &mut [u32],
        counts: &[u32],
    ) -> Result<()> {
        use Primitive::*;
        match mode {
            Cloud | Points => self.push(ids),
            Lines if ids.len().is_multiple_of(2) => self.push(ids),
            LineStrip if ids.len() >= 2 => {
                for edge in ids.windows(2) {
                    self.push(edge)?;
                }
                Ok(())
            }
            Triangles if ids.len().is_multiple_of(3) => {
                if self.reverse {
                    for face in ids.as_chunks_mut::<3>().0 {
                        face.swap(0, 1);
                    }
                }
                self.push(ids)
            }
            Strip | Fan => {
                for i in 2..ids.len() {
                    let a = if mode == Fan { ids[0] } else { ids[i - 2] };
                    let b = ids[i - 1];
                    let triangle = if self.reverse ^ (mode == Strip && i % 2 == 1) {
                        [b, a, ids[i]]
                    } else {
                        [a, b, ids[i]]
                    };
                    self.push(&triangle)?;
                }
                Ok(())
            }
            Polygons => self.face(vertices, ids),
            Polylist => {
                for &count in counts {
                    let (polygon, rest) = ids
                        .split_at_mut_checked(count as usize)
                        .ok_or(Error::Input)?;
                    self.face(vertices, polygon)?;
                    ids = rest;
                }
                if !ids.is_empty() {
                    return Err(Error::Input);
                }
                Ok(())
            }
            _ => Err(Error::Input),
        }
    }
}
