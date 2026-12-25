//! Makes and opens ZIP files.
//!
//! Nothing is ever replaced: results get a name that is free, and an action
//! that fails or is stopped takes away only what it made itself.

use std::cell::Cell;
use std::collections::{HashMap, HashSet};
use std::fs::{self, File, OpenOptions};
use std::io::{self, BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::rc::Rc;
use std::sync::atomic::AtomicBool;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use zip::result::ZipError;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, DateTime, ZipArchive, ZipWriter};

use crate::clock;
use crate::list::{self, Kind};
use crate::meter::*;
use crate::names::{self, name_of, numbered, on_disk, unused};
use crate::ops::{check_target, free_space, gather, settle, Item, Stage};

// ---- making ----------------------------------------------------------------

/// Already compressed, so trying again would only take time.
fn is_packed(name: &str) -> bool {
    const PACKED: &str = " zip 7z rar gz xz zst jpg jpeg png gif webp heic avif mp3 m4a aac ogg opus flac \
        mp4 m4v mkv webm mov avi 3gp docx xlsx pptx epub apk jar msix cab ";
    let end = name.rsplit_once('.').map_or("", |(_, e)| e).to_lowercase();
    !end.is_empty() && PACKED.contains(&format!(" {end} "))
}

/// Puts files and folders into a new ZIP file in `folder`.
pub fn compress(sources: &[PathBuf], folder: &Path, meter: &mut Meter) -> Result<Done> {
    let (mut items, mut skipped) = (Vec::new(), 0);
    let mut used = HashSet::new();
    for source in sources {
        let Some(name) = source.file_name().and_then(|n| n.to_str()) else {
            return Err(problem("One of the names can't be put in a ZIP file."));
        };
        // Files from different folders can have the same name.
        let name = unused(name, source.is_dir(), |n| used.contains(&n.to_lowercase()));
        used.insert(name.to_lowercase());
        gather(source, name.into(), &mut items, &mut skipped, meter)?;
    }
    if items.is_empty() {
        return Err(problem("There is nothing to compress: links are left out."));
    }
    let base = match sources {
        [one] if one.is_dir() => name_of(one),
        [one] => one.file_stem().unwrap_or_default().to_string_lossy().into_owned(),
        _ if folder.file_name().is_some() => name_of(folder),
        _ => "Files".into(),
    };
    let base = format!("{base}.zip");
    // Only a finished file gets the real name.
    let stage = Stage::new(folder)?;
    let part = stage.path("0");
    let file = OpenOptions::new().write(true).create_new(true).open(&part).map_err(|e| cant_write(&base, &e))?;
    meter.total = items.iter().map(|i| i.size).sum();
    write_zip(file, &items, meter)?;
    let path = folder.join(unused(&base, false, on_disk(folder)));
    names::put(&part, &path).map_err(|e| cant_write(&base, &e))?;
    Ok(Done { made: vec![path], skipped })
}

fn write_zip(file: File, items: &[Item], meter: &mut Meter) -> Result<()> {
    let mut zip = ZipWriter::new(BufWriter::with_capacity(256 * 1024, file));
    for item in items {
        let shown = name_of(&item.path);
        let failed = |e: ZipError| cant_write(&shown, &io::Error::from(e));
        let parts: Option<Vec<_>> = item.place.iter().map(|p| p.to_str()).collect();
        let Some(name) = parts.map(|p| p.join("/")) else {
            return Err(problem(format!("\u{201C}{shown}\u{201D} has a name that ZIP files can't hold.")));
        };
        let method = if is_packed(&name) { CompressionMethod::Stored } else { CompressionMethod::Deflated };
        let mut options = SimpleFileOptions::default().compression_method(method).large_file(item.size > 0xF000_0000);
        if let Some(time) = item.modified.and_then(to_zip_time) {
            options = options.last_modified_time(time);
        }
        if item.dir {
            zip.add_directory(name, options).map_err(failed)?;
            continue;
        }
        let mut from = File::open(&item.path).map_err(|e| cant_read(&shown, &e))?;
        zip.start_file(name, options).map_err(failed)?;
        meter.copy(&mut from, &mut zip, u64::MAX, &shown, false)?;
    }
    let mut out = zip.finish().map_err(|e| cant_write("the ZIP file", &e.into()))?;
    out.flush().map_err(|e| cant_write("the ZIP file", &e))
}

