use crate::schema::{Error, Result, read, write};
use bytemuck::{Pod, Zeroable};

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Part {
    first: u32,
    count: u32,
    arity: u32,
    alpha: u32,
    transmission: u32,
    same_binding: u32,
    same_morphs: u32,
}

impl Part {
    fn solid(&self) -> bool {
        self.alpha == 0 && self.transmission == 0
    }
}

#[repr(C)]
#[derive(Clone, Copy, Pod, Zeroable)]
struct Span {
    begin: u32,
    end: u32,
    indices: u32,
    depth_indices: u32,
}

pub fn prepare(input: &[u8], _: &[u8], _: &[u8], output: &mut [u8]) -> Result<usize> {
    let parts = read::<Part>(input)?;
    let spans = write::<Span>(output)?;
    if parts.len() > i32::MAX as usize {
        return Err(Error::Capacity);
    }
    let mut length = 0_usize;
    let mut depth = 0_usize;
    let mut previous: Option<&Part> = None;
    let mut end = 0;
    for (i, part) in parts.iter().enumerate() {
        if !(1..=3).contains(&part.arity)
            || part.alpha > 2
            || part.first < end
            || !part.count.is_multiple_of(part.arity)
        {
            return Err(Error::Input);
        }
        let continuation = part.first == end
            && part.count != 0
            && part.same_morphs != 0
            && part.solid()
            && previous.is_some_and(|p| p.count != 0 && p.solid() && p.arity == part.arity);
        end = part
            .first
            .checked_add(part.count)
            .filter(|&n| n <= i32::MAX as u32)
            .ok_or(Error::Input)?;
        if continuation {
            spans[depth].depth_indices += part.count;
        } else {
            depth = length;
        }
        if continuation && part.same_binding != 0 {
            let span = &mut spans[length - 1];
            span.end += 1;
            span.indices += part.count;
        } else {
            let span = spans.get_mut(length).ok_or(Error::Capacity)?;
            *span = Span {
                begin: i as u32,
                end: i as u32 + 1,
                indices: part.count,
                depth_indices: if continuation { 0 } else { part.count },
            };
            length += 1;
        }
        previous = Some(part);
    }
    Ok(length)
}
