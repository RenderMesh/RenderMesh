use crate::schema::{Error, Result};
use miniz_oxide::inflate::decompress_slice_iter_to_slice;
use miniz_oxide::inflate::stream::{InflateState, inflate};
use miniz_oxide::{DataFormat, MZFlush, MZStatus};

const MAX_CHANGES: usize = 256;
const HISTORY: usize = 72;
const MAX_OUTPUT: usize = 8 << 20;
const WORK_LIMIT: usize = 512 << 20;

struct Layout {
    tag: u8,
    components: usize,
    limit: usize,
    normal: bool,
    length: usize,
}

#[derive(Clone)]
struct Candidate {
    stream: Box<InflateState>,
    choices: [u8; MAX_CHANGES],
    history: [u8; HISTORY],
    written: usize,
    score: f64,
}

impl Candidate {
    fn new(flexible: bool) -> Self {
        Self {
            stream: InflateState::new_boxed(if flexible {
                DataFormat::ZLibIgnoreChecksum
            } else {
                DataFormat::Zlib
            }),
            choices: [0; MAX_CHANGES],
            history: [0; HISTORY],
            written: 0,
            score: 0.0,
        }
    }

    fn rank(&self) -> f64 {
        self.score / self.written.max(1) as f64
    }

    fn extend(
        &mut self,
        input: &[u8],
        layout: &Layout,
        scratch: &mut [u8],
        last: bool,
        budget: &mut usize,
    ) -> Option<()> {
        let prefix = self.written.min(HISTORY);
        scratch[..prefix].copy_from_slice(&self.history[..prefix]);
        let available = (layout.length - self.written + 1).min(*budget);
        let output = &mut scratch[prefix..prefix + available];
        let result = inflate(&mut self.stream, input, output, MZFlush::None);
        *budget = budget.saturating_sub(result.bytes_written + input.len() + 256);
        let status = result.status.ok()?;
        if result.bytes_consumed != input.len()
            || result.bytes_written >= available
            || (status == MZStatus::StreamEnd) != last
        {
            return None;
        }
        let end = prefix + result.bytes_written;
        let start = self.written - prefix;
        let data = &scratch[..end];
        self.score += layout.score(data, start, self.written)?;
        self.written += result.bytes_written;
        let saved = end.min(HISTORY);
        self.history[..saved].copy_from_slice(&data[end - saved..]);
        (!last || self.written == layout.length).then_some(())
    }
}

impl Layout {
    fn score(&self, data: &[u8], start: usize, previous: usize) -> Option<f64> {
        let width = if self.tag == b'd' { 8 } else { 4 };
        let offset = start.next_multiple_of(width) - start;
        let base = (start + offset) / width;
        let mut values = [0.0; 8];
        let mut score = 0.0;
        for (i, bytes) in data.get(offset..)?.chunks_exact(width).enumerate() {
            let index = base + i;
            let x = match self.tag {
                b'd' => f64::from_le_bytes(bytes.try_into().ok()?),
                b'f' => f32::from_le_bytes(bytes.try_into().ok()?) as f64,
                _ => i32::from_le_bytes(bytes.try_into().ok()?) as f64,
            };
            let lane = i % self.components;
            let last = values[lane];
            let delta = x - last;
            let change = delta - values[lane + self.components];
            values[lane] = x;
            values[lane + self.components] = delta;
            if index < previous / width {
                continue;
            }
            if self.tag == b'i' {
                let v = x as i32;
                let raw = if v < 0 { !v } else { v };
                if self.limit > 0 && raw as usize >= self.limit {
                    return None;
                }
                score += delta.abs().ln_1p() + 0.5 * (change.abs() * 20.0).ln_1p();
            } else {
                if !x.is_finite() || (x as f32) as f64 != x {
                    return None;
                }
                if self.normal && self.components == 3 && index % 3 == 2 {
                    let norm = values[..3].iter().map(|v| v * v).sum::<f64>();
                    if norm != 0.0 && (norm - 1.0).abs() > 1e-4 {
                        return None;
                    }
                }
                score += (delta.abs() * 1e4).ln_1p() + (change.abs() * 1e7).ln_1p();
            }
        }
        Some(score)
    }
}

