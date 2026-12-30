use crate::schema::{Error, Result};

const MAGIC: &[u8; 4] = b"RMSV";
const VERSION: u32 = 1;
const HEADER: usize = 20;
const MAX_TOTAL: usize = 32 << 20;
const MAX_RECORD: usize = 4 << 20;
const MAX_COUNT: u32 = 65_535;

fn number(bytes: &[u8]) -> Result<u32> {
    let (word, _) = bytes.split_first_chunk().ok_or(Error::Input)?;
    Ok(u32::from_le_bytes(*word))
}

fn validate(mut records: &[u8]) -> Result<u32> {
    if records.len() > MAX_TOTAL {
        return Err(Error::Capacity);
    }
    let mut count = 0;
    while !records.is_empty() {
        let bytes = number(records)? as usize;
        if !(1..=MAX_RECORD).contains(&bytes) || count >= MAX_COUNT {
            return Err(Error::Input);
        }
        records = records.get(4 + bytes..).ok_or(Error::Input)?;
        count += 1;
    }
    Ok(count)
}

pub fn pack(data: &[u8], _: &[u8], _: &[u8], out: &mut [u8]) -> Result<usize> {
    let count = validate(data)?;
    let total = HEADER + data.len();
    let bytes = out.get_mut(..total).ok_or(Error::Capacity)?;
    bytes[..4].copy_from_slice(MAGIC);
    bytes[4..8].copy_from_slice(&VERSION.to_le_bytes());
    bytes[8..12].copy_from_slice(&(data.len() as u32).to_le_bytes());
    bytes[12..16].copy_from_slice(&count.to_le_bytes());
    bytes[16..20].copy_from_slice(&adler2::adler32_slice(data).to_le_bytes());
    bytes[HEADER..].copy_from_slice(data);
    Ok(total)
}

pub fn unpack(bytes: &[u8], _: &[u8], _: &[u8], out: &mut [u8]) -> Result<usize> {
    let (header, data) = bytes.split_at_checked(HEADER).ok_or(Error::Layout)?;
    if &header[..4] != MAGIC || number(&header[4..])? != VERSION {
        return Err(Error::Unsupported);
    }
    if number(&header[8..])? as usize != data.len()
        || number(&header[12..])? != validate(data)?
        || number(&header[16..])? != adler2::adler32_slice(data)
    {
        return Err(Error::Input);
    }
    out.get_mut(..data.len())
        .ok_or(Error::Capacity)?
        .copy_from_slice(data);
    Ok(data.len())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn archive_rejects_partial_unknown_and_damaged_data_before_publishing() {
        let records = [3, 0, 0, 0, 5, 6, 7, 1, 0, 0, 0, 8];
        let mut packed = [0; 32];
        let mut plain = [0; 12];
        assert_eq!(pack(&records, &[], &[], &mut packed).unwrap(), 32);
        assert_eq!(unpack(&packed, &[], &[], &mut plain).unwrap(), 12);
        assert_eq!(records, plain);
        for i in 0..packed.len() {
            let mut bad = packed;
            bad[i] ^= 1;
            assert!(unpack(&bad, &[], &[], &mut plain).is_err());
            assert!(unpack(&packed[..i], &[], &[], &mut plain).is_err());
            assert_eq!(records, plain);
        }
        for input in [[0; 4], [0xff; 4], [1, 0, 0, 0]] {
            assert!(pack(&input, &[], &[], &mut packed).is_err());
        }
    }
}
