use std::sync::atomic::{AtomicUsize, Ordering};
use std::thread;

static HELPERS: AtomicUsize = AtomicUsize::new(0);

pub(crate) struct Helpers(usize);

impl Helpers {
    pub(crate) fn count(&self) -> usize {
        self.0 + 1
    }

    pub(crate) fn claim(wanted: usize) -> Self {
        if wanted == 0 {
            return Self(0);
        }
        let limit = thread::available_parallelism().map_or(0, |n| n.get() - 1);
        let mut active = HELPERS.load(Ordering::Relaxed);
        loop {
            let count = wanted.min(limit.saturating_sub(active));
            if count == 0 {
                return Self(0);
            }
            match HELPERS.compare_exchange_weak(
                active,
                active + count,
                Ordering::Relaxed,
                Ordering::Relaxed,
            ) {
                Ok(_) => return Self(count),
                Err(now) => active = now,
            }
        }
    }
}

impl Drop for Helpers {
    fn drop(&mut self) {
        if self.0 > 0 {
            HELPERS.fetch_sub(self.0, Ordering::Relaxed);
        }
    }
}
