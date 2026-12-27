use crate::formats::material::{Material, PACKED, Surface, Texture};
use crate::formats::vertices::Summary;
use crate::schema::{Error, Part, Result, Vertex};
use bytemuck::{Pod, Zeroable, cast_slice, cast_slice_mut};

#[derive(Clone, Copy, Default, PartialEq, Eq)]
#[repr(u32)]
pub enum Topology {
    Points,
    Lines,
    #[default]
    Triangles,
}

#[derive(Clone, Copy, Default, Pod, Zeroable)]
#[repr(C)]
pub struct Label {
    pub start: u32,
    pub length: u32,
}

#[derive(Clone, Copy, Pod, Zeroable)]
#[repr(C)]
struct Range {
    first: u32,
    count: u32,
    topology: u32,
    material: u32,
    name: Label,
    groups: Label,
}

#[repr(u32)]
pub enum TextureLookup {
    Packed,
    External,
    Direct,
}

#[derive(Default)]
pub struct Scene {
    pub vertices: Vec<Vertex>,
    pub summary: Summary,
    indices: Vec<u32>,
    count: u32,
    topology: Topology,
    ranges: Vec<Range>,
    assigned: usize,
    pub materials: Vec<Material>,
    pub textures: Vec<Texture>,
    pub surfaces: Vec<Surface>,
    pub images: Vec<u8>,
    pub layers: Vec<u32>,
    pub variants: Vec<Label>,
    pub anchors: Vec<u32>,
    pub animations: Vec<u32>,
    pub toon: Vec<crate::formats::material::Toon>,
    pub rig: crate::formats::rig::Rig,
    text: Vec<u8>,
    pub document: Vec<u32>,
    pub document_only: bool,
    pub samples: Vec<f32>,
    issues: Vec<[u32; 3]>,
}

const LIMIT: usize = i32::MAX as usize;

impl Scene {
    pub fn reserve(&mut self, vertices: usize) -> Result<()> {
        if vertices > LIMIT / size_of::<Vertex>() - self.vertices.len() {
            return Err(Error::Capacity);
        }
        self.vertices
            .try_reserve(vertices)
            .map_err(|_| Error::Capacity)
    }

    pub fn push(&mut self, vertex: Vertex) -> Result<u32> {
        let id = self.vertices.len();
        if id >= LIMIT / size_of::<Vertex>() {
            return Err(Error::Capacity);
        }
        self.summary.vertex(&vertex)?;
        self.vertices.push(vertex);
        Ok(id as u32)
    }

    pub fn string(&self, label: Label) -> Result<&str> {
        let start = label.start as usize;
        let data = self
            .text
            .get(start..start + label.length as usize)
            .ok_or(Error::Input)?;
        std::str::from_utf8(data).map_err(|_| Error::Input)
    }

    pub fn embed(&mut self, data: std::borrow::Cow<'_, [u8]>) -> Result<Label> {
        if data.is_empty() || self.images.len() + data.len() > LIMIT {
            return Err(Error::Input);
        }
        let label = Label {
            start: self.images.len() as u32,
            length: data.len() as u32,
        };
        if self.images.is_empty() {
            self.images = data.into_owned();
        } else {
            self.images.extend_from_slice(&data);
        }
        Ok(label)
    }

    pub fn label(&mut self, value: &str) -> Result<Label> {
        if self.text.len() + value.len() > LIMIT {
            return Err(Error::Capacity);
        }
        let label = Label {
            start: self.text.len() as u32,
            length: value.len() as u32,
        };
        self.text.extend_from_slice(value.as_bytes());
        Ok(label)
    }

    pub fn material(&mut self, color: u32, blend: bool) -> u32 {
        let id = self.materials.len() as u32;
        self.materials.push(Material::tint(color, blend));
        id
    }