// ---- opening ---------------------------------------------------------------

/// The path an entry may have on a phone's storage. `None` if it points outside.
fn safe_parts(name: &str) -> Option<Vec<String>> {
    let mut parts = Vec::new();
    for part in name.split(['/', '\\']) {
        match part {
            "" | "." => {}
            ".." => return None,
            _ => {
                let bad = |c: char| (c as u32) < 32 || ":*?\"<>|".contains(c);
                let clean: String = part.chars().map(|c| if bad(c) { '_' } else { c }).collect();
                let clean = clean.trim_end_matches(['.', ' ']);
                parts.push(match clean {
                    "" => "_".into(),
                    // Nothing from a ZIP file may pass for the trash.
                    _ if clean.eq_ignore_ascii_case(names::TRASH) => format!("_{clean}"),
                    _ => clean.into(),
                });
            }
        }
    }
    Some(parts)
}

/// Something in a ZIP file, under the name it gets when it is extracted.
struct Node {
    parent: usize,
    name: String,
    dir: bool,
    /// Its place in the ZIP file. Folders may have none.
    index: Option<usize>,
    size: u64,
    time: Option<DateTime>,
    locked: bool,
}

/// All that a ZIP file holds. Both listing and extracting go by this, so what
/// is shown is what comes out.
struct Contents {
    /// Folders come before what is in them. The first is the top.
    nodes: Vec<Node>,
    /// The folders of links, which are left out.
    links: Vec<usize>,
}

const TOP: usize = 0;

impl Contents {
    fn read(zip: &Path, meter: &mut Meter) -> Result<Contents> {
        let file = File::open(zip).map_err(|e| failed(zip, e.into()))?;
        let quick = Rc::new(Cell::new(false));
        let reader = Quick { file: BufReader::with_capacity(64 * 1024, file), at: 0, on: quick.clone() };
        let mut archive = ZipArchive::new(reader).map_err(|e| failed(zip, e))?;
        quick.set(true);
        let top = Node { parent: TOP, name: String::new(), dir: true, index: None, size: 0, time: None, locked: false };
        let mut tree = Tree { all: Contents { nodes: vec![top], links: Vec::new() }, dirs: HashMap::new(), next: HashMap::new() };
        for index in 0..archive.len() {
            meter.add(0)?;
            let e = archive.by_index_raw(index).map_err(|e| failed(zip, e))?;
            let Some(mut parts) = safe_parts(e.name()) else {
                return Err(problem("This ZIP file tries to write outside its folder, so Ledge won't open it."));
            };
            let Some(last) = parts.pop() else { continue };
            let folder = parts.into_iter().fold(TOP, |at, part| tree.folder(at, part));
            if e.is_symlink() {
                tree.all.links.push(folder);
            } else if e.is_dir() {
                let at = tree.folder(folder, last);
                tree.all.nodes[at].time = e.last_modified();
            } else {
                let at = tree.add(folder, last, false);
                let node = &mut tree.all.nodes[at];
                (node.index, node.size, node.time, node.locked) = (Some(index), e.size(), e.last_modified(), e.encrypted());
            }
        }
        Ok(tree.all)
    }

    /// The folders or files at paths such as "photos/a.jpg".
    fn find(&self, inside: &[&str]) -> Result<Vec<usize>> {
        let known: HashMap<_, _> = self.nodes.iter().enumerate().skip(1).map(|(n, e)| ((e.parent, e.name.as_str()), n)).collect();
        let step = |at, part| {
            let found = known.get(&(at, part)).copied();
            found.ok_or_else(|| problem(format!("\u{201C}{part}\u{201D} isn't in this ZIP file.")))
        };
        inside.iter().map(|path| path.split('/').filter(|p| !p.is_empty()).try_fold(TOP, step)).collect()
    }
}

/// Builds `Contents`. The storage of a phone doesn't tell "a" from "A": folders
/// that differ only so are one, and files get a number.
struct Tree {
    all: Contents,
    dirs: HashMap<(usize, String), usize>,
    /// Taken names, with the number to try next.
    next: HashMap<(usize, String), u32>,
}

