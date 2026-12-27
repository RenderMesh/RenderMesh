use crate::formats::binary::Reader;
use crate::schema::{Error, Result};
use std::collections::{HashMap, HashSet};

pub struct Requests<'a> {
    bytes: &'a mut [u8],
    size: usize,
}

impl Requests<'_> {
    pub(crate) fn append(&mut self, bytes: &[u8]) -> Result<()> {
        let next = self
            .size
            .checked_add(bytes.len())
            .filter(|n| *n <= i32::MAX as usize)
            .ok_or(Error::Capacity)?;
        if let Some(slot) = self.bytes.get_mut(self.size..next) {
            slot.copy_from_slice(bytes);
        }
        self.size = next;
        Ok(())
    }

    pub(crate) fn path(&mut self, kind: u32, skip: usize, path: &str) -> Result<()> {
        self.append(&kind.to_le_bytes())?;
        self.append(&(skip as u32).to_le_bytes())?;
        self.append(&(path.len() as u32).to_le_bytes())?;
        self.append(path.as_bytes())
    }

    pub fn document(&mut self, path: &str, alternatives: usize) -> Result<()> {
        self.path(0, alternatives, path)
    }
    pub fn file(&mut self, path: &str) -> Result<()> {
        self.path(2, 0, path)
    }
    pub fn image(&mut self, path: &str) -> Result<()> {
        self.path(1, 0, path)
    }
}

pub fn list(data: &[u8], path: &[u8], meta: &[u8], out: &mut [u8]) -> Result<usize> {
    let [format, stage] = *crate::schema::read::<u32>(meta)? else {
        return Err(Error::Layout);
    };
    let mut requests = Requests {
        bytes: out,
        size: 0,
    };
    let name = || std::str::from_utf8(path).map_err(|_| Error::Input);
    match (format, stage) {
        (8..=10, 0) => crate::formats::gltf::dependencies(data, format, &mut requests)?,
        (5, 0) => crate::formats::obj::libraries(data, &mut requests)?,
        (5, 1) => crate::formats::obj::images(name()?, data, &mut requests)?,
        (13, 0) => crate::formats::catalog::items(data, &mut requests)?,
        (13, 1) => crate::formats::catalog::atlas(data, &mut requests)?,
        (13, 2) => crate::formats::bedrock::palette::index(data, &mut requests)?,
        (13, 3) => crate::formats::bedrock::palette::texture_set(data, &mut requests)?,
        (14, 0) => {
            crate::formats::bedrock::dependencies(data, Resources::parse(path)?, &mut requests)?
        }
        (12, 0) => crate::formats::block::dependencies(data, name()?, &mut requests)?,
        (12, 1) => crate::formats::block::layers(data, Resources::parse(path)?, &mut requests)?,
        _ => return Err(Error::Unsupported),
    }
    Ok(requests.size)
}

#[derive(Default)]
pub struct Resources<'a> {
    pub documents: HashMap<&'a str, &'a [u8]>,
    pub images: HashSet<&'a str>,
}

impl<'a> Resources<'a> {
    pub fn parse(bytes: &'a [u8]) -> Result<Self> {
        let mut input = Reader::new(bytes);
        let mut items = Self::default();
        while input.remaining() > 0 {
            let length = input.u32()? as usize;
            let size = input.u32()?;
            let name = std::str::from_utf8(input.slice(length)?).map_err(|_| Error::Input)?;
            if size == u32::MAX {
                items.images.insert(name);
            } else {
                items.documents.insert(name, input.slice(size as usize)?);
            }
        }
        Ok(items)
    }
}