pub(super) fn recover(
    input: &[u8],
    out: &mut [u8],
    tag: u8,
    count: usize,
    components: usize,
    limit: usize,
    normal: bool,
) -> Result<bool> {
    let width = match tag {
        b'd' => 8,
        b'i' | b'f' => 4,
        _ => return Ok(false),
    };
    let length = count.checked_mul(width).ok_or(Error::Capacity)?;
    if input.len() != out.len() || !(1..=4).contains(&components) {
        return Err(Error::Layout);
    }
    if length == 0 || length > MAX_OUTPUT || input.len() > MAX_OUTPUT {
        return Ok(false);
    }
    let places: Vec<usize> = input
        .iter()
        .enumerate()
        .filter_map(|(i, &v)| (v == b' ').then_some(i))
        .take(MAX_CHANGES + 1)
        .collect();
    if places.len() > MAX_CHANGES || places.is_empty() {
        return Ok(false);
    }
    let layout = Layout {
        tag,
        components,
        limit,
        normal,
        length,
    };
    let mut scratch = vec![0u8; HISTORY + length + 1];
    let mut budget = WORK_LIMIT;
    let flexible = tag == b'd' && !layout.normal;
    let mut first = Candidate::new(flexible);
    if first
        .extend(
            &input[..places[0]],
            &layout,
            &mut scratch,
            false,
            &mut budget,
        )
        .is_none()
    {
        return Ok(false);
    }
    out.copy_from_slice(input);
    let mut candidates = vec![first];
    let capacity = 64;
    for (step, &pos) in places.iter().enumerate() {
        let last = step + 1 == places.len();
        let end = places.get(step + 1).copied().unwrap_or(input.len());
        let mut next = Vec::with_capacity(candidates.len() * 2);
        for candidate in candidates {
            for (choice, mut path) in [(0, candidate.clone()), (b' ', candidate)] {
                out[pos] = choice;
                if budget == 0 {
                    return Ok(false);
                }
                if path
                    .extend(&out[pos..end], &layout, &mut scratch, last, &mut budget)
                    .is_none()
                {
                    continue;
                }
                path.choices[step] = choice;
                if last {
                    for (&index, &value) in places.iter().zip(&path.choices) {
                        out[index] = value;
                    }
                    if !flexible || restore(out, &places, &mut scratch[..length], &mut budget) {
                        return Ok(true);
                    }
                    continue;
                }
                next.push(path);
            }
        }
        if next.is_empty() {
            return Ok(false);
        }
        if next.len() > capacity {
            next.select_nth_unstable_by(capacity, |a, b| a.rank().total_cmp(&b.rank()));
            next.truncate(capacity);
        }
        candidates = next;
    }
    Ok(false)
}

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
struct Check(u32, u32);

impl Check {
    fn of(word: u32) -> Self {
        Self(word & 65535, word >> 16)
    }

    fn minus(self, other: Self) -> Self {
        const MOD: u32 = 65521;
        Self(
            (self.0 + MOD - other.0) % MOD,
            (self.1 + MOD - other.1) % MOD,
        )
    }
}

fn subsets(effects: &[(usize, Check)], initial: Check) -> Vec<(Check, usize)> {
    let mut sums = Vec::with_capacity(1 << effects.len());
    sums.push((initial, 0));
    for (i, (_, delta)) in effects.iter().enumerate() {
        for j in 0..sums.len() {
            let (sum, mask) = sums[j];
            sums.push((sum.minus(*delta), mask | (1 << i)));
        }
    }
    sums
}

fn restore(data: &mut [u8], places: &[usize], scratch: &mut [u8], budget: &mut usize) -> bool {
    let decode = |input: &[u8], scratch: &mut [u8], trial| {
        decompress_slice_iter_to_slice(scratch, std::iter::once(input), true, trial)
            == Ok(scratch.len())
    };
    if decode(data, scratch, false) {
        return true;
    }
    let Some((payload, bytes)) = data.split_last_chunk::<4>() else {
        return false;
    };
    let size = payload.len();
    let target = Check::of(u32::from_be_bytes(*bytes));
    if !decode(data, scratch, true) {
        return false;
    }
    let base = Check::of(adler2::adler32_slice(scratch));
    let mut effects = Vec::new();
    for &index in places.iter().take_while(|&&index| index < size) {
        if *budget < scratch.len() || effects.len() > 28 {
            return false;
        }
        *budget -= scratch.len();
        data[index] ^= b' ';
        let valid = decode(data, scratch, true);
        data[index] ^= b' ';
        if valid {
            let changed = Check::of(adler2::adler32_slice(scratch));
            if changed != base {
                effects.push((index, changed.minus(base)));
            }
        }
    }
    let mid = effects.len() / 2;
    let mut left = subsets(&effects[..mid], target.minus(base));
    left.sort_unstable();
    for (sum, high) in subsets(&effects[mid..], Check(0, 0)) {
        let needed = Check(0, 0).minus(sum);
        for &(value, low) in &left[left.partition_point(|(v, _)| *v < needed)..] {
            if value != needed {
                break;
            }
            if *budget < scratch.len() {
                return false;
            }
            *budget -= scratch.len();
            let mask = (high << mid) | low;
            let apply = |data: &mut [u8]| {
                for (i, (pos, _)) in effects.iter().enumerate() {
                    if mask & (1 << i) != 0 {
                        data[*pos] ^= b' ';
                    }
                }
            };
            apply(data);
            if decode(data, scratch, false) {
                return true;
            }
            apply(data);
        }
    }
    false
}
