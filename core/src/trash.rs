//! The trash of a storage: `top/.LedgeTrash/id/` with a file "info" (the old
//! full path) and a folder "files" that holds the item.
//!
//! Things only ever get renamed, so they are always wholly here or there. What
//! an info file says isn't trusted, as any app can write there.

use std::fs::{self, OpenOptions};
use std::io::{self, Read, Write};
use std::path::{Component, Path, PathBuf};
use std::time::UNIX_EPOCH;

use crate::clock;
use crate::list::Kind;
use crate::meter::*;
use crate::names::{self, exists, name_of, on_disk, plain, unused, TRASH};
use crate::ops::{check_named, check_target, CROSSES};

fn is_real_dir(path: &Path) -> bool {
    path.symlink_metadata().is_ok_and(|i| i.is_dir())
}

/// Whether `path` is `folder` or in it, however both are written.
fn within(path: &Path, folder: &Path) -> bool {
    let full = |p: &Path| p.canonicalize().unwrap_or_else(|_| p.into());
    let (path, folder) = (full(path), full(folder));
    path.ancestors().any(|a| a == folder || names::same(a, &folder))
}

/// Refuses paths that aren't plainly below `top`.
fn check_below(path: &Path, top: &Path) -> bool {
    let plain = path.components().all(|c| !matches!(c, Component::ParentDir | Component::CurDir));
    plain && path.is_absolute() && path != top && path.starts_with(top)
}

fn cant_move(name: &str, way: &str, e: &io::Error) -> Failure {
    problem(match e.raw_os_error() {
        Some(CROSSES) => format!("Couldn't move \u{201C}{name}\u{201D} {way}: Android keeps it apart from the rest."),
        _ => format!("Couldn't move \u{201C}{name}\u{201D} {way}: {}.", plain(e)),
    })
}

/// Moves files and folders to the trash of the storage `top`. The result names their ids.
pub fn trash(sources: &[PathBuf], top: &Path, meter: &mut Meter) -> Result<Done> {
    trash_with(sources, top, meter, &names::put)
}

type Put<'a> = dyn Fn(&Path, &Path) -> io::Result<()> + 'a;

fn trash_with(sources: &[PathBuf], top: &Path, meter: &mut Meter, put: &Put) -> Result<Done> {
    check_target(top)?;
    let all = top.join(TRASH);
    for source in sources {
        check_named(source)?;
        let name = name_of(source);
        if !check_below(source, top) {
            return Err(problem(format!("\u{201C}{name}\u{201D} isn't on this storage.")));
        }
        source.symlink_metadata().map_err(|e| cant_read(&name, &e))?;
        let real = source.parent().unwrap_or(top).canonicalize().map_err(|e| cant_read(&name, &e))?.join(source.file_name().unwrap());
        if !real.symlink_metadata().is_ok_and(|i| i.is_symlink()) && within(top, &real) || within(&real, &all) || name.eq_ignore_ascii_case(TRASH) {
            return Err(problem("The trash itself can't be moved to the trash."));
        }
    }
    match fs::create_dir(&all) {
        Err(e) if !is_real_dir(&all) => return Err(problem(format!("Couldn't make the trash: {}.", plain(&e)))),
        _ => {}
    }
    // Keeps deleted pictures out of galleries.
    let _ = OpenOptions::new().write(true).create_new(true).open(all.join(".nomedia"));
    meter.total = sources.len() as u64;
    let mut done = Done::default();
    for source in sources {
        meter.add(0)?;
        let name = name_of(source);
        let id = new_id(&all)?;
        let (files, info) = (id.join("files"), id.join("info"));
        let moved = write_info(&info, source)
            .and_then(|()| fs::create_dir(&files))
            .and_then(|()| put(source, &files.join(source.file_name().unwrap())));
        if let Err(e) = moved {
            // If something is in there after all, it stays, with its info.
            if fs::remove_dir(&files).is_ok() || !exists(&files) {
                let _ = fs::remove_file(&info);
                let _ = fs::remove_dir(&id);
            }
            return Err(cant_move(&name, "to the trash", &e));
        }
        done.made.push(id);
        meter.add(1)?;
    }
    Ok(done)
}

