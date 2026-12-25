//! Folders for tests, inside the computer's folder for temporary files.

use std::fs;
use std::ops::Deref;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU32, Ordering};

/// A new folder that only this test uses. It goes away with this value.
pub struct Temp(PathBuf);

pub fn temp(name: &str) -> Temp {
    static NEXT: AtomicU32 = AtomicU32::new(0);
    let n = NEXT.fetch_add(1, Ordering::Relaxed);
    let time = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos();
    let path = std::env::temp_dir().join(format!("ledge-core-{name}-{}-{n}-{time}", std::process::id()));
    fs::create_dir(&path).unwrap(); // fails if it is there already
    Temp(path)
}

impl Deref for Temp {
    type Target = Path;
    fn deref(&self) -> &Path {
        &self.0
    }
}

impl Drop for Temp {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

pub fn names_in(d: &Path) -> Vec<String> {
    let mut all: Vec<_> = fs::read_dir(d).unwrap().map(|e| crate::names::name_of(&e.unwrap().path())).collect();
    all.sort();
    all
}
