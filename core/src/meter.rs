//! Progress of a long action, and stopping it.

use std::io::{self, Read, Write};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use crate::names::plain;

#[derive(Debug, Default, PartialEq)]
pub struct Done {
    /// The new files or folders.
    pub made: Vec<PathBuf>,
    /// Links that were left out.
    pub skipped: usize,
}

#[derive(Debug, PartialEq)]
pub enum Failure {
    Stopped,
    Problem(String),
}

pub type Result<T> = std::result::Result<T, Failure>;

pub fn problem(text: impl Into<String>) -> Failure {
    Failure::Problem(text.into())
}
pub fn cant_read(what: &str, e: &io::Error) -> Failure {
    problem(format!("Couldn't read \u{201C}{what}\u{201D}: {}.", plain(e)))
}
pub fn cant_write(what: &str, e: &io::Error) -> Failure {
    problem(format!("Couldn't write \u{201C}{what}\u{201D}: {}.", plain(e)))
}

/// Counts bytes, reports thousandths now and then, and notices a stop.
pub struct Meter<'a> {
    done: u64,
    pub total: u64,
    told: Instant,
    stop: &'a AtomicBool,
    tell: &'a dyn Fn(u32),
}

impl<'a> Meter<'a> {
    pub fn new(stop: &'a AtomicBool, tell: &'a dyn Fn(u32)) -> Self {
        Meter { done: 0, total: 0, told: Instant::now(), stop, tell }
    }

    pub fn add(&mut self, amount: u64) -> Result<()> {
        if self.stop.load(Ordering::Relaxed) {
            return Err(Failure::Stopped);
        }
        self.done += amount;
        if self.told.elapsed() > Duration::from_millis(100) {
            self.told = Instant::now();
            (self.tell)((self.done as f64 / self.total.max(1) as f64 * 1000.0).min(1000.0) as u32);
        }
        Ok(())
    }

    /// Copies everything; `limit` is the most there may be. `packed` says the
    /// source is unpacked on the way, so odd errors mean it is damaged.
    pub fn copy(&mut self, from: &mut impl Read, to: &mut impl Write, limit: u64, what: &str, packed: bool) -> Result<()> {
        use io::ErrorKind::*;
        let mut buffer = vec![0; 256 * 1024];
        let mut left = limit;
        loop {
            self.add(0)?;
            let n = match from.read(&mut buffer) {
                Ok(0) => return Ok(()),
                Ok(n) => n,
                Err(e) if e.kind() == Interrupted => continue,
                Err(e) if packed && matches!(e.kind(), InvalidData | InvalidInput | UnexpectedEof | Other) => {
                    return Err(problem(format!("\u{201C}{what}\u{201D} is damaged.")));
                }
                Err(e) => return Err(cant_read(what, &e)),
            };
            left = match left.checked_sub(n as u64) {
                Some(left) => left,
                None => return Err(problem(format!("\u{201C}{what}\u{201D} is larger than it should be."))),
            };
            to.write_all(&buffer[..n]).map_err(|e| cant_write(what, &e))?;
            self.add(n as u64)?;
        }
    }
}