/// A new folder named after the time, such as 1798172770-1.
fn new_id(all: &Path) -> Result<PathBuf> {
    let now = clock::now();
    for n in 1.. {
        let id = all.join(format!("{now}-{n}"));
        match fs::create_dir(&id) {
            Ok(()) => return Ok(id),
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => {}
            Err(e) => return Err(problem(format!("Couldn't write to the trash: {}.", plain(&e)))),
        }
    }
    unreachable!()
}

/// Really stored before anything moves, so nothing is ever without it.
fn write_info(info: &Path, source: &Path) -> io::Result<()> {
    let text = source.to_str().ok_or(io::ErrorKind::InvalidInput)?;
    let mut file = OpenOptions::new().write(true).create_new(true).open(info)?;
    file.write_all(text.as_bytes())?;
    file.sync_all()
}

/// Where the item of an id came from, if its info makes sense.
fn origin(id: &Path, top: &Path) -> Option<PathBuf> {
    let info = id.join("info");
    if !info.symlink_metadata().ok()?.is_file() {
        return None;
    }
    const MOST: u64 = 16 * 1024;
    let mut text = String::new();
    let length = fs::File::open(info).ok()?.take(MOST + 1).read_to_string(&mut text).ok()?;
    if length as u64 > MOST {
        return None;
    }
    let path = PathBuf::from(text);
    (!path.as_os_str().to_string_lossy().contains('\0') && check_below(&path, top)).then_some(path)
}

/// What an id holds: one thing, unless someone changed it by hand.
fn held(id: &Path) -> io::Result<Vec<PathBuf>> {
    let files = id.join("files");
    if !is_real_dir(&files) {
        return Ok(Vec::new());
    }
    let mut all = fs::read_dir(files)?.map(|e| Ok(e?.path())).collect::<io::Result<Vec<_>>>()?;
    all.sort();
    Ok(all)
}

/// Puts each id's item back where it was, or beside what took its place.
pub fn restore(ids: &[PathBuf], meter: &mut Meter) -> Result<Done> {
    meter.total = ids.len() as u64;
    let mut done = Done::default();
    for id in ids {
        meter.add(0)?;
        restore_one(id, &mut done)?;
        meter.add(1)?;
    }
    Ok(done)
}

fn restore_one(id: &Path, done: &mut Done) -> Result<()> {
    let all = id.parent().filter(|p| p.file_name() == Some(TRASH.as_ref()));
    let (Some(all), Some(Component::Normal(_))) = (all, id.components().next_back()) else {
        return Err(problem("This isn't in the trash."));
    };
    let top = all.parent().unwrap_or(all);
    if !is_real_dir(all) || !is_real_dir(id) {
        return Err(problem("This isn't in the trash any more."));
    }
    let items = held(id).map_err(|e| cant_read("the trash", &e))?;
    let Some(first) = items.first() else {
        return Err(problem("This isn't in the trash any more."));
    };
    let shown = name_of(first);
    let lost = || problem(format!("Ledge can't tell where \u{201C}{shown}\u{201D} was."));
    let folder = origin(id, top).and_then(|p| p.parent().map(Path::to_path_buf)).ok_or_else(lost)?;
    // Links on the way mustn't lead out of the storage, nor into the trash.
    let there = folder.ancestors().find(|a| exists(a)).ok_or_else(lost)?;
    let named_trash = folder.strip_prefix(top).is_ok_and(|p| p.iter().any(|n| n.eq_ignore_ascii_case(TRASH)));
    if named_trash || !within(there, top) || within(there, all) {
        return Err(lost());
    }
    let missing: Vec<_> = folder.ancestors().take_while(|a| !exists(a)).collect();
    let mut made = Vec::new();
    let mut work = || {
        for dir in missing.iter().rev() {
            fs::create_dir(dir)?;
            made.push(*dir);
        }
        for item in &items {
            let new = folder.join(unused(&name_of(item), is_real_dir(item), on_disk(&folder)));
            names::put(item, &new)?;
            done.made.push(new);
        }
        Ok(())
    };
    if let Err(e) = work() {
        for dir in made.iter().rev() {
            let _ = fs::remove_dir(dir); // only empty ones go
        }
        return Err(cant_move(&shown, "back", &e));
    }
    // Only when nothing else is left in it.
    if fs::remove_dir(id.join("files")).is_ok() && fs::read_dir(id).is_ok_and(|mut d| d.all(|e| e.is_ok_and(|e| e.file_name() == "info"))) {
        let _ = fs::remove_file(id.join("info"));
        let _ = fs::remove_dir(id);
    }
    Ok(())
}

