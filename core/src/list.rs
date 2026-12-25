//! The files of a folder, sorted and grouped.

use std::cmp::Ordering;
use std::path::Path;
use std::time::UNIX_EPOCH;
use std::{fs, io};

use crate::group::{self, Dates, GroupBy, Key};
use crate::names;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Kind {
    Dir,
    File,
    Link,
}

#[derive(Clone, PartialEq, Debug)]
pub struct Entry {
    pub name: String,
    pub kind: Kind,
    pub size: u64,
    /// Seconds since 1970.
    pub modified: i64,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum SortKey {
    Name,
    Modified,
    Size,
    Type,
}

impl Entry {
    fn is_dir(&self) -> bool {
        self.kind == Kind::Dir
    }

    /// In lower case, without the dot. Empty for folders and names such as ".nomedia".
    fn extension(&self) -> String {
        match self.name.rsplit_once('.') {
            Some((stem, end)) if !self.is_dir() && !stem.is_empty() => end.to_lowercase(),
            _ => String::new(),
        }
    }
}

fn seconds(info: &fs::Metadata) -> i64 {
    match info.modified().map(|t| t.duration_since(UNIX_EPOCH)) {
        Ok(Ok(after)) => after.as_secs() as i64,
        Ok(Err(before)) => -(before.duration().as_secs() as i64),
        Err(_) => 0,
    }
}

pub fn read(folder: &Path, show_hidden: bool) -> io::Result<Vec<Entry>> {
    let mut all = Vec::new();
    for entry in fs::read_dir(folder)? {
        let entry = entry?;
        let name = entry.file_name().to_string_lossy().into_owned();
        // The trash has a screen of its own, and must not be changed by hand.
        if !show_hidden && name.starts_with('.') || name.eq_ignore_ascii_case(names::TRASH) {
            continue;
        }
        // Doesn't follow links.
        let info = match entry.metadata() {
            Ok(info) => info,
            Err(e) if e.kind() == io::ErrorKind::NotFound => continue, // gone since
            Err(_) => {
                let dir = entry.file_type().is_ok_and(|t| t.is_dir());
                all.push(Entry { name, kind: if dir { Kind::Dir } else { Kind::File }, size: 0, modified: 0 });
                continue;
            }
        };
        let kind = match info.file_type() {
            t if t.is_symlink() => Kind::Link,
            t if t.is_dir() => Kind::Dir,
            _ => Kind::File,
        };
        let size = if kind == Kind::File { info.len() } else { 0 };
        all.push(Entry { name, kind, size, modified: seconds(&info) });
    }
    Ok(all)
}

/// Folders come first in both directions, unless `mixed`.
pub fn sort(entries: &mut [Entry], key: SortKey, descending: bool, mixed: bool) {
    let directed = |o: Ordering| if descending { o.reverse() } else { o };
    // Equal ones follow the names, in the same direction.
    entries.sort_by(|a, b| directed(names::compare(&a.name, &b.name)));
    match key {
        SortKey::Name => {}
        SortKey::Modified => entries.sort_by(|a, b| directed(a.modified.cmp(&b.modified))),
        SortKey::Size => entries.sort_by(|a, b| directed(a.size.cmp(&b.size))),
        SortKey::Type if descending => entries.sort_by_cached_key(|e| std::cmp::Reverse(e.extension())),
        SortKey::Type => entries.sort_by_cached_key(Entry::extension),
    }
    if !mixed {
        entries.sort_by_key(|e| !e.is_dir());
    }
}

fn type_key(e: &Entry) -> Key {
    match e.extension() {
        _ if e.is_dir() => (0, "Folders".into()),
        end if end.is_empty() || end.contains(' ') => (2, "Other files".into()),
        end => (1, format!("{} files", end.to_uppercase())),
    }
}

/// Entries in the order to show, each with the label of its group.
pub fn arrange(mut entries: Vec<Entry>, key: SortKey, descending: bool, by: GroupBy, dates: &Dates) -> Vec<(String, Entry)> {
    sort(&mut entries, key, descending, by == GroupBy::Date);
    if by == GroupBy::None {
        return entries.into_iter().map(|e| (String::new(), e)).collect();
    }
    let (rows, groups) = group::arrange((0..entries.len()).collect(), |i| {
        let e = &entries[i];
        match by {
            GroupBy::Date => dates.key(e.modified),
            GroupBy::Type => type_key(e),
            GroupBy::Size => group::size_key(e.is_dir(), e.size),
            _ => group::name_key(&e.name),
        }
    });
    let labels = groups.iter().flat_map(|g| g.rows.clone().map(|_| g.label.clone()));
    labels.zip(rows).map(|(label, i)| (label, entries[i].clone())).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::clock;
    use crate::testing::temp;

    fn e(name: &str, kind: Kind, size: u64, modified: i64) -> Entry {
        Entry { name: name.into(), kind, size, modified }
    }
    fn some() -> Vec<Entry> {
        use Kind::*;
        vec![
            e("b.txt", File, 5, 30),
            e("Zed", Dir, 0, 10),
            e("a10.jpg", File, 9, 20),
            e("a2.TXT", File, 5, 40),
            e("abc", Dir, 0, 50),
            e("README", File, 1, 5),
        ]
    }
    fn sorted(key: SortKey, descending: bool, mixed: bool) -> String {
        let mut all = some();
        sort(&mut all, key, descending, mixed);
        all.iter().map(|e| e.name.as_str()).collect::<Vec<_>>().join(" ")
    }

    #[test]
    fn hides_the_trash() {
        let d = temp("list-trash");
        for name in [names::TRASH, ".other"] {
            std::fs::create_dir(d.join(name)).unwrap();
        }
        assert_eq!(read(&d, true).unwrap().iter().map(|e| e.name.as_str()).collect::<Vec<_>>(), [".other"]);
        assert!(read(&d, false).unwrap().is_empty());
    }

    #[test]
    fn sorts() {
        use SortKey::*;
        for (key, descending, mixed, want) in [
            (Name, false, false, "abc Zed a2.TXT a10.jpg b.txt README"),
            (Name, true, false, "Zed abc README b.txt a10.jpg a2.TXT"),
            (Modified, false, false, "Zed abc README a10.jpg b.txt a2.TXT"),
            (Modified, true, false, "abc Zed a2.TXT b.txt a10.jpg README"),
            (Modified, true, true, "abc a2.TXT b.txt a10.jpg Zed README"),
            (Size, false, false, "abc Zed README a2.TXT b.txt a10.jpg"),
            (Size, true, false, "Zed abc a10.jpg b.txt a2.TXT README"),
            (Type, false, false, "abc Zed README a10.jpg a2.TXT b.txt"),
            (Type, true, false, "Zed abc b.txt a2.TXT a10.jpg README"),
        ] {
            assert_eq!(sorted(key, descending, mixed), want, "{key:?} {descending} {mixed}");
        }
    }

    #[test]
    fn groups() {
        let dates = Dates::at(clock::now(), 0);
        let show = |key, by| {
            let all = arrange(some(), key, false, by, &dates);
            all.iter().map(|(g, e)| format!("{g}:{}", e.name)).collect::<Vec<_>>().join(", ")
        };
        assert_eq!(
            show(SortKey::Name, GroupBy::Type),
            "Folders:abc, Folders:Zed, JPG files:a10.jpg, TXT files:a2.TXT, TXT files:b.txt, Other files:README"
        );
        assert_eq!(show(SortKey::Name, GroupBy::Name), "A:abc, A:a2.TXT, A:a10.jpg, B:b.txt, R:README, Z:Zed");
        assert!(show(SortKey::Size, GroupBy::Size).starts_with("Folders:abc, Folders:Zed, Small (under 1 MB):README"));
        // Only dates mix folders and files.
        assert_eq!(
            show(SortKey::Modified, GroupBy::Date),
            "Older:README, Older:Zed, Older:a10.jpg, Older:b.txt, Older:a2.TXT, Older:abc"
        );
        assert!(show(SortKey::Name, GroupBy::None).starts_with(":abc, :Zed, :a2.TXT"));
    }

    #[test]
    fn reads() {
        let d = temp("list");
        let name = "día \u{1F600}.txt";
        fs::create_dir(d.join("dir")).unwrap();
        fs::write(d.join(name), "1234").unwrap();
        fs::write(d.join(".hidden"), "").unwrap();
        let old = UNIX_EPOCH + std::time::Duration::from_secs(1_500_000_000);
        fs::File::options().write(true).open(d.join(name)).unwrap().set_modified(old).unwrap();
        let mut all = read(&d, false).unwrap();
        sort(&mut all, SortKey::Name, false, false);
        assert_eq!((all.len(), all[0].kind, all[0].size), (2, Kind::Dir, 0));
        assert_eq!(all[1], e(name, Kind::File, 4, 1_500_000_000));
        assert_eq!(read(&d, true).unwrap().len(), 3);
        assert!(read(&d.join("gone"), true).is_err());
        assert!(read(&d.join("dir"), true).unwrap().is_empty());
    }

    #[test]
    fn big_folders() {
        let file = |i: u64| e(&format!("IMG_{}.jpg", i * 7919 % 20_000), Kind::File, i, 0);
        let start = std::time::Instant::now();
        let all = arrange((0..20_000).map(file).collect(), SortKey::Type, true, GroupBy::Date, &Dates::at(clock::now(), 0));
        assert_eq!((all.len(), all[0].1.name.as_str()), (20_000, "IMG_19999.jpg"));
        assert!(start.elapsed().as_secs() < 5);
    }
}
