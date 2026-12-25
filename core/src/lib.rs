//! The file code of Ledge for Android. Kotlin draws the screens and calls
//! `bridge`; the rest is plain Rust, so it can be tested on any computer.

pub mod archive;
mod bridge;
pub mod clock;
pub mod group;
pub mod list;
pub mod meter;
pub mod names;
pub mod ops;
#[cfg(test)]
mod testing;
pub mod trash;