#[derive(Debug, PartialEq)]
pub struct Trashed {
    pub id: String,
    pub kind: Kind,
    pub size: u64,
    /// Seconds since 1970.
    pub deleted: i64,
    pub name: String,
    /// Where it was. Empty if that isn't known, which rules out restoring.
    pub folder: String,
}

/// The trash of a storage, newest first. Ids without an item are left out.
pub fn read(top: &Path) -> io::Result<Vec<Trashed>> {
    let all = top.join(TRASH);
    if !is_real_dir(&all) {
        return Ok(Vec::new());
    }
    let mut found = Vec::new();
    for entry in fs::read_dir(all)? {
        let id = entry?.path();
        if !is_real_dir(&id) {
            continue;
        }
        let Some(item) = held(&id).unwrap_or_default().into_iter().next() else { continue };
        let Ok(info) = item.symlink_metadata() else { continue };
        let name = name_of(&id);
        let written = || Some(id.symlink_metadata().ok()?.modified().ok()?.duration_since(UNIX_EPOCH).ok()?.as_secs() as i64);
        let deleted = name.split('-').next().and_then(|t| t.parse().ok()).or_else(written).unwrap_or(0);
        let kind = match info.file_type() {
            t if t.is_symlink() => Kind::Link,
            t if t.is_dir() => Kind::Dir,
            _ => Kind::File,
        };
        let folder = origin(&id, top).and_then(|p| Some(p.parent()?.to_string_lossy().into_owned())).unwrap_or_default();
        found.push(Trashed { kind, size: size_of(&item), deleted, name: name_of(&item), folder, id: name });
    }
    found.sort_by(|a, b| b.deleted.cmp(&a.deleted).then_with(|| names::compare(&b.id, &a.id)));
    Ok(found)
}