    pub fn report(&mut self, kind: u32, message: &str) -> Result<()> {
        if self.issues.iter().any(|&[id, start, size]| {
            id == kind && &self.text[start as usize..(start + size) as usize] == message.as_bytes()
        }) {
            return Ok(());
        }
        let label = self.label(message)?;
        self.issues.push([kind, label.start, label.length]);
        Ok(())
    }

    pub fn name(&mut self, id: u32, name: Label) {
        self.materials[id as usize].name = name;
    }

    pub fn texture(&mut self, id: u32, path: Label, lookup: TextureLookup) {
        if path.length == 0 {
            return;
        }
        let material = &mut self.materials[id as usize];
        let mut texture = Texture::direct(path);
        texture.external = u32::from(matches!(lookup, TextureLookup::External));
        if matches!(lookup, TextureLookup::Packed) {
            material.flags |= PACKED;
        }
        if self.textures.last().is_none_or(|v| {
            v.path.start != path.start
                || v.path.length != path.length
                || v.external != texture.external
        }) {
            self.textures.push(texture);
        }
        material.texture = self.textures.len() as u32;
    }

    fn split(&mut self) {
        let first = self.ranges.last().map_or(0, |p| p.first + p.count);
        if self.count > first {
            self.ranges.push(Range {
                first,
                count: self.count - first,
                topology: self.topology as u32,
                ..Range::zeroed()
            });
        }
    }

    pub fn end(&mut self, material: u32, name: &str, groups: &str) -> Result<()> {
        self.split();
        if self.assigned == self.ranges.len() {
            return Ok(());
        }
        let name = self.label(name)?;
        let groups = self.label(groups)?;
        for range in &mut self.ranges[self.assigned..] {
            range.material = material;
            range.name = name;
            range.groups = groups;
        }
        self.assigned = self.ranges.len();
        Ok(())
    }

    fn select(&mut self, topology: Topology, extra: usize) -> Result<()> {
        if extra + self.count as usize > LIMIT / size_of::<u32>() {
            return Err(Error::Capacity);
        }
        if topology != self.topology {
            self.split();
            self.topology = topology;
        }
        Ok(())
    }

    pub fn sequential(&mut self, topology: Topology, count: usize) -> Result<()> {
        self.select(topology, count)?;
        if !self.indices.is_empty()
            || self.count as usize + count > self.vertices.len()
            || !count.is_multiple_of(topology as usize + 1)
        {
            return Err(Error::Input);
        }
        self.count += count as u32;
        Ok(())
    }

    pub fn indexed(&mut self, topology: Topology, indices: &[u32]) -> Result<()> {
        self.select(topology, indices.len())?;
        if !indices.len().is_multiple_of(topology as usize + 1)
            || indices.iter().any(|&i| i as usize >= self.vertices.len())
        {
            return Err(Error::Input);
        }
        if !self.indices.is_empty()
            || indices
                .iter()
                .enumerate()
                .any(|(i, &v)| v != self.count + i as u32)
        {
            if self.indices.is_empty() {
                self.indices.extend(0..self.count);
            }
            self.indices.extend_from_slice(indices);
        }
        self.count += indices.len() as u32;
        Ok(())
    }

    pub fn face(&mut self, ids: &[u32]) -> Result<glam::DVec3> {
        let size = crate::formats::polygon::size(ids);
        if size < 3 {
            let topology = match size {
                1 => Topology::Points,
                2 => Topology::Lines,
                _ => return Err(Error::Input),
            };
            self.indexed(topology, ids)?;
            return Ok(glam::DVec3::ZERO);
        }
        self.select(Topology::Triangles, (size - 2) * 3)?;
        crate::formats::polygon::emit(&self.vertices, &ids[..size], |tri| {
            if !self.indices.is_empty() || tri != [self.count, self.count + 1, self.count + 2] {
                if self.indices.is_empty() {
                    self.indices.extend(0..self.count);
                }
                self.indices.extend_from_slice(&tri);
            }
            self.count += 3;
        })
    }

    pub fn has_indices(&self) -> bool {
        self.count > 0
    }