impl Tree {
    fn folder(&mut self, parent: usize, name: String) -> usize {
        let key = (parent, name.to_lowercase());
        match self.dirs.get(&key) {
            Some(&at) => at,
            None => {
                let at = self.add(parent, name, true);
                self.dirs.insert(key, at);
                at
            }
        }
    }

    fn add(&mut self, parent: usize, name: String, dir: bool) -> usize {
        let key = (parent, name.to_lowercase());
        let name = match self.next.get(&key).copied() {
            None => name,
            Some(mut n) => {
                let new = loop {
                    let new = numbered(&name, dir, n);
                    n += 1;
                    if !self.next.contains_key(&(parent, new.to_lowercase())) {
                        break new;
                    }
                };
                self.next.insert(key, n);
                new
            }
        };
        self.next.insert((parent, name.to_lowercase()), 2);
        self.all.nodes.push(Node { parent, name, dir, index: None, size: 0, time: None, locked: false });
        self.all.nodes.len() - 1
    }
}

/// The library looks at each entry's place in the file just to tell its size,
/// which takes long for many. While `on`, it gets an empty header instead.
struct Quick {
    file: BufReader<File>,
    at: usize,
    on: Rc<Cell<bool>>,
}

impl Read for Quick {
    fn read(&mut self, to: &mut [u8]) -> io::Result<usize> {
        if !self.on.get() {
            return self.file.read(to);
        }
        const HEADER: [u8; 30] = {
            let mut h = [0; 30];
            (h[0], h[1], h[2], h[3]) = (b'P', b'K', 3, 4);
            h
        };
        let n = HEADER[self.at..].as_ref().read(to)?;
        self.at += n;
        Ok(n)
    }
}

impl Seek for Quick {
    fn seek(&mut self, to: SeekFrom) -> io::Result<u64> {
        if !self.on.get() {
            return self.file.seek(to);
        }
        self.at = 0;
        Ok(if let SeekFrom::Start(at) = to { at } else { 0 })
    }
}

fn failed(zip: &Path, e: ZipError) -> Failure {
    let shown = name_of(zip);
    match e {
        ZipError::Io(e) if e.kind() != io::ErrorKind::UnexpectedEof => cant_read(&shown, &e),
        ZipError::UnsupportedArchive(_) => problem("This ZIP file is packed in a way Ledge can't open."),
        _ => problem(format!("\u{201C}{shown}\u{201D} is damaged or isn't a ZIP file.")),
    }
}

/// What is in the folder `inside` ("" or "a/b") of a ZIP file, in no order.
pub fn list(zip: &Path, inside: &str) -> Result<Vec<list::Entry>> {
    let never = AtomicBool::new(false);
    let all = Contents::read(zip, &mut Meter::new(&never, &|_| ()))?;
    let folder = all.find(&[inside])?[0];
    if !all.nodes[folder].dir {
        return Err(problem("This isn't a folder."));
    }
    let seconds = |t: DateTime| Some(from_zip_time(t)?.duration_since(UNIX_EPOCH).ok()?.as_secs() as i64);
    let here = all.nodes.into_iter().skip(1).filter(|n| n.parent == folder);
    Ok(here
        .map(|n| list::Entry {
            name: n.name,
            kind: if n.dir { Kind::Dir } else { Kind::File },
            size: n.size,
            modified: n.time.and_then(seconds).unwrap_or(0),
        })
        .collect())
}

/// Unpacks a ZIP file into a new folder beside it.
pub fn extract(zip: &Path, meter: &mut Meter) -> Result<Done> {
    let all = Contents::read(zip, meter)?;
    if all.nodes.len() == 1 {
        return Err(problem(format!("\u{201C}{}\u{201D} is empty.", name_of(zip))));
    }
    // Photos.zip with only a folder Photos in it shouldn't become Photos/Photos.
    let stem = zip.file_stem().unwrap_or_default().to_string_lossy().trim_end_matches(['.', ' ']).to_string();
    let stem = if stem.is_empty() { "Files".to_string() } else { stem };
    let mut tops = (1..all.nodes.len()).filter(|&n| all.nodes[n].parent == TOP);
    let root = match (tops.next(), tops.next()) {
        (Some(one), None) if all.nodes[one].dir && all.nodes[one].name.to_lowercase() == stem.to_lowercase() => one,
        _ => TOP,
    };
    let folder = zip.parent().unwrap_or(zip);
    let stage = Stage::new(folder)?;
    unpack(zip, &all, &[root], &stage, meter)?;
    Ok(Done { made: settle(vec![(stage.path("0"), stem, true)], folder)?, skipped: all.links.len() })
}

