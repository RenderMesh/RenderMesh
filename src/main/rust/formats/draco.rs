use crate::schema::{Error, Result, read};
use draco_core::{DataType, DecoderBuffer, Mesh, MeshDecoder, PointIndex};

const SIZE_LIMIT: usize = 256 << 20;

fn scalar(component: u32) -> Result<DataType> {
    match component {
        5120 => Ok(DataType::Int8),
        5121 => Ok(DataType::Uint8),
        5122 => Ok(DataType::Int16),
        5123 => Ok(DataType::Uint16),
        5125 => Ok(DataType::Uint32),
        5126 => Ok(DataType::Float32),
        _ => Err(Error::Layout),
    }
}

fn attribute(mesh: &Mesh, field: &[u32; 3], output: &mut [u8]) -> Result<usize> {
    let &[id, component, width] = field;
    let source = mesh.attribute_by_unique_id(id).ok_or(Error::Input)?;
    let kind = scalar(component)?;
    if !(1..=4).contains(&width)
        || u32::from(source.num_components()) != width
        || source.data_type() != kind
    {
        return Err(Error::Input);
    }
    let stride = width as usize * kind.byte_length();
    let length = stride * mesh.num_points();
    let target = output.get_mut(..length).ok_or(Error::Capacity)?;
    if source.is_mapping_identity()
        && source.byte_stride() == stride as i64
        && source.byte_offset() == 0
    {
        target.copy_from_slice(source.buffer().data().get(..length).ok_or(Error::Input)?);
    } else {
        for (i, dst) in target.chunks_mut(stride).enumerate() {
            dst.copy_from_slice(
                source
                    .value_bytes(PointIndex(i as u32))
                    .ok_or(Error::Input)?,
            );
        }
    }
    Ok(length)
}

pub fn decode(input: &[u8], _: &[u8], header: &[u8], output: &mut [u8]) -> Result<usize> {
    let &[points, corners, mode, component, ref attributes @ ..] = read::<u32>(header)? else {
        return Err(Error::Layout);
    };
    let (fields, extra) = attributes.as_chunks::<3>();
    if !input.starts_with(b"DRACO")
        || input.len() > SIZE_LIMIT
        || output.len() > SIZE_LIMIT
        || points == 0
        || corners < 3
        || !matches!(mode, 4 | 5)
        || (mode == 4 && !corners.is_multiple_of(3))
        || fields.is_empty()
        || !extra.is_empty()
    {
        return Err(Error::Input);
    }
    let mut mesh = Mesh::new();
    MeshDecoder::new()
        .decode(&mut DecoderBuffer::new(input), &mut mesh)
        .map_err(|_| Error::Input)?;
    let indices = mesh.faces().as_flattened();
    if mesh.num_points() != points as usize
        || indices.is_empty()
        || (mode == 4 && indices.len() != corners as usize)
        || (mode == 5 && mesh.num_faces() > corners as usize - 2)
    {
        return Err(Error::Input);
    }
    let mut start = 0;
    for field in fields {
        start += attribute(&mesh, field, &mut output[start..])?;
    }
    let (size, max) = match component {
        5121 => (1, u8::MAX as u32),
        5123 => (2, u16::MAX as u32),
        5125 => (4, u32::MAX),
        _ => return Err(Error::Layout),
    };
    let end = start + indices.len() * size;
    let target = output.get_mut(start..end).ok_or(Error::Capacity)?;
    for (&PointIndex(id), out) in indices.iter().zip(target.chunks_mut(size)) {
        if id >= points || id > max {
            return Err(Error::Input);
        }
        out.copy_from_slice(&id.to_le_bytes()[..size]);
    }
    Ok(end)
}