    pub fn grid(&mut self, rows: usize, columns: usize, count: usize) -> Result<()> {
        let filled = crate::formats::grid::reconstruct(
            rows,
            columns,
            &self.document[3..3 + count],
            &mut self.vertices,
            &mut self.indices,
        )?;
        self.summary.filled(filled);
        self.count = self.indices.len() as u32;
        if self.count == 0 {
            return Ok(());
        }
        let mut used = vec![false; self.vertices.len()];
        for &index in &self.indices {
            used[index as usize] = true;
        }
        for (i, used) in used.into_iter().enumerate() {
            if !used {
                self.indexed(Topology::Points, &[i as u32])?;
            }
        }
        Ok(())
    }

    pub fn assign(&mut self, material: u32, count: u32) -> Result<i32> {
        if count == 0 {
            return Ok(-1);
        }
        let first = self
            .ranges
            .last()
            .map_or(0, |range| range.first + range.count);
        if !count.is_multiple_of(3) || count > self.count - first {
            return Err(Error::Input);
        }
        self.ranges.push(Range {
            first,
            count,
            topology: Topology::Triangles as u32,
            material,
            ..Range::zeroed()
        });
        self.assigned = self.ranges.len();
        Ok((self.assigned - 1) as i32)
    }

    fn finish(mut self) -> Result<Asset> {
        if self.count > 0 && self.ranges.is_empty() {
            let id = self.material(u32::MAX, false);
            self.end(id, "", "")?;
        }
        self.split();
        let n = self.vertices.len();
        self.rig.finish(n)?;
        if (self.count == 0 && (n != 0 || (self.rig.bones.is_empty() && !self.document_only)))
            || self.assigned != self.ranges.len()
            || self
                .ranges
                .iter()
                .any(|p| p.material as usize >= self.materials.len())
        {
            return Err(Error::Input);
        }
        let sequential = self.indices.is_empty();
        let count = self.count as usize;
        let mut draw = Indices::default();
        if !sequential
            && self
                .ranges
                .iter()
                .all(|p| p.topology == Topology::Triangles as u32)
            && self
                .ranges
                .iter()
                .any(|p| p.count >= 96 && self.materials[p.material as usize].alpha == 0)
        {
            let parts: Vec<_> = self
                .ranges
                .iter()
                .map(|p| Part {
                    first: p.first,
                    count: p.count,
                    opaque: u32::from(self.materials[p.material as usize].alpha == 0),
                })
                .collect();
            draw = if n <= 65536 {
                Indices::Short(vec![0; count])
            } else {
                Indices::Wide(vec![0; count])
            };
            crate::bake::index_buffer(
                cast_slice(&self.indices),
                cast_slice(&parts),
                cast_slice(&[n as u32]),
                draw.bytes(),
            )?;
        }
        let indices = match (n <= 65536, sequential) {
            (true, true) => Indices::Short((0..self.count).map(|v| v as u16).collect()),
            (false, true) => Indices::Wide((0..self.count).collect()),
            (true, false) => Indices::Short(
                std::mem::take(&mut self.indices)
                    .into_iter()
                    .map(|v| v as u16)
                    .collect(),
            ),
            (false, false) => Indices::Wide(std::mem::take(&mut self.indices)),
        };
        Ok(Asset {
            scene: self,
            sequential,
            indices,
            draw,
        })
    }
}

#[derive(Default)]
enum Indices {
    #[default]
    Empty,
    Short(Vec<u16>),
    Wide(Vec<u32>),
}

impl Indices {
    fn bytes(&mut self) -> &mut [u8] {
        match self {
            Self::Empty => &mut [],
            Self::Short(v) => cast_slice_mut(v),
            Self::Wide(v) => cast_slice_mut(v),
        }
    }
}

pub struct Asset {
    scene: Scene,
    sequential: bool,
    indices: Indices,
    draw: Indices,
}