/// Unpacks only some files, or folders with all in them, into `target`.
pub fn extract_some(zip: &Path, inside: &[PathBuf], target: &Path, meter: &mut Meter) -> Result<Done> {
    check_target(target)?;
    let all = Contents::read(zip, meter)?;
    let paths: Vec<_> = inside.iter().map(|p| p.to_str().unwrap_or_default()).collect();
    let mut tops = all.find(&paths)?;
    if tops.contains(&TOP) {
        return Err(problem("Nothing is selected."));
    }
    let mut chosen = HashSet::new();
    tops.retain(|&t| chosen.insert(t)); // each once
    // A file inside a chosen folder comes with it.
    let within = |n: usize| {
        let mut above = std::iter::successors(Some(all.nodes[n].parent), |&a| (a != TOP).then(|| all.nodes[a].parent));
        above.any(|a| chosen.contains(&a))
    };
    tops.retain(|&t| !within(t));
    let stage = Stage::new(target)?;
    let skipped = unpack(zip, &all, &tops, &stage, meter)?;
    let done = tops.iter().enumerate().map(|(n, &t)| (stage.path(n.to_string()), all.nodes[t].name.clone(), all.nodes[t].dir));
    Ok(Done { made: settle(done.collect(), target)?, skipped })
}

/// Unpacks `tops` with all in them into `stage`, as "0", "1" and so on. Returns
/// how many links were left out.
fn unpack(zip: &Path, all: &Contents, tops: &[usize], stage: &Stage, meter: &mut Meter) -> Result<usize> {
    // Where each one goes. Parents come first, so one pass is enough.
    let mut paths: Vec<Option<PathBuf>> = vec![None; all.nodes.len()];
    for (n, &top) in tops.iter().enumerate() {
        paths[top] = Some(stage.path(n.to_string()));
    }
    let inside: Vec<bool> = all.nodes.iter().enumerate().fold(Vec::with_capacity(paths.len()), |mut known, (n, node)| {
        known.push(paths[n].is_some() || n != TOP && known[node.parent]);
        known
    });
    let chosen = || all.nodes.iter().zip(&inside).filter(|(_, &yes)| yes).map(|(node, _)| node);
    if chosen().any(|n| n.locked) {
        return Err(problem("This ZIP file has a password, which Ledge can't open yet."));
    }
    meter.total = chosen().fold(0, |sum, n| sum.saturating_add(n.size));
    if free_space(&stage.path("")).is_some_and(|free| free < meter.total) {
        return Err(problem("There isn't enough free space to extract this."));
    }
    let file = File::open(zip).map_err(|e| failed(zip, e.into()))?;
    let mut archive = ZipArchive::new(BufReader::with_capacity(256 * 1024, file)).map_err(|e| failed(zip, e))?;
    for (n, node) in all.nodes.iter().enumerate().filter(|(n, _)| inside[*n]) {
        meter.add(0)?;
        let path = match paths[n].take() {
            Some(path) => path,
            None => {
                // The names are free already, unless this storage sees even more of them as equal.
                let dir = paths[node.parent].as_ref().unwrap();
                dir.join(unused(&node.name, node.dir, on_disk(dir)))
            }
        };
        if let Some(index) = node.index {
            let mut from = archive.by_index(index).map_err(|e| failed(zip, e))?;
            let mut to = OpenOptions::new().write(true).create_new(true).open(&path).map_err(|e| cant_write(&node.name, &e))?;
            meter.copy(&mut from, &mut to, node.size, &node.name, true)?;
            if let Some(time) = node.time.and_then(from_zip_time) {
                let _ = to.set_modified(time);
            }
        } else {
            fs::create_dir(&path).map_err(|e| cant_write(&node.name, &e))?;
        }
        paths[n] = Some(path);
    }
    meter.add(0)?;
    Ok(all.links.iter().filter(|&&folder| inside[folder]).count())
}

