use crate::formats::scene::{Scene, Topology};
use crate::formats::vertices::{VertexBlock, snorm};
use crate::schema::{Error, Result, Vertex, read, write};
use glam::{Mat3, Mat4, Vec3};

mod clip;
pub mod lattice;
pub mod level_set;
mod program;
pub mod revolution;

enum Output<'a> {
    Fixed(VertexBlock<'a>, &'a mut [u32]),
    Scene(&'a mut Scene),
}

pub(crate) struct Surface<'a> {
    output: Output<'a>,
    vertex_count: usize,
    index_count: usize,
    base: u32,
    world: Mat4,
    normals: Mat3,
    reverse: bool,
}

impl Surface<'_> {
    fn vertex(&mut self, point: Vec3, normal: Vec3, color: u32) -> Result<u32> {
        let index = self.vertex_count;
        self.vertex_count += 1;
        let position = self.world.transform_point3(point);
        let direction = (self.normals * normal).normalize_or_zero();
        if !position.is_finite() || !normal.is_finite() {
            return Err(Error::Input);
        }
        let vertex = Vertex {
            position: position.to_array(),
            normal: snorm(direction, 0.),
            color,
            uv: [0.; 2],
        };
        match &mut self.output {
            Output::Scene(scene) => return scene.push(vertex),
            Output::Fixed(block, _) => {
                if let Some(slot) = block.vertices.get_mut(index) {
                    *slot = vertex;
                    block.summary.include(position, color, vertex.normal);
                }
            }
        }
        self.base
            .checked_add(u32::try_from(index).map_err(|_| Error::Capacity)?)
            .ok_or(Error::Capacity)
    }

    fn triangle(&mut self, a: u32, b: u32, c: u32) -> Result<()> {
        if a == b || b == c || c == a {
            return Ok(());
        }
        let ids = if self.reverse { [a, c, b] } else { [a, b, c] };
        match &mut self.output {
            Output::Scene(s) => s.indexed(Topology::Triangles, &ids)?,
            Output::Fixed(_, indices) => {
                if let Some(face) = indices.get_mut(self.index_count..self.index_count + 3) {
                    face.copy_from_slice(&ids)
                }
            }
        }
        self.index_count += 3;
        Ok(())
    }

    fn quality(&self, a: u32, b: u32, c: u32) -> f32 {
        let stored = match &self.output {
            Output::Scene(s) => &s.vertices[self.base as usize..],
            Output::Fixed(block, _) => &*block.vertices,
        };
        if (a.max(b).max(c) - self.base) as usize >= stored.len() {
            return 1.0;
        }
        let vertices = [a, b, c].map(|i| &stored[(i - self.base) as usize]);
        let [p, q, r] = vertices.map(|v| Vec3::from_array(v.position));
        let cross = (q - p).cross(r - p);
        let extent = (q - p).length_squared().max((r - p).length_squared());
        if cross.length_squared() <= (extent * f32::EPSILON).powi(2) {
            return f32::NEG_INFINITY;
        }
        let normal = vertices
            .iter()
            .map(|v| {
                let [x, y, z, _] = v.normal;
                Vec3::new(x as f32, y as f32, z as f32)
            })
            .sum::<Vec3>();
        let score = cross.dot(normal) / extent.max((r - q).length_squared());
        if self.reverse { -score } else { score }
    }

    fn oriented_triangle(&mut self, a: u32, b: u32, c: u32) -> Result<()> {
        let score = self.quality(a, b, c);
        if score >= 0.0 {
            self.triangle(a, b, c)?;
        } else if score.is_finite() {
            self.triangle(a, c, b)?;
        }
        Ok(())
    }

    fn quad(&mut self, a: u32, b: u32, c: u32, d: u32) -> Result<()> {
        let ac = self.quality(a, b, c).min(self.quality(a, c, d));
        let bd = self.quality(a, b, d).min(self.quality(b, c, d));
        if ac >= bd {
            self.triangle(a, b, c)?;
            self.triangle(a, c, d)?;
        } else {
            self.triangle(a, b, d)?;
            self.triangle(b, c, d)?;
        }
        Ok(())
    }
}

pub(crate) fn draw(
    scene: &mut Scene,
    world: Mat4,
    emit: impl FnOnce(&mut Surface<'_>) -> Result<()>,
) -> Result<()> {
    let linear = Mat3::from_mat4(world);
    let normals = linear.inverse().transpose();
    if !world.is_finite() || !normals.is_finite() {
        return Err(Error::Input);
    }
    let base = scene.vertices.len() as u32;
    emit(&mut Surface {
        output: Output::Scene(scene),
        vertex_count: 0,
        index_count: 0,
        base,
        world,
        normals,
        reverse: linear.determinant() < 0.,
    })
}

fn generate(
    header: &[u8],
    vertices: &mut [u8],
    indices: &mut [u8],
    emit: impl FnOnce(&mut Surface<'_>, &[u32]) -> Result<()>,
) -> Result<usize> {
    let (matrix, settings) = read::<u32>(header)?
        .split_at_checked(16)
        .ok_or(Error::Layout)?;
    let (&base, settings) = settings.split_first().ok_or(Error::Layout)?;
    let world = Mat4::from_cols_array(&std::array::from_fn(|i| f32::from_bits(matrix[i])));
    let linear = Mat3::from_mat4(world);
    if !world.is_finite() || !linear.inverse().is_finite() {
        return Err(Error::Input);
    }
    let capacity = vertices.len().checked_sub(32).ok_or(Error::Layout)? / size_of::<Vertex>();
    let mut surface = Surface {
        output: Output::Fixed(VertexBlock::open(vertices, capacity)?, write(indices)?),
        vertex_count: 0,
        index_count: 0,
        base,
        world,
        normals: linear.inverse().transpose(),
        reverse: linear.determinant() < 0.0,
    };
    emit(&mut surface, settings)?;
    let count = surface.vertex_count;
    let used = surface.index_count;
    if count > i32::MAX as usize || used > i32::MAX as usize {
        return Err(Error::Capacity);
    }
    if let Output::Fixed(block, target) = surface.output
        && count <= capacity
        && used <= target.len()
    {
        let size = block.finish();
        vertices.copy_within(size..size + 32, count * size_of::<Vertex>());
    }
    Ok((count << 32) | used)
}