impl Asset {
    pub fn decode(
        format: u32,
        input: &[u8],
        resources: &[u8],
        variant: Option<&str>,
        offset: &mut usize,
    ) -> Result<Self> {
        let mut scene = Scene::default();
        match format {
            1 => crate::formats::stl::decode(input, offset, &mut scene)?,
            2 => crate::formats::off::decode(input, offset, &mut scene)?,
            3 => crate::formats::ply::decode(input, offset, &mut scene)?,
            4 => crate::formats::threeds::decode(input, offset, &mut scene)?,
            5 => crate::formats::obj::decode(
                input,
                offset,
                &mut scene,
                crate::formats::resources::Resources::parse(resources)?,
            )?,
            6 | 7 => crate::formats::character::decode(format, input, offset, &mut scene)?,
            8..=10 => crate::formats::gltf::decode(
                format,
                input,
                crate::formats::resources::Resources::parse(resources)?,
                variant,
                &mut scene,
            )?,
            11 => crate::formats::blockbench::decode(input, &mut scene)?,
            15 => crate::formats::threemf::decode(input, &mut scene)?,
            16 => crate::formats::fbx::decode(input, &mut scene)?,
            14 => crate::formats::bedrock::decode(
                input,
                crate::formats::resources::Resources::parse(resources)?,
                &mut scene,
            )?,
            12 => crate::formats::block::decode(
                input,
                crate::formats::resources::Resources::parse(resources)?,
                &mut scene,
            )?,
            _ => return Err(Error::Unsupported),
        }
        scene.finish()
    }

    pub fn describe(&mut self, fields: &mut [u64]) -> Result<()> {
        let scene = &mut self.scene;
        let buffers: [&mut [u8]; _] = [
            cast_slice_mut(&mut scene.vertices),
            self.indices.bytes(),
            self.draw.bytes(),
            cast_slice_mut(&mut scene.ranges),
            cast_slice_mut(&mut scene.materials),
            &mut scene.text,
            cast_slice_mut(&mut scene.document),
            cast_slice_mut(&mut scene.samples),
            cast_slice_mut(&mut scene.issues),
            cast_slice_mut(&mut scene.textures),
            cast_slice_mut(&mut scene.surfaces),
            cast_slice_mut(&mut scene.toon),
            cast_slice_mut(&mut scene.rig.bones),
            cast_slice_mut(&mut scene.rig.bounds),
            cast_slice_mut(&mut scene.rig.weights),
            cast_slice_mut(&mut scene.rig.modes),
            cast_slice_mut(&mut scene.rig.uv),
            cast_slice_mut(&mut scene.rig.targets),
            cast_slice_mut(&mut scene.rig.ranges),
            cast_slice_mut(&mut scene.rig.offsets),
            cast_slice_mut(&mut scene.rig.directions),
            cast_slice_mut(&mut scene.rig.attributes),
            cast_slice_mut(&mut scene.rig.expressions),
            cast_slice_mut(&mut scene.rig.bodies),
            cast_slice_mut(&mut scene.rig.constraints),
            cast_slice_mut(&mut scene.rig.cloth),
            cast_slice_mut(&mut scene.rig.additional),
            cast_slice_mut(&mut scene.rig.tangents),
            scene.images.as_mut_slice(),
            cast_slice_mut(&mut scene.layers),
            cast_slice_mut(&mut scene.variants),
            cast_slice_mut(&mut scene.anchors),
            cast_slice_mut(&mut scene.animations),
        ];
        if fields.len() != 6 + 2 * buffers.len() {
            return Err(Error::Layout);
        }
        fields[1] = u64::from(scene.count) | (u64::from(self.sequential) << 32);
        fields[2..6].copy_from_slice(&bytemuck::cast::<_, [u64; 4]>(scene.summary.fields()));
        for (out, data) in fields[6..].as_chunks_mut::<2>().0.iter_mut().zip(buffers) {
            if data.len() > LIMIT {
                return Err(Error::Capacity);
            }
            out[0] = data.as_mut_ptr().expose_provenance() as u64;
            out[1] = data.len() as u64;
        }
        Ok(())
    }
}
