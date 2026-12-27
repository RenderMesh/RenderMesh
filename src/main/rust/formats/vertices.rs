use crate::schema::{Error, Result, Vertex, write};
use glam::Vec3;

pub struct VertexBlock<'a> {
    pub vertices: &'a mut [Vertex],
    pub summary: Summary,
    fields: &'a mut [u32],
}

impl<'a> VertexBlock<'a> {
    pub fn open(output: &'a mut [u8], count: usize) -> Result<Self> {
        let bytes = count
            .checked_mul(size_of::<Vertex>())
            .ok_or(Error::Capacity)?;
        if count == 0 || output.len().checked_sub(bytes) != Some(32) {
            return Err(Error::Capacity);
        }
        let (vertices, summary) = output.split_at_mut(bytes);
        Ok(Self {
            vertices: write(vertices)?,
            summary: Summary::default(),
            fields: write(summary)?,
        })
    }

    pub fn finish(self) -> usize {
        self.fields.copy_from_slice(&self.summary.fields());
        size_of_val(self.vertices)
    }
}

pub struct Summary {
    min: Vec3,
    max: Vec3,
    missing: u32,
    flags: u32,
}

impl Default for Summary {
    fn default() -> Self {
        Self {
            min: Vec3::splat(f32::INFINITY),
            max: Vec3::splat(f32::NEG_INFINITY),
            missing: 0,
            flags: 0,
        }
    }
}

impl Summary {
    pub fn fields(&self) -> [u32; 8] {
        let mut fields = [0; 8];
        fields[..3].copy_from_slice(&self.min.to_array().map(f32::to_bits));
        fields[3..6].copy_from_slice(&self.max.to_array().map(f32::to_bits));
        fields[6] = self.missing;
        fields[7] = self.flags;
        fields
    }

    pub fn vertex(&mut self, vertex: &Vertex) -> Result<()> {
        let p = Vec3::from_array(vertex.position);
        if !p.is_finite() || !vertex.uv.into_iter().all(f32::is_finite) {
            return Err(Error::Input);
        }
        self.include(p, vertex.color, vertex.normal);
        Ok(())
    }

    pub fn filled(&mut self, count: u32) {
        self.missing -= count;
    }

    pub fn translucent(&self) -> bool {
        self.flags & 2 != 0
    }

    pub fn include(&mut self, p: Vec3, color: u32, normal: [i8; 4]) {
        self.min = self.min.min(p);
        self.max = self.max.max(p);
        self.missing += u32::from(normal == [0; 4]);
        self.flags |= u32::from(color != u32::MAX) | (u32::from(color >> 24 != 255) << 1);
    }
}

pub fn color(channels: [f32; 4]) -> u32 {
    u32::from_le_bytes(channels.map(|v| (v.clamp(0.0, 1.0) * 255.0 + 0.5) as u8))
}

pub fn snorm(direction: Vec3, sign: f32) -> [i8; 4] {
    direction
        .extend(sign)
        .to_array()
        .map(|x| (x.clamp(-1.0, 1.0) * 127.0) as i8)
}
