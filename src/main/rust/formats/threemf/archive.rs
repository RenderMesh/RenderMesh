use super::xml::{self, Node};
use crate::formats::scene::{Label, Scene};
use crate::schema::{Error, Result};
use flate2::bufread::DeflateDecoder;
use rawzip::{CompressionMethod, ZipArchive, ZipArchiveEntryWayfinder, ZipSliceArchive};
use std::borrow::Cow;
use std::collections::HashMap;
use std::io::Read;

struct Entry {
    location: ZipArchiveEntryWayfinder,
    method: CompressionMethod,
    size: u64,
    crc: u32,
}

pub struct Archive<'a> {
    archive: ZipSliceArchive<&'a [u8]>,
    directory: HashMap<String, Entry>,
    images: HashMap<String, Label>,
    budget: usize,
}

fn key(path: &str) -> Result<String> {
    let mut decoded = Vec::with_capacity(path.len());
    let mut chars = path.as_bytes();
    while let Some((&byte, tail)) = chars.split_first() {
        chars = tail;
        if byte == b'%'
            && let [a, b, rest @ ..] = tail
            && let (Some(high), Some(low)) = ((*a as char).to_digit(16), (*b as char).to_digit(16))
        {
            decoded.push((high * 16 + low) as u8);
            chars = rest;
        } else {
            decoded.push(byte);
        }
    }
    let name = std::str::from_utf8(&decoded).map_err(|_| Error::Input)?;
    let mut parts = Vec::new();
    for part in name.split(['/', '\\']) {
        match part {
            "" | "." => {}
            ".." => {
                parts.pop().ok_or(Error::Input)?;
            }
            _ if part.contains('\0') => return Err(Error::Input),
            _ => parts.push(part),
        }
    }
    if parts.is_empty() {
        return Err(Error::Input);
    }
    Ok(parts.join("/").to_lowercase())
}

impl<'a> Archive<'a> {
    pub fn open(data: &'a [u8]) -> Result<Self> {
        let archive = ZipArchive::from_slice(data).map_err(|_| Error::Input)?;
        let mut entries = archive.entries();
        let mut directory = HashMap::new();
        while let Some(item) = entries.next_entry().map_err(|_| Error::Input)? {
            if item.is_dir() {
                continue;
            }
            let path =
                key(std::str::from_utf8(item.file_path().as_bytes()).map_err(|_| Error::Input)?)?;
            let entry = Entry {
                location: item.wayfinder(),
                method: item.compression_method(),
                size: item.uncompressed_size_hint(),
                crc: item.crc32(),
            };
            if item.flags().is_encrypted() || directory.insert(path, entry).is_some() {
                return Err(Error::Input);
            }
        }
        Ok(Self {
            archive,
            directory,
            images: HashMap::new(),
            budget: 128 << 20,
        })
    }

    pub fn root(&mut self, scene: &mut Scene) -> Result<String> {
        if self.directory.contains_key("_rels/.rels") {
            let rels = self.document("_rels/.rels", scene)?;
            if let Some(entry) = rels
                .children
                .iter()
                .find(|n| n.attr("Type").ends_with("/3dmodel"))
            {
                return key(entry.attr("Target"));
            }
        }
        Ok("3d/3dmodel.model".to_owned())
    }

    pub fn resolve(&self, owner: &str, path: &str) -> Result<String> {
        if !path.starts_with('/')
            && let Some((dir, _)) = owner.rsplit_once('/')
        {
            let local = key(&format!("{dir}/{path}"))?;
            if self.directory.contains_key(&local) {
                return Ok(local);
            }
        }
        key(path)
    }

    fn read(&mut self, name: &str) -> Result<Cow<'_, [u8]>> {
        let entry = self.directory.get(name).ok_or(Error::Input)?;
        if entry.size == 0 || entry.size > self.budget as u64 {
            return Err(Error::Capacity);
        }
        let size = entry.size as usize;
        self.budget -= size;
        let local = self
            .archive
            .get_entry(entry.location)
            .map_err(|_| Error::Input)?;
        let bytes = match entry.method {
            CompressionMethod::STORE => Cow::Borrowed(local.data()),
            CompressionMethod::DEFLATE => {
                let mut decoder = DeflateDecoder::new(local.data());
                let mut output = vec![0; size];
                decoder.read_exact(&mut output).map_err(|_| Error::Input)?;
                if decoder.read(&mut [0]).map_err(|_| Error::Input)? != 0
                    || decoder.total_in() != local.data().len() as u64
                {
                    return Err(Error::Input);
                }
                Cow::Owned(output)
            }
            _ => return Err(Error::Unsupported),
        };
        if bytes.len() != size || rawzip::crc32(&bytes) != entry.crc {
            return Err(Error::Input);
        }
        Ok(bytes)
    }

    pub fn document(&mut self, path: &str, scene: &mut Scene) -> Result<Node> {
        let data = self.read(path)?;
        xml::parse(&data, path, scene)
    }

    pub fn image(&mut self, path: &str, scene: &mut Scene) -> Result<Label> {
        if let Some(&label) = self.images.get(path) {
            return Ok(label);
        }
        let label = scene.embed(self.read(path)?)?;
        self.images.insert(path.to_owned(), label);
        Ok(label)
    }
}
