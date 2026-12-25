//! Copying, moving, deleting, renaming.
//!
//! Nothing is ever replaced: a taken name becomes "a (2).txt". Copies are made
//! in a hidden folder beside their place and get the real name when complete.

use std::fs::{self, File, OpenOptions};
use std::io;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU32, Ordering};
use std::time::SystemTime;

use crate::meter::*;
use crate::names::{self, exists, name_of, on_disk, plain, unused};

pub struct Item {
    pub path: PathBuf,
    /// Its place in the result, starting with the new name of what was chosen.
    pub place: PathBuf,
    pub dir: bool,
    pub size: u64,
    pub modified: Option<SystemTime>,
}

/// Lists a file, or a folder with all in it. Links aren't followed, as they
/// could lead anywhere, even back here; pipes and such would never end.
pub fn gather(path: &Path, place: PathBuf, items: &mut Vec<Item>, skipped: &mut usize, meter: &mut Meter) -> Result<()> {
    meter.add(0)?;
    let cant = |e: io::Error| cant_read(&name_of(path), &e);
    let info = path.symlink_metadata().map_err(cant)?;
    let dir = info.is_dir();
    if info.is_symlink() || !(dir || info.is_file()) {
        *skipped += 1;
        return Ok(());
    }
    let size = if dir { 0 } else { info.len() };
    items.push(Item { path: path.into(), place: place.clone(), dir, size, modified: info.modified().ok() });
    if dir {
        for entry in fs::read_dir(path).map_err(cant)? {
            let entry = entry.map_err(cant)?;
            gather(&entry.path(), place.join(entry.file_name()), items, skipped, meter)?;
        }
    }
    Ok(())
}

/// Bytes that can still be written, if known.
#[cfg(unix)]
#[allow(clippy::unnecessary_cast)] // their size differs between phones
pub fn free_space(folder: &Path) -> Option<u64> {
    use std::os::unix::ffi::OsStrExt;
    let path = std::ffi::CString::new(folder.as_os_str().as_bytes()).ok()?;
    let mut s: libc::statvfs = unsafe { std::mem::zeroed() };
    (unsafe { libc::statvfs(path.as_ptr(), &mut s) } == 0).then_some(s.f_bavail as u64 * s.f_frsize as u64)
}
#[cfg(not(unix))]
pub fn free_space(_: &Path) -> Option<u64> {
    None
}

/// A new hidden folder for unfinished work. It goes away with this value.
pub struct Stage(PathBuf);

impl Stage {
    pub fn new(folder: &Path) -> Result<Stage> {
        static NEXT: AtomicU32 = AtomicU32::new(0);
        loop {
            let n = NEXT.fetch_add(1, Ordering::Relaxed);
            let path = folder.join(format!(".ledge-part-{}-{n}", std::process::id()));
            match fs::create_dir(&path) {
                Ok(()) => return Ok(Stage(path)),
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => {}
                Err(e) => return Err(cant_write(&name_of(folder), &e)),
            }
        }
    }

    pub fn path(&self, name: impl AsRef<Path>) -> PathBuf {
        self.0.join(name)
    }
}

