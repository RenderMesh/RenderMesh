use crate::schema::{Error, Result};

const ABI_VERSION: u32 = 8;

#[unsafe(no_mangle)]
extern "C" fn abi_version() -> u32 {
    ABI_VERSION
}

fn status(result: Result<usize>) -> i64 {
    match result {
        Ok(n) => n as i64,
        Err(Error::Input) => -1,
        Err(Error::Layout) => -2,
        Err(Error::Capacity) => -3,
        Err(Error::Unsupported) => -4,
    }
}

unsafe fn input<'a>(ptr: *const u8, size: usize) -> &'a [u8] {
    if size == 0 {
        &[]
    } else {
        unsafe { std::slice::from_raw_parts(ptr, size) }
    }
}

unsafe fn output<'a>(ptr: *mut u8, size: usize) -> &'a mut [u8] {
    if size == 0 {
        &mut []
    } else {
        unsafe { std::slice::from_raw_parts_mut(ptr, size) }
    }
}

fn valid(data: *const u8, size: usize) -> bool {
    size == 0
        || (!data.is_null()
            && size <= isize::MAX as usize
            && data.addr().checked_add(size).is_some())
}

fn overlaps(a: *const u8, n: usize, b: *const u8, m: usize) -> bool {
    n != 0 && m != 0 && a.addr() < b.addr() + m && b.addr() < a.addr() + n
}

macro_rules! streams {
    ($name:ident, $kernel:expr, $( $data:ident: $size:ident ),+ $(,)?;
        $( $target:ident: $capacity:ident ),+ $(,)?) => {
        #[unsafe(no_mangle)]
        unsafe extern "C" fn $name(
            $($data: *const u8, $size: usize,)+
            $($target: *mut u8, $capacity: usize,)+
        ) -> i64 {
            std::panic::catch_unwind(|| {
                let sources = [$(($data, $size)),+];
                let targets = [$(($target.cast_const(), $capacity)),+];
                if sources.iter().chain(&targets).any(|&(p, n)| !valid(p, n)) {
                    return status(Err(Error::Layout));
                }
                for (i, &(destination, capacity)) in targets.iter().enumerate() {
                    if sources.iter().chain(&targets[..i]).any(|&(p, n)| overlaps(p, n, destination, capacity)) {
                        return status(Err(Error::Layout));
                    }
                }
                unsafe {
                    status(($kernel)(sources.map(|(p, n)| input(p, n)), $(output($target, $capacity)),+))
                }
            }).unwrap_or(-5)
        }
    };
}

macro_rules! export {
    ($name:ident, $kernel:path) => {
        streams!($name, |[a, b, meta]: [&[u8]; 3], out| $kernel(a, b, meta, out),
            data: size, second: second_size, meta: meta_size; destination: capacity);
    };
    ($name:ident, $kernel:path, mut) => {
        streams!($name, |[a, b]: [&[u8]; 2], meta, out| $kernel(a, b, meta, out),
            data: size, second: second_size; meta: meta_size, destination: capacity);
    };
}

mod exports;