// ---- times -----------------------------------------------------------------

/// ZIP files hold local time in steps of two seconds, from 1980 on.
fn to_zip_time(time: SystemTime) -> Option<DateTime> {
    let t = clock::local(time.duration_since(UNIX_EPOCH).ok()?.as_secs() as i64);
    let year = u16::try_from(t.tm_year + 1900).ok()?;
    let (month, day) = (t.tm_mon as u8 + 1, t.tm_mday as u8);
    DateTime::from_date_and_time(year, month, day, t.tm_hour as u8, t.tm_min as u8, t.tm_sec as u8).ok()
}

fn from_zip_time(t: DateTime) -> Option<SystemTime> {
    if t.month() == 0 || t.day() == 0 {
        return None; // not filled in
    }
    let n = |v: u8| v as i32;
    let at = clock::seconds(t.year() as i32, n(t.month()), n(t.day()), n(t.hour()), n(t.minute()), n(t.second()))?;
    Some(UNIX_EPOCH + Duration::from_secs(at.try_into().ok()?))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{names_in as names, temp};
    use std::sync::atomic::Ordering;

    fn compress(from: &[PathBuf], to: &Path) -> Result<Done> {
        super::compress(from, to, &mut Meter::new(&AtomicBool::new(false), &|_| ()))
    }
    fn extract(zip: &Path) -> Result<Done> {
        super::extract(zip, &mut Meter::new(&AtomicBool::new(false), &|_| ()))
    }
    fn path(result: Result<Done>) -> PathBuf {
        result.unwrap().made.remove(0)
    }
    /// A ZIP file with these entries, however odd.
    fn odd(path: &Path, entries: &[(&str, &str)]) {
        let mut zip = ZipWriter::new(File::create(path).unwrap());
        for (name, text) in entries {
            zip.start_file(*name, SimpleFileOptions::default().compression_method(CompressionMethod::Stored)).unwrap();
            zip.write_all(text.as_bytes()).unwrap();
        }
        zip.finish().unwrap();
    }
    fn why(result: Result<Done>) -> String {
        match result.unwrap_err() {
            Failure::Problem(text) => text,
            other => panic!("{other:?}"),
        }
    }

    #[test]
    fn there_and_back() {
        let d = temp("zip-round");
        let photos = d.join("Photos");
        fs::create_dir_all(photos.join("empty")).unwrap();
        fs::create_dir_all(photos.join("día/深い")).unwrap();
        let big: Vec<u8> = (0..700_000u32).flat_map(|i| (i / 7).to_le_bytes()).collect();
        fs::write(photos.join("día/深い/big.bin"), &big).unwrap();
        fs::write(photos.join("a.jpg"), "not really").unwrap();
        fs::write(photos.join("none.txt"), "").unwrap();
        let old = UNIX_EPOCH + Duration::from_secs(1_500_000_000);
        File::options().write(true).open(photos.join("a.jpg")).unwrap().set_modified(old).unwrap();

        let made = compress(&[photos.clone()], &d).unwrap();
        assert_eq!((name_of(&made.made[0]).as_str(), made.skipped), ("Photos.zip", 0));
        assert!(made.made[0].metadata().unwrap().len() < big.len() as u64 / 2);
        assert_eq!(name_of(&path(compress(&[photos], &d))), "Photos (2).zip");

        // The first one is still there, so this gets a new name and no second level.
        let out = path(extract(&made.made[0]));
        assert_eq!(name_of(&out), "Photos (2)");
        assert_eq!(names(&out), ["a.jpg", "día", "empty", "none.txt"]);
        assert!(fs::read(out.join("día/深い/big.bin")).unwrap() == big);
        assert_eq!(out.join("a.jpg").metadata().unwrap().modified().unwrap(), old);
        assert_eq!(names(&d), ["Photos", "Photos (2)", "Photos (2).zip", "Photos.zip"]);
    }

    #[test]
    fn several_files_and_same_names() {
        let d = temp("zip-several");
        for n in ["x", "y"] {
            fs::create_dir(d.join(n)).unwrap();
            fs::write(d.join(n).join("a.txt"), n).unwrap();
        }
        let zip = path(compress(&[d.join("x/a.txt"), d.join("y/a.txt")], &d));
        assert_eq!(name_of(&zip), format!("{}.zip", name_of(&d)));
        let out = path(extract(&zip));
        assert_eq!(fs::read_to_string(out.join("a.txt")).unwrap(), "x");
        assert_eq!(fs::read_to_string(out.join("a (2).txt")).unwrap(), "y");
        assert_eq!(name_of(&path(compress(&[d.join("x/a.txt")], &d))), "a.zip");
    }

    #[test]
    fn nothing_gets_out_of_the_folder() {
        let d = temp("zip-unsafe");
        let zip = d.join("in/bad.zip");
        fs::create_dir(d.join("in")).unwrap();
        for name in ["../evil.txt", "ok/../../evil.txt", "..\\evil.txt", "a\\..\\..\\evil.txt"] {
            odd(&zip, &[("fine.txt", "1"), (name, "2")]);
            assert!(why(extract(&zip)).contains("outside"), "{name}");
            assert_eq!((names(&d), names(&d.join("in"))), (vec!["in".to_string()], vec!["bad.zip".to_string()]));
        }
        odd(&zip, &[("/abs.txt", "1"), ("C:\\win.txt", "2"), ("a.txt:hidden", "3"), ("Dot.", "5"), ("q?/x", "7"), ("...", "8")]);
        assert_eq!(names(&path(extract(&zip))), ["C_", "Dot", "_", "a.txt_hidden", "abs.txt", "q_"]);
    }

    fn some(zip: &Path, inside: &[&str], to: &Path) -> Result<Done> {
        let inside: Vec<_> = inside.iter().map(PathBuf::from).collect();
        super::extract_some(zip, &inside, to, &mut Meter::new(&AtomicBool::new(false), &|_| ()))
    }
    /// "name size" in order, folders with a "/".
    fn look(zip: &Path, inside: &str) -> Vec<String> {
        let mut all: Vec<_> = super::list(zip, inside).unwrap().iter()
            .map(|e| if e.kind == Kind::Dir { format!("{}/", e.name) } else { format!("{} {}", e.name, e.size) }).collect();
        all.sort();
        all
    }

    #[test]
    fn looks_inside() {
        let d = temp("zip-look");
        let zip = d.join("a.zip");
        odd(&zip, &[("x/y/deep.txt", "1234"), ("top.txt", "1"), ("x/.hidden", ""), ("X/more.txt", "12"), ("win\\dows.txt", "123")]);
        assert_eq!(look(&zip, ""), ["top.txt 1", "win/", "x/"]);
        assert_eq!(look(&zip, "x"), [".hidden 0", "more.txt 2", "y/"]);
        assert_eq!((look(&zip, "x/y"), look(&zip, "/x//y/")), (vec!["deep.txt 4".to_string()], vec!["deep.txt 4".to_string()]));
        for bad in ["no", "x/no", "top.txt", "x/..", "top.txt/x"] {
            assert!(super::list(&zip, bad).is_err(), "{bad}");
        }
        assert!(super::list(&d.join("gone.zip"), "").is_err());
        odd(&zip, &[("fine.txt", "1"), ("../evil.txt", "2")]);
        assert!(super::list(&zip, "").is_err());
        odd(&zip, &[]);
        assert!(look(&zip, "").is_empty());
        fs::write(&zip, "hello").unwrap();
        assert!(super::list(&zip, "").is_err());
        // Times survive, also those of folders that are really in there.
        fs::create_dir(d.join("f")).unwrap();
        fs::write(d.join("f/t"), "").unwrap();
        let old = UNIX_EPOCH + Duration::from_secs(1_500_000_000);
        File::options().write(true).open(d.join("f/t")).unwrap().set_modified(old).unwrap();
        let zip = path(compress(&[d.join("f")], &d));
        assert_eq!(super::list(&zip, "f").unwrap()[0].modified, 1_500_000_000);
        assert!((super::list(&zip, "").unwrap()[0].modified - clock::now()).abs() < 100);
    }

    #[test]
    fn takes_out_some() {
        let d = temp("zip-some");
        let (zip, to) = (d.join("a.zip"), d.join("to"));
        fs::create_dir(&to).unwrap();
        odd(&zip, &[("x/y/deep.txt", "deep"), ("x/one.txt", "one"), ("x/two.txt", "two"), ("xy.txt", "no"), ("y/one.txt", "other")]);
        fs::write(to.join("one.txt"), "mine").unwrap();
        let done = some(&zip, &["x/one.txt", "x/y", "y/one.txt", "x/one.txt"], &to).unwrap();
        assert_eq!(done.made.iter().map(|p| name_of(p)).collect::<Vec<_>>(), ["one (2).txt", "y", "one (3).txt"]);
        let read = |p: &str| fs::read_to_string(to.join(p)).unwrap();
        assert_eq!([read("one.txt"), read("one (2).txt"), read("one (3).txt"), read("y/deep.txt")], ["mine", "one", "other", "deep"]);
        // A folder and something in it.
        assert_eq!(name_of(&path(some(&zip, &["x/y/deep.txt", "x"], &to))), "x");
        assert_eq!(names(&to.join("x")), ["one.txt", "two.txt", "y"]);
        let before = names(&to);
        for bad in [&["x/one.txt", "gone"][..], &[""], &["../a.zip"], &["x/../x"]] {
            assert!(some(&zip, bad, &to).is_err(), "{bad:?}");
        }
        assert!(some(&zip, &["x"], &d.join("nowhere")).is_err());
        assert_eq!((names(&to), names(&d)), (before, vec!["a.zip".to_string(), "to".into()]));
    }

    #[test]
    fn shows_what_comes_out() {
        let d = temp("zip-same");
        let zip = d.join("z.zip");
        let all = [("a.txt", "1"), ("A.txt", "22"), ("a?.txt", "333"), ("a*.txt", "4444"), ("a (2).txt", "55555"), ("a:.txt", "666666"),
            ("f", "1"), ("f/in", "22"), ("F/also", "333"), (".LedgeTrash/1/info", "x")];
        odd(&zip, &all);
        assert_eq!(look(&zip, ""), ["A (2).txt 2", "_.LedgeTrash/", "a (2) (2).txt 5", "a.txt 1", "a_ (2).txt 4", "a_ (3).txt 6", "a_.txt 3", "f (2)/", "f 1"]);
        assert_eq!(look(&zip, "f (2)"), ["also 3", "in 2"]);
        let out = path(extract(&zip));
        let on_disk: Vec<_> = names(&out).into_iter().map(|n| match out.join(&n).metadata().unwrap() {
            m if m.is_dir() => format!("{n}/"),
            m => format!("{n} {}", m.len()),
        }).collect();
        let mut on_disk = on_disk;
        on_disk.sort();
        assert_eq!(on_disk, look(&zip, ""));
        let to = d.join("to");
        fs::create_dir(&to).unwrap();
        for (name, text) in [("A (2).txt", "22"), ("a_ (3).txt", "666666"), ("f (2)/also", "333")] {
            assert_eq!(fs::read_to_string(path(some(&zip, &[name], &to))).unwrap(), text, "{name}");
        }
    }

    #[test]
    fn passwords_and_links() {
        let d = temp("zip-locked");
        let zip = d.join("a.zip");
        odd(&zip, &[("open.txt", "1"), ("locked.txt", "2")]);
        // Marks the second one as locked, in the list at the end.
        let mut bytes = fs::read(&zip).unwrap();
        let at = bytes.windows(4).rposition(|w| w == b"PK\x01\x02").unwrap();
        bytes[at + 8] |= 1;
        fs::write(&zip, &bytes).unwrap();
        assert_eq!(look(&zip, ""), ["locked.txt 1", "open.txt 1"]);
        assert!(why(extract(&zip)).contains("password"));
        assert!(why(some(&zip, &["locked.txt"], &d)).contains("password"));
        assert_eq!(name_of(&path(some(&zip, &["open.txt"], &d))), "open.txt");
        assert_eq!(names(&d), ["a.zip", "open.txt"]);

        let mut out = ZipWriter::new(File::create(&zip).unwrap());
        out.add_symlink("dir/link", "/etc", SimpleFileOptions::default()).unwrap();
        out.start_file("dir/file", SimpleFileOptions::default()).unwrap();
        out.start_file("other", SimpleFileOptions::default()).unwrap();
        out.finish().unwrap();
        assert_eq!((look(&zip, "dir"), look(&zip, "").len()), (vec!["file 0".to_string()], 2));
        assert_eq!(some(&zip, &["dir"], &d).unwrap().skipped, 1);
        assert_eq!(some(&zip, &["other"], &d).unwrap().skipped, 0);
        assert_eq!(extract(&zip).unwrap().skipped, 1);
    }

    #[test]
    fn many_entries_are_quick() {
        let d = temp("zip-many");
        let zip = d.join("a.zip");
        let mut out = ZipWriter::new(BufWriter::new(File::create(&zip).unwrap()));
        for n in 0..60_000 {
            // A third of them all want one name.
            let name = if n % 3 == 0 { format!("same/a{}.txt", ["?", "*", ":", "<", ">", "|", "\""].iter().cycle().skip(n % 7).take(1 + n % 5).copied().collect::<String>()) } else { format!("d{}/f{n}.txt", n % 100) };
            let _ = out.start_file(name, SimpleFileOptions::default().compression_method(CompressionMethod::Stored));
        }
        out.finish().unwrap();
        let start = std::time::Instant::now();
        assert_eq!(super::list(&zip, "").unwrap().len(), 101);
        let took = start.elapsed();
        println!("listed in {took:?}");
        assert!(took < Duration::from_secs(4), "{took:?}");
        let inside = super::list(&zip, "d1").unwrap();
        assert_eq!(inside.len(), 400);
        let inside: Vec<_> = inside.iter().map(|e| format!("d1/{}", e.name)).collect();
        let done = some(&zip, &inside.iter().map(|s| s.as_str()).collect::<Vec<_>>(), &d).unwrap();
        assert_eq!((done.made.len(), names(&d).len()), (400, 401));
    }

    #[test]
    fn stopping_and_damage_leave_nothing() {
        let d = temp("zip-stop");
        fs::create_dir(d.join("in")).unwrap();
        let noise: Vec<u8> = (0..3_000_000u64).map(|i| (i.wrapping_mul(0x9E37_79B9_7F4A_7C15) >> 56) as u8).collect();
        for n in 0..12 {
            fs::write(d.join(format!("in/{n}.bin")), &noise).unwrap();
        }
        let (stop, calls) = (AtomicBool::new(false), Cell::new(0));
        let halt = |_| {
            calls.set(calls.get() + 1);
            stop.store(true, Ordering::Relaxed);
        };
        let mut meter = Meter::new(&stop, &halt);
        assert_eq!(super::compress(&[d.join("in")], &d, &mut meter), Err(Failure::Stopped));
        assert_eq!((calls.get(), names(&d)), (1, vec!["in".to_string()]));

        odd(&d.join("a.zip"), &[("one.txt", "fine"), ("sub/two.txt", "find me here")]);
        assert_eq!(super::extract(&d.join("a.zip"), &mut meter), Err(Failure::Stopped));
        let mut bytes = fs::read(d.join("a.zip")).unwrap();
        let at = bytes.windows(7).position(|w| w == b"find me").unwrap();
        bytes[at] = b'F';
        fs::write(d.join("a.zip"), &bytes).unwrap();
        assert!(why(extract(&d.join("a.zip"))).contains("damaged"));
        assert!(why(some(&d.join("a.zip"), &["one.txt", "sub"], &d.join("in"))).contains("damaged"));
        assert_eq!(names(&d.join("in")).len(), 12);
        let inside = [PathBuf::from("one.txt")];
        assert_eq!(super::extract_some(&d.join("a.zip"), &inside, &d.join("in"), &mut meter), Err(Failure::Stopped));
        fs::write(d.join("a.zip"), "hello").unwrap();
        assert!(why(extract(&d.join("a.zip"))).contains("isn't a ZIP"));
        assert!(compress(&[d.join("gone")], &d).is_err());
        assert_eq!(names(&d), ["a.zip", "in"]);
    }
}