impl Drop for Stage {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

pub fn check_target(target: &Path) -> Result<()> {
    match fs::read_dir(target) {
        Ok(_) => Ok(()),
        Err(e) => Err(problem(format!("Couldn't open \u{201C}{}\u{201D}: {}.", name_of(target), plain(&e)))),
    }
}

/// Refuses to put a folder into itself, however its path is written.
fn check_inside(source: &Path, target: &Path, verb: &str) -> Result<()> {
    if !source.symlink_metadata().map_err(|e| cant_read(&name_of(source), &e))?.is_dir() {
        return Ok(());
    }
    let full = |p: &Path| p.canonicalize().unwrap_or_else(|_| p.into());
    let (source, target) = (full(source), full(target));
    if target.ancestors().any(|a| a == source || names::same(a, &source)) {
        return Err(problem(format!("A folder can't be {verb} into itself: \u{201C}{}\u{201D}.", name_of(&source))));
    }
    Ok(())
}

/// Refuses paths without a name, such as a whole storage.
pub fn check_named(path: &Path) -> Result<()> {
    match path.file_name() {
        Some(_) => Ok(()),
        None => Err(problem("This can't be changed as a whole.")),
    }
}

/// Copies what was gathered into `stage`. With `safe`, waits until it is really stored.
fn copy_items(items: &[Item], stage: &Stage, meter: &mut Meter, safe: bool) -> Result<()> {
    for item in items {
        let shown = name_of(&item.path);
        let new = stage.path(&item.place);
        if item.dir {
            fs::create_dir(&new).map_err(|e| cant_write(&shown, &e))?;
            continue;
        }
        let mut from = File::open(&item.path).map_err(|e| cant_read(&shown, &e))?;
        let mut to = OpenOptions::new().write(true).create_new(true).open(&new).map_err(|e| cant_write(&shown, &e))?;
        meter.copy(&mut from, &mut to, u64::MAX, &shown, false)?;
        if let Some(time) = item.modified {
            let _ = to.set_modified(time);
        }
        if safe {
            to.sync_all().map_err(|e| cant_write(&shown, &e))?;
        }
    }
    // Filling a folder changes its time, so these come last.
    for item in items.iter().rev().filter(|i| i.dir) {
        if let (Some(time), Ok(dir)) = (item.modified, File::open(stage.path(&item.place))) {
            let _ = dir.set_modified(time);
        }
    }
    Ok(())
}

fn check_space(target: &Path, items: &[Item]) -> Result<()> {
    let size = items.iter().fold(0u64, |sum, i| sum.saturating_add(i.size));
    match free_space(target) {
        Some(free) if free < size => Err(problem("There isn't enough free space for this.")),
        _ => Ok(()),
    }
}

/// Copies files and folders into `target`: all of them, or none.
pub fn copy(sources: &[PathBuf], target: &Path, meter: &mut Meter) -> Result<Done> {
    check_target(target)?;
    let (mut items, mut skipped, mut tops) = (Vec::new(), 0, Vec::new());
    for (n, source) in sources.iter().enumerate() {
        check_named(source)?;
        check_inside(source, target, "copied")?;
        let before = items.len();
        gather(source, n.to_string().into(), &mut items, &mut skipped, meter)?;
        if items.len() > before {
            tops.push((n.to_string(), source, items[before].dir));
        }
    }
    check_space(target, &items)?;
    meter.total = items.iter().map(|i| i.size).sum();
    let stage = Stage::new(target)?;
    copy_items(&items, &stage, meter, false)?;
    meter.add(0)?;
    let tops = tops.into_iter().map(|(n, source, dir)| (stage.path(n), name_of(source), dir)).collect();
    Ok(Done { made: settle(tops, target)?, skipped })
}

/// Gives finished things in a stage free names in `target`: all of them, or none.
pub fn settle(tops: Vec<(PathBuf, String, bool)>, target: &Path) -> Result<Vec<PathBuf>> {
    let mut made: Vec<(PathBuf, PathBuf)> = Vec::new();
    for (now, name, dir) in tops {
        let new = target.join(unused(&name, dir, on_disk(target)));
        if let Err(e) = names::put(&now, &new) {
            for (now, new) in made {
                let _ = names::put(&new, &now); // goes away with the stage
            }
            return Err(cant_write(&name, &e));
        }
        made.push((now, new));
    }
    Ok(made.into_iter().map(|(_, new)| new).collect())
}

/// The error for a rename from one storage to another.
pub const CROSSES: i32 = if cfg!(windows) { 17 } else { 18 };

pub fn move_to(sources: &[PathBuf], target: &Path, meter: &mut Meter) -> Result<Done> {
    move_with(sources, target, meter, &names::put)
}

type Put<'a> = dyn Fn(&Path, &Path) -> io::Result<()> + 'a;

/// Each item is moved completely before the next one, so a failure or a stop
/// leaves every item wholly here or wholly there.
fn move_with(sources: &[PathBuf], target: &Path, meter: &mut Meter, put: &Put) -> Result<Done> {
    check_target(target)?;
    for source in sources {
        check_named(source)?;
        check_inside(source, target, "moved")?;
        source.symlink_metadata().map_err(|e| cant_read(&name_of(source), &e))?;
    }
    let home = target.canonicalize().ok();
    let mut done = Done::default();
    let mut far = Vec::new();
    for source in sources {
        meter.add(0)?;
        if source.parent().is_some_and(|p| p == target || home.is_some() && p.canonicalize().ok() == home) {
            done.made.push(source.clone()); // it is there already
            continue;
        }
        let dir = source.symlink_metadata().is_ok_and(|i| i.is_dir());
        let new = target.join(unused(&name_of(source), dir, on_disk(target)));
        match put(source, &new) {
            Ok(()) => done.made.push(new),
            Err(e) if e.raw_os_error() == Some(CROSSES) => far.push(source),
            Err(e) => return Err(problem(format!("Couldn't move \u{201C}{}\u{201D}: {}.", name_of(source), plain(&e)))),
        }
    }
    // The others are on another storage.
    let mut lists = Vec::new();
    for source in far {
        let mut items = Vec::new();
        gather(source, "0".into(), &mut items, &mut done.skipped, meter)?;
        if !items.is_empty() {
            lists.push((source, items));
        }
    }
    meter.total = lists.iter().flat_map(|(_, items)| items).map(|i| i.size).sum();
    for (source, items) in lists {
        meter.add(0)?;
        check_space(target, &items)?;
        let name = name_of(source);
        let stage = Stage::new(target)?;
        copy_items(&items, &stage, meter, true)?;
        meter.add(0)?;
        let new = target.join(unused(&name, items[0].dir, on_disk(target)));
        names::put(&stage.path("0"), &new).map_err(|e| cant_write(&name, &e))?;
        done.made.push(new);
        // From here on the copy is what counts, so nothing stops half way.
        remove_copied(&items).map_err(|left| {
            problem(format!("\u{201C}{name}\u{201D} was copied completely, but the original \u{201C}{left}\u{201D} couldn't be removed."))
        })?;
    }
    Ok(done)
}

/// Removes exactly what was copied. Whatever came or changed since, and links,
/// stay. Returns the name of the first thing that should have gone.
fn remove_copied(items: &[Item]) -> std::result::Result<(), String> {
    let mut left = None;
    for item in items.iter().rev() {
        let removed = if item.dir {
            // Only goes through for empty ones.
            match fs::remove_dir(&item.path) {
                Err(_) if left.is_some() || only_links(&item.path) => Ok(()),
                other => other,
            }
        } else {
            match item.path.symlink_metadata() {
                Ok(info) if info.len() == item.size && info.modified().ok() == item.modified => fs::remove_file(&item.path),
                Ok(_) => Err(io::ErrorKind::Other.into()),
                Err(e) => Err(e),
            }
        };
        match removed {
            Err(e) if e.kind() != io::ErrorKind::NotFound => left = left.or(Some(name_of(&item.path))),
            _ => {}
        }
    }
    left.map_or(Ok(()), Err)
}

/// Whether a folder holds only what copying leaves out, at any depth.
fn only_links(dir: &Path) -> bool {
    let link = |e: fs::DirEntry| e.file_type().is_ok_and(|t| if t.is_dir() { only_links(&e.path()) } else { !t.is_file() });
    fs::read_dir(dir).is_ok_and(|mut all| all.all(|e| e.is_ok_and(link)))
}

/// Deletes for good. What can't be deleted doesn't keep the rest from going.
pub fn delete(sources: &[PathBuf], meter: &mut Meter) -> Result<Done> {
    let mut total = 0;
    for source in sources {
        check_named(source)?;
    }
    for source in sources {
        count(source, &mut total, meter)?;
    }
    meter.total = total;
    let mut failed = Vec::new();
    for source in sources {
        remove(source, &mut failed, meter)?;
    }
    match failed.as_slice() {
        [] => Ok(Done::default()),
        [one] => Err(problem(format!("Couldn't delete {one}."))),
        [one, more @ ..] => Err(problem(format!("Couldn't delete {one}, and {} more.", more.len()))),
    }
}

fn count(path: &Path, total: &mut u64, meter: &mut Meter) -> Result<()> {
    meter.add(0)?;
    *total += 1;
    if path.symlink_metadata().is_ok_and(|i| i.is_dir()) {
        for entry in fs::read_dir(path).into_iter().flatten().flatten() {
            count(&entry.path(), total, meter)?;
        }
    }
    Ok(())
}

/// Whether it is gone. Failures are written down once, where they happen.
fn remove(path: &Path, failed: &mut Vec<String>, meter: &mut Meter) -> Result<bool> {
    meter.add(0)?;
    let inside = path.symlink_metadata().and_then(|info| {
        if info.is_dir() {
            return fs::read_dir(path)?.collect::<io::Result<Vec<_>>>().map(Some);
        }
        // Links go themselves, not what they lead to. On Windows, one to a folder counts as a folder.
        let gone = fs::remove_file(path);
        if info.is_symlink() { gone.or_else(|e| fs::remove_dir(path).map_err(|_| e)) } else { gone }.map(|()| None)
    });
    let mut empty = true;
    let result = match inside {
        Ok(Some(entries)) => {
            for entry in entries {
                empty &= remove(&entry.path(), failed, meter)?;
            }
            if empty { fs::remove_dir(path) } else { Ok(()) }
        }
        other => other.map(|_| ()),
    };
    meter.add(1)?;
    match result {
        Err(e) if e.kind() != io::ErrorKind::NotFound => {
            failed.push(format!("\u{201C}{}\u{201D}: {}", name_of(path), plain(&e)));
            Ok(false)
        }
        _ => Ok(empty),
    }
}

fn taken(name: &str) -> Failure {
    problem(format!("There is already something called \u{201C}{name}\u{201D} here."))
}

pub fn rename(path: &Path, name: &str) -> Result<Done> {
    let name = name.trim();
    names::check(name).map_err(problem)?;
    check_named(path)?;
    let new = path.with_file_name(name);
    names::put(path, &new).map_err(|e| match e.kind() {
        io::ErrorKind::AlreadyExists => taken(name),
        _ => problem(format!("Couldn't rename \u{201C}{}\u{201D}: {}.", name_of(path), plain(&e))),
    })?;
    Ok(Done { made: vec![new], skipped: 0 })
}

pub fn new_folder(folder: &Path, name: &str) -> Result<Done> {
    let name = name.trim();
    names::check(name).map_err(problem)?;
    let new = folder.join(name);
    if exists(&new) {
        return Err(taken(name));
    }
    fs::create_dir(&new).map_err(|e| problem(format!("Couldn't make \u{201C}{name}\u{201D}: {}.", plain(&e))))?;
    Ok(Done { made: vec![new], skipped: 0 })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::*;
    use std::sync::atomic::AtomicBool;
    use std::time::Duration;

    const NOTHING: &dyn Fn(u32) = &|_| ();

    /// Pretends the target is on another storage.
    fn far(_: &Path, _: &Path) -> io::Result<()> {
        Err(io::Error::from_raw_os_error(CROSSES))
    }

    /// A folder `a` with things in it, `b.txt`, an empty folder `to`; and what is in `a`.
    fn setup(name: &str) -> (Temp, Vec<String>) {
        let d = temp(name);
        fs::create_dir_all(d.join("a/sub/empty")).unwrap();
        fs::create_dir(d.join("to")).unwrap();
        fs::write(d.join("a/one.txt"), "one").unwrap();
        fs::write(d.join("a/sub/dos \u{1F600}.bin"), vec![7u8; 600_000]).unwrap();
        fs::write(d.join("b.txt"), "b").unwrap();
        let old = SystemTime::UNIX_EPOCH + Duration::from_secs(1_500_000_000);
        File::options().write(true).open(d.join("a/one.txt")).unwrap().set_modified(old).unwrap();
        let all = tree(&d.join("a"));
        assert_eq!(all.len(), 4);
        (d, all)
    }

    /// Everything below, as "path size".
    fn tree(d: &Path) -> Vec<String> {
        let mut items = Vec::new();
        go(|m| gather(d, "".into(), &mut items, &mut 0, m)).unwrap();
        let mut all: Vec<_> = items[1..].iter().map(|i| format!("{} {}", i.place.display(), i.size)).collect();
        all.sort();
        all
    }

    fn go<T>(work: impl FnOnce(&mut Meter) -> T) -> T {
        work(&mut Meter::new(&AtomicBool::new(false), NOTHING))
    }

    fn why(result: Result<Done>) -> String {
        match result.unwrap_err() {
            Failure::Problem(text) => text,
            other => panic!("{other:?}"),
        }
    }

    fn made(result: Result<Done>) -> Vec<String> {
        result.unwrap().made.iter().map(|p| name_of(p)).collect()
    }

    #[test]
    fn copies_and_never_replaces() {
        let (d, all) = setup("copy");
        let from = [d.join("a"), d.join("b.txt")];
        assert_eq!(made(go(|m| copy(&from, &d.join("to"), m))), ["a", "b.txt"]);
        assert_eq!(made(go(|m| copy(&from, &d.join("to"), m))), ["a (2)", "b (2).txt"]);
        for copy in ["to/a", "to/a (2)", "a"] {
            assert_eq!(tree(&d.join(copy)), all, "{copy}");
        }
        let time = |p: &str| d.join(p).metadata().unwrap().modified().unwrap();
        assert_eq!(time("to/a/one.txt"), time("a/one.txt"));
        // Beside itself, and two files of one name.
        assert_eq!(made(go(|m| copy(&from[1..], &d, m))), ["b (2).txt"]);
        fs::write(d.join("a/b.txt"), "other").unwrap();
        assert_eq!(made(go(|m| copy(&[d.join("a/b.txt"), d.join("b.txt")], &d.join("a/sub"), m))), ["b.txt", "b (2).txt"]);
        assert_eq!(fs::read_to_string(d.join("a/sub/b.txt")).unwrap(), "other");
        assert_eq!(names_in(&d), ["a", "b (2).txt", "b.txt", "to"]);
        assert_eq!(names_in(&d.join("to")), ["a", "a (2)", "b (2).txt", "b.txt"]);
    }

    #[test]
    fn not_into_itself() {
        let (d, all) = setup("inside");
        for to in ["a", "a/sub", "a/sub/empty", "a/sub/../sub"] {
            let to = d.join(to);
            assert!(why(go(|m| copy(&[d.join("a")], &to, m))).contains("itself"), "{to:?}");
            assert!(why(go(|m| move_to(&[d.join("b.txt"), d.join("a")], &to, m))).contains("itself"), "{to:?}");
        }
        assert_eq!((tree(&d.join("a")), names_in(&d)), (all, vec!["a".into(), "b.txt".into(), "to".into()]));
        // A similar name is another folder.
        fs::create_dir(d.join("ab")).unwrap();
        assert_eq!(made(go(|m| copy(&[d.join("a")], &d.join("ab"), m))), ["a"]);
    }

    #[test]
    fn moves() {
        for (name, put) in [("near", &names::put as &Put), ("far", &far)] {
            let (d, all) = setup(name);
            fs::write(d.join("to/b.txt"), "keep").unwrap();
            fs::create_dir(d.join("to/a")).unwrap();
            let from = [d.join("a"), d.join("b.txt")];
            assert_eq!(made(go(|m| move_with(&from, &d.join("to"), m, put))), ["a (2)", "b (2).txt"], "{name}");
            assert_eq!(tree(&d.join("to/a (2)")), all);
            assert_eq!(fs::read_to_string(d.join("to/b.txt")).unwrap(), "keep");
            assert_eq!((names_in(&d), names_in(&d.join("to")).len()), (vec!["to".to_string()], 4));
            // Already there: nothing happens.
            assert_eq!(made(go(|m| move_with(&[d.join("to/b.txt")], &d.join("to"), m, put))), ["b.txt"]);
            assert_eq!(names_in(&d.join("to")).len(), 4);
        }
    }

    #[test]
    fn a_move_that_ends_early_keeps_items_whole() {
        let (d, all) = setup("half");
        let from = [d.join("b.txt"), d.join("a")];
        // A missing one is found out before anything moves.
        assert!(why(go(|m| move_to(&[from[0].clone(), d.join("gone")], &d.join("to"), m))).contains("gone"));
        assert!(names_in(&d.join("to")).is_empty());
        // Stopped after the first of two.
        let stop = AtomicBool::new(false);
        let put = |a: &Path, b: &Path| {
            stop.store(true, Ordering::Relaxed);
            names::put(a, b)
        };
        let result = move_with(&from, &d.join("to"), &mut Meter::new(&stop, NOTHING), &put);
        assert_eq!((result, names_in(&d.join("to"))), (Err(Failure::Stopped), vec!["b.txt".to_string()]));
        assert_eq!((tree(&d.join("a")), names_in(&d)), (all, vec!["a".into(), "to".into()]));
        // The same between storages, stopped while the big one is being copied.
        for n in 0..60 {
            fs::write(d.join(format!("a/{n}.bin")), vec![1u8; 4 << 20]).unwrap();
        }
        let (full, stop) = (tree(&d.join("a")), AtomicBool::new(false));
        let tell = |_| stop.store(true, Ordering::Relaxed);
        let result = move_with(&from[1..], &d.join("to"), &mut Meter::new(&stop, &tell), &far);
        assert_eq!((result, names_in(&d.join("to"))), (Err(Failure::Stopped), vec!["b.txt".to_string()]));
        assert_eq!(tree(&d.join("a")), full);
    }

    #[test]
    fn a_far_move_removes_only_what_it_copied() {
        let (d, _) = setup("changed");
        let mut items = Vec::new();
        go(|m| gather(&d.join("a"), "0".into(), &mut items, &mut 0, m)).unwrap();
        fs::write(d.join("a/one.txt"), "changed since").unwrap();
        fs::write(d.join("a/sub/new.txt"), "new").unwrap();
        assert!(remove_copied(&items).is_err());
        assert_eq!(names_in(&d.join("a")), ["one.txt", "sub"]);
        assert_eq!(names_in(&d.join("a/sub")), ["new.txt"]);
    }

    #[test]
    fn stopping_and_failing_leave_nothing() {
        let (d, all) = setup("stop");
        for n in 0..60 {
            fs::write(d.join(format!("to/{n}.bin")), vec![1u8; 4 << 20]).unwrap();
        }
        let stop = AtomicBool::new(false);
        let tell = |_| stop.store(true, Ordering::Relaxed);
        let result = copy(&[d.join("b.txt"), d.join("to")], &d.join("a"), &mut Meter::new(&stop, &tell));
        assert_eq!((result, tree(&d.join("a"))), (Err(Failure::Stopped), all.clone()));
        let mut stopped = Meter::new(&stop, NOTHING);
        assert_eq!(copy(&[d.join("b.txt")], &d.join("a"), &mut stopped), Err(Failure::Stopped));
        assert_eq!(delete(&[d.join("a")], &mut stopped), Err(Failure::Stopped));
        assert!(why(go(|m| copy(&[d.join("b.txt"), d.join("gone")], &d.join("a"), m))).contains("gone"));
        assert!(why(go(|m| copy(&[d.join("b.txt")], &d.join("nowhere"), m))).contains("nowhere"));
        assert_eq!((tree(&d.join("a")), names_in(&d)), (all, vec!["a".into(), "b.txt".into(), "to".into()]));
    }

    #[test]
    fn deletes() {
        let (d, _) = setup("delete");
        go(|m| {
            assert_eq!(delete(&[d.join("a"), d.join("b.txt")], m), Ok(Done::default()));
            assert_eq!(m.total, 6);
        });
        assert_eq!(names_in(&d), ["to"]);
        assert_eq!(go(|m| delete(&[d.join("gone")], m)), Ok(Done::default()));
    }

    #[test]
    fn whole_storages_are_refused() {
        for path in ["", "/", "a/.."] {
            assert!(check_named(Path::new(path)).is_err(), "{path}");
        }
        assert!(check_named(Path::new("/storage/a")).is_ok());
    }

    #[cfg(windows)]
    #[test]
    fn says_what_it_couldnt_delete() {
        use std::os::windows::fs::OpenOptionsExt;
        let (d, _) = setup("busy");
        let busy = OpenOptions::new().read(true).share_mode(0).open(d.join("a/one.txt")).unwrap();
        let text = why(go(|m| delete(&[d.join("a"), d.join("b.txt")], m)));
        assert!(text.contains("one.txt") && !text.contains("more"), "{text}");
        assert_eq!((names_in(&d), names_in(&d.join("a"))), (vec!["a".into(), "to".into()], vec!["one.txt".to_string()]));
        // A copy that can't be read leaves nothing, and a far move keeps the original.
        assert!(why(go(|m| copy(&[d.join("a")], &d.join("to"), m))).contains("one.txt"));
        assert!(go(|m| move_with(&[d.join("a")], &d.join("to"), m, &far)).is_err());
        assert_eq!((names_in(&d.join("to")).len(), names_in(&d.join("a")).len()), (0, 1));
        drop(busy);
    }

    #[test]
    fn links_are_not_followed() {
        let (d, all) = setup("links");
        let link = d.join("to").join("link");
        #[cfg(windows)]
        {
            // Junctions need no special rights.
            let made = std::process::Command::new("cmd").args(["/c", "mklink", "/J"]).arg(&link).arg(d.join("a")).output();
            assert!(made.unwrap().status.success());
        }
        #[cfg(unix)]
        std::os::unix::fs::symlink(d.join("a"), &link).unwrap();
        fs::write(d.join("to/x"), "x").unwrap();
        fs::create_dir(d.join("out")).unwrap();
        let done = go(|m| copy(&[d.join("to")], &d.join("out"), m)).unwrap();
        assert_eq!((done.skipped, names_in(&d.join("out/to"))), (1, vec!["x".to_string()]));
        // A far move leaves the link where it was.
        let done = go(|m| move_with(&[d.join("to")], &d.join("out"), m, &far)).unwrap();
        assert_eq!((done.skipped, names_in(&d.join("out/to (2)"))), (1, vec!["x".to_string()]));
        assert_eq!(names_in(&d.join("to")), ["link"]);
        assert_eq!(go(|m| delete(&[d.join("to")], m)), Ok(Done::default()));
        assert_eq!((exists(&d.join("to")), tree(&d.join("a"))), (false, all));
    }

    #[test]
    fn renames_and_makes_folders() {
        let (d, all) = setup("rename");
        assert_eq!(made(rename(&d.join("a"), " A ")), ["A"]);
        assert_eq!(tree(&d.join("A")), all);
        assert_eq!(made(rename(&d.join("b.txt"), "b.txt")), ["b.txt"]);
        assert!(why(rename(&d.join("b.txt"), "to")).contains("already"));
        assert!(why(rename(&d.join("b.txt"), "x/y")).contains("can't contain"));
        assert!(rename(&d.join("gone"), "x").is_err());
        assert_eq!(made(new_folder(&d, "New")), ["New"]);
        assert!(why(new_folder(&d, "New")).contains("already"));
        assert!(new_folder(&d, "..").is_err() && new_folder(&d.join("no"), "x").is_err());
        assert_eq!(names_in(&d), ["A", "New", "b.txt", "to"]);
    }
}
