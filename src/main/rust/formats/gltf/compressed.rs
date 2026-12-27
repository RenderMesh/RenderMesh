use super::accessor::{Attribute, Layout, UNSIGNED_INT, UNSIGNED_SHORT};
use super::document::Document;
use crate::formats::json::*;
use crate::schema::{Error, Result};
use std::collections::HashMap;

pub(super) struct Draco {
    data: Vec<u8>,
    attributes: HashMap<usize, (Layout, usize)>,
    indices: Layout,
    offset: usize,
}

impl Draco {
    pub fn decode(doc: &Document<'_>, primitive: &Value, ext: &Value) -> Result<Self> {
        let mode = primitive.uint("mode", 4)?;
        let input = primitive.required("attributes")?;
        let points = doc.layout(input.id("POSITION")?)?.count;
        let mut indices = match primitive.index_of("indices")? {
            Some(id) => doc.layout(id)?,
            None => Layout::indices(
                if points <= 65536 {
                    UNSIGNED_SHORT
                } else {
                    UNSIGNED_INT
                },
                points,
            )?,
        };
        if indices.count < 3 || indices.width != 1 || !matches!(mode, 4 | 5) {
            return Err(Error::Input);
        }
        let mut header = vec![points, indices.count, mode, indices.kind];
        let mut attributes = HashMap::new();
        let mut offset = 0usize;
        for (name, key) in ext
            .required("attributes")?
            .as_object()
            .ok_or(Error::Input)?
        {
            let id = input.id(name)?;
            let field = doc.layout(id)?;
            if field.count != points
                || field.width > 4
                || attributes.insert(id, (field, offset)).is_some()
            {
                return Err(Error::Input);
            }
            offset = offset.checked_add(field.size()?).ok_or(Error::Capacity)?;
            header.extend([key.unsigned()?, field.kind, field.width]);
        }
        let mut largest = indices;
        if mode == 5 {
            largest.count = (indices.count - 2).checked_mul(3).ok_or(Error::Capacity)?;
        }
        let size = offset.checked_add(largest.size()?).ok_or(Error::Capacity)?;
        let data = doc.view(ext.id("bufferView")?)?;
        doc.claim(size)?;
        let mut bytes = vec![0; size];
        let end =
            crate::formats::draco::decode(data, &[], bytemuck::cast_slice(&header), &mut bytes)?;
        bytes.truncate(end);
        indices.count = ((end - offset) / indices.stride as usize) as u32;
        Ok(Self {
            data: bytes,
            attributes,
            indices,
            offset,
        })
    }
    pub fn field(&self, id: usize) -> Option<Result<Attribute<'_>>> {
        self.attributes
            .get(&id)
            .map(|&(layout, offset)| layout.open(&self.data[offset..]))
    }
    pub fn indices(&self) -> Result<Attribute<'_>> {
        self.indices.open(&self.data[self.offset..])
    }
}