/// Of all in it. Links aren't followed.
fn size_of(path: &Path) -> u64 {
    match path.symlink_metadata() {
        Ok(info) if info.is_dir() => fs::read_dir(path).into_iter().flatten().flatten().map(|e| size_of(&e.path())).sum(),
        Ok(info) if info.is_file() => info.len(),
        _ => 0,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::*;
    use std::sync::atomic::{AtomicBool, Ordering};

    fn go<T>(work: impl FnOnce(&mut Meter) -> T) -> T {
        work(&mut Meter::new(&AtomicBool::new(false), &|_| ()))
    }
    fn why(result: Result<Done>) -> String {
        match result.unwrap_err() {
            Failure::Problem(text) => text,
            other => panic!("{other:?}"),
        }
    }
    /// The storage has a/one.txt, a/sub/two.txt and b.txt.
    fn setup(name: &str) -> Temp {
        let d = temp(name);
        fs::create_dir_all(d.join("a/sub")).unwrap();
        fs::write(d.join("a/one.txt"), "one").unwrap();
        fs::write(d.join("a/sub/two.txt"), "two!").unwrap();
        fs::write(d.join("b.txt"), "b").unwrap();
        d
    }
    /// An id made by hand.
    fn fake(d: &Path, id: &str, info: &str, item: Option<&str>) -> PathBuf {
        let id = d.join(TRASH).join(id);
        fs::create_dir_all(id.join("files")).unwrap();
        fs::write(id.join("info"), info).unwrap();
        if let Some(item) = item {
            fs::write(id.join("files").join(item), "x").unwrap();
        }
        id
    }

    #[test]
    fn there_and_back() {
        let d = setup("trash");
        assert_eq!(read(&d).unwrap(), []);
        let ids = go(|m| trash(&[d.join("a"), d.join("b.txt")], &d, m)).unwrap().made;
        assert_eq!(names_in(&d), [TRASH]);
        assert!(d.join(TRASH).join(".nomedia").exists());
        let all = read(&d).unwrap();
        assert_eq!(all.len(), 2);
        let a = all.iter().find(|t| t.name == "a").unwrap();
        assert_eq!((a.kind, a.size, a.id.clone(), a.folder.clone()), (Kind::Dir, 7, name_of(&ids[0]), d.to_str().unwrap().into()));
        assert!((a.deleted - clock::now()).abs() < 100);

        // Something else took the place of one, and it stays.
        fs::write(d.join("b.txt"), "new").unwrap();
        let back = go(|m| restore(&ids, m)).unwrap().made;
        assert_eq!(back, [d.join("a"), d.join("b (2).txt")]);
        assert_eq!(fs::read_to_string(d.join("b.txt")).unwrap(), "new");
        assert_eq!(fs::read_to_string(d.join("b (2).txt")).unwrap(), "b");
        assert_eq!(fs::read_to_string(d.join("a/sub/two.txt")).unwrap(), "two!");
        assert_eq!((names_in(&d.join(TRASH)), read(&d).unwrap().len()), (vec![".nomedia".to_string()], 0));
        assert!(why(go(|m| restore(&ids, m))).contains("any more"));
    }

    #[test]
    fn missing_folders_are_made_again() {
        let d = setup("trash-parent");
        let ids = go(|m| trash(&[d.join("a/sub/two.txt")], &d, m)).unwrap().made;
        fs::remove_dir_all(d.join("a")).unwrap();
        assert_eq!(go(|m| restore(&ids, m)).unwrap().made, [d.join("a/sub/two.txt")]);
        // A file where the folder was: nothing changes.
        let ids = go(|m| trash(&[d.join("a/sub/two.txt")], &d, m)).unwrap().made;
        fs::remove_dir_all(d.join("a")).unwrap();
        fs::write(d.join("a"), "file").unwrap();
        assert!(go(|m| restore(&ids, m)).is_err());
        assert_eq!((fs::read_to_string(d.join("a")).unwrap(), read(&d).unwrap().len()), ("file".into(), 1));
    }

    #[test]
    fn several_of_one_name_and_newest_first() {
        let d = setup("trash-same");
        for text in ["1", "2", "3"] {
            fs::write(d.join("b.txt"), text).unwrap();
            go(|m| trash(&[d.join("b.txt")], &d, m)).unwrap();
        }
        let text = |id: &str| fs::read_to_string(d.join(TRASH).join(id).join("files/b.txt")).unwrap();
        assert_eq!(read(&d).unwrap().iter().map(|t| text(&t.id)).collect::<String>(), "321");
    }

    #[test]
    fn refuses_the_trash_and_whole_storages() {
        let d = setup("trash-refuse");
        let id = go(|m| trash(&[d.join("b.txt")], &d, m)).unwrap().made.remove(0);
        let top = d.join("a");
        for (path, top) in [
            (d.join(TRASH), &*d), (d.join(".ledgetrash"), &*d), (id.clone(), &*d), (id.join("files/b.txt"), &*d),
            (d.to_path_buf(), &*d), (d.join("a/.."), &*d), (d.join("a/../a"), &*d), (d.join("gone"), &*d), (d.join("a"), &*top),
        ] {
            assert!(go(|m| trash(&[d.join("a/one.txt"), path.clone()], top, m)).is_err(), "{path:?}");
        }
        assert!(d.join("a/one.txt").exists() && id.join("files/b.txt").exists());
        assert_eq!(names_in(&d.join("a")), ["one.txt", "sub"]);
        assert_eq!(names_in(&d.join(TRASH)).len(), 2);
        // Something else in its place is never used.
        let d = setup("trash-file");
        fs::write(d.join(TRASH), "mine").unwrap();
        assert!(go(|m| trash(&[d.join("a")], &d, m)).is_err());
        assert!(d.join("a").exists() && read(&d).unwrap().is_empty());
    }

    #[test]
    fn failing_or_stopping_keeps_items_whole() {
        let d = setup("trash-fail");
        let far = |_: &Path, _: &Path| Err(io::Error::from_raw_os_error(CROSSES));
        assert!(why(go(|m| trash_with(&[d.join("a")], &d, m, &far))).contains("keeps it apart"));
        assert_eq!((names_in(&d.join(TRASH)), names_in(&d.join("a")).len()), (vec![".nomedia".to_string()], 2));
        let stop = AtomicBool::new(false);
        let put = |a: &Path, b: &Path| {
            assert!(b.parent().unwrap().with_file_name("info").exists());
            stop.store(true, Ordering::Relaxed);
            names::put(a, b)
        };
        let result = trash_with(&[d.join("b.txt"), d.join("a")], &d, &mut Meter::new(&stop, &|_| ()), &put);
        assert_eq!((result, names_in(&d)), (Err(Failure::Stopped), vec![TRASH.to_string(), "a".into()]));
        assert_eq!(read(&d).unwrap()[0].name, "b.txt");
    }

    #[test]
    fn info_isnt_trusted() {
        let d = setup("trash-info");
        let out = temp("trash-out");
        let p = |rest: &str| format!("{}{rest}", d.to_str().unwrap());
        for (n, info) in [
            "".to_string(), "b.txt".into(), out.join("x").to_str().unwrap().into(), p("/a/../../x"), p(""), p("x/y"),
            p("/.LedgeTrash/9-9/x"), p("/.ledgetrash/x"), p("/a\0b/x"), p(&format!("/{}", "x".repeat(20_000))),
        ].iter().enumerate() {
            let id = fake(&d, &format!("5-{n}"), info, Some("x"));
            assert!(go(|m| restore(&[id.clone()], m)).is_err(), "{info:.99}");
            assert!(id.join("files/x").exists());
        }
        // Still listed, so nothing is lost from sight.
        assert_eq!(read(&d).unwrap().len(), 10);
        assert_eq!((names_in(&out).len(), names_in(&d)), (0, vec![TRASH.to_string(), "a".into(), "b.txt".into()]));
        // Paths that aren't ids.
        for path in [d.join("a"), d.join(TRASH), d.join(TRASH).join(".."), d.join(TRASH).join("5-1/files")] {
            assert!(go(|m| restore(&[path.clone()], m)).is_err(), "{path:?}");
        }
        assert_eq!(names_in(&d.join("a")), ["one.txt", "sub"]);
    }

    #[test]
    fn half_made_and_odd_ids() {
        let d = setup("trash-half");
        let old = d.join("b.txt");
        fake(&d, "7-1", old.to_str().unwrap(), None); // ended before the move
        fs::create_dir(d.join(TRASH).join("8-1")).unwrap(); // ended before the info
        fs::write(d.join(TRASH).join("stray"), "x").unwrap();
        assert!(read(&d).unwrap().is_empty());
        let id = fake(&d, "by hand", old.to_str().unwrap(), Some("b.txt"));
        fs::write(id.join("extra"), "keep").unwrap();
        assert!((read(&d).unwrap()[0].deleted - clock::now()).abs() < 100);
        assert_eq!(go(|m| restore(&[id.clone()], m)).unwrap().made, [d.join("b (2).txt")]);
        assert_eq!(names_in(&id), ["extra", "info"]);
        assert_eq!(names_in(&d.join(TRASH)), ["7-1", "8-1", "by hand", "stray"]);
    }

    #[test]
    fn deleting_an_id_deletes_for_good() {
        let d = setup("trash-delete");
        let ids = go(|m| trash(&[d.join("a"), d.join("b.txt")], &d, m)).unwrap().made;
        go(|m| crate::ops::delete(&ids[..1], m)).unwrap();
        assert_eq!(read(&d).unwrap().iter().map(|t| t.name.as_str()).collect::<Vec<_>>(), ["b.txt"]);
    }

    #[test]
    fn links_go_themselves_and_dont_lead_out() {
        let (d, out) = (setup("trash-link"), temp("trash-linked"));
        fs::write(out.join("keep"), "k").unwrap();
        #[cfg(windows)]
        let link = |at: &Path, to: &Path| {
            let made = std::process::Command::new("cmd").args(["/c", "mklink", "/J"]).arg(at).arg(to).output();
            assert!(made.unwrap().status.success());
        };
        #[cfg(unix)]
        let link = |at: &Path, to: &Path| std::os::unix::fs::symlink(to, at).unwrap();
        link(&d.join("link"), &out);
        let id = fake(&d, "3-1", d.join("link").join("x").to_str().unwrap(), Some("x"));
        assert!(go(|m| restore(&[id.clone()], m)).is_err());
        go(|m| crate::ops::delete(&[id], m)).unwrap();
        let ids = go(|m| trash(&[d.join("link")], &d, m)).unwrap().made;
        assert_eq!(read(&d).unwrap()[0].kind, Kind::Link);
        go(|m| crate::ops::delete(&ids, m)).unwrap();
        assert_eq!(names_in(&out), ["keep"]);
    }
}
