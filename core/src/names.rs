//! Names: checking them, finding free ones and putting them in order.

use std::cmp::Ordering;
use std::fs;
use std::io;
use std::path::Path;

/// The trash at the top of each storage; see trash.rs.
pub const TRASH: &str = ".LedgeTrash";

pub fn name_of(path: &Path) -> String {
    path.file_name().unwrap_or_default().to_string_lossy().into_owned()
}

/// An error in words, without the "(os error 5)" part.
pub fn plain(e: &io::Error) -> String {
    #[cfg(unix)]
    match e.raw_os_error() {
        Some(libc::ENOSPC) => return "there isn't enough free space".into(),
        Some(libc::EFBIG) => return "the file is too large for this storage".into(),
        Some(libc::EACCES | libc::EPERM) => return "Android doesn't allow it".into(),
        Some(libc::ENOENT) => return "it isn't there any more".into(),
        Some(libc::EROFS) => return "this storage is read-only".into(),
        _ => {}
    }
    let text = e.to_string();
    text.split(" (os error").next().unwrap_or(&text).trim_end_matches('.').to_string()
}

pub fn exists(path: &Path) -> bool {
    path.symlink_metadata().is_ok()
}

/// "a.txt" as "a (2).txt".
pub fn numbered(name: &str, dir: bool, n: u32) -> String {
    let (stem, end) = match name.rfind('.') {
        Some(dot) if dot > 0 && !dir => name.split_at(dot),
        _ => (name, ""),
    };
    format!("{stem} ({n}){end}")
}

/// "a.txt", "a (2).txt", ... whichever isn't taken.
pub fn unused(name: &str, dir: bool, taken: impl Fn(&str) -> bool) -> String {
    let more = (2..).map(|n| numbered(name, dir, n));
    std::iter::once(name.to_string()).chain(more).find(|n| !taken(n)).unwrap()
}

pub fn on_disk(folder: &Path) -> impl Fn(&str) -> bool + '_ {
    |n| exists(&folder.join(n))
}

/// Checks a new name; returns why it can't be used. The storage of a phone
/// refuses the same characters as Windows.
pub fn check(name: &str) -> Result<(), &'static str> {
    if name.trim_end_matches(['.', ' ']).is_empty() {
        return Err("Please type a name.");
    }
    if name.chars().any(|c| (c as u32) < 32 || "\\/:*?\"<>|".contains(c)) {
        return Err("A name can't contain any of these:  \\ / : * ? \" < > |");
    }
    if name.eq_ignore_ascii_case(TRASH) {
        return Err("Ledge keeps this name for its trash. Please choose another.");
    }
    if name.len() > 255 {
        return Err("This name is too long.");
    }
    Ok(())
}

/// Moves a file or folder on the same storage. Never replaces anything.
pub fn put(now: &Path, new: &Path) -> io::Result<()> {
    if exists(new) && !same(now, new) {
        return Err(io::Error::new(io::ErrorKind::AlreadyExists, "something else already has this name"));
    }
    #[cfg(target_os = "android")]
    if !exists(new) && knows_renameat2() {
        // This way even a file made this very moment isn't replaced.
        use std::os::unix::ffi::OsStrExt;
        let c = |p: &Path| std::ffi::CString::new(p.as_os_str().as_bytes()).map_err(io::Error::from);
        let (a, b) = (c(now)?, c(new)?);
        const HERE: libc::c_long = libc::AT_FDCWD as libc::c_long;
        const NO_REPLACE: libc::c_long = 1;
        if unsafe { libc::syscall(libc::SYS_renameat2, HERE, a.as_ptr(), HERE, b.as_ptr(), NO_REPLACE) } == 0 {
            return Ok(());
        }
        let e = io::Error::last_os_error();
        // Not every storage knows this.
        if !matches!(e.raw_os_error(), Some(libc::EINVAL | libc::ENOSYS)) {
            return Err(e);
        }
    }
    fs::rename(now, new)
}

/// Before Android 11, this call ends the whole app.
#[cfg(target_os = "android")]
fn knows_renameat2() -> bool {
    static VERSION: std::sync::OnceLock<u32> = std::sync::OnceLock::new();
    *VERSION.get_or_init(|| {
        let mut value = [0u8; libc::PROP_VALUE_MAX as usize];
        let n = unsafe { libc::__system_property_get(c"ro.build.version.sdk".as_ptr(), value.as_mut_ptr().cast()) };
        std::str::from_utf8(&value[..n.max(0) as usize]).ok().and_then(|v| v.parse().ok()).unwrap_or(0)
    }) >= 30
}

/// Whether both paths are one file, such as "a" and "A" on a phone's storage.
#[cfg(unix)]
pub fn same(a: &Path, b: &Path) -> bool {
    use std::os::unix::fs::MetadataExt;
    let id = |p: &Path| p.symlink_metadata().map(|m| (m.dev(), m.ino()));
    matches!((id(a), id(b)), (Ok(a), Ok(b)) if a == b)
}
#[cfg(not(unix))]
pub fn same(a: &Path, b: &Path) -> bool {
    a.parent() == b.parent() && name_of(a).to_lowercase() == name_of(b).to_lowercase()
}

/// Letters as they are sorted: no case, and the common accents beside their letter.
fn plain_letter(c: char) -> char {
    let c = c.to_lowercase().next().unwrap_or(c);
    match c {
        'à'..='å' | 'ā' | 'ă' | 'ą' => 'a',
        'ç' | 'ć' | 'č' => 'c',
        'ď' | 'đ' => 'd',
        'è'..='ë' | 'ē' | 'ę' | 'ě' => 'e',
        'ì'..='ï' | 'ī' | 'ı' => 'i',
        'ł' => 'l',
        'ñ' | 'ń' | 'ň' => 'n',
        'ò'..='ö' | 'ø' | 'ō' | 'ő' => 'o',
        'ř' => 'r',
        'ś' | 'š' | 'ş' => 's',
        'ť' => 't',
        'ù'..='ü' | 'ū' | 'ů' | 'ű' => 'u',
        'ý' | 'ÿ' => 'y',
        'ź' | 'ż' | 'ž' => 'z',
        _ => c,
    }
}

/// Orders names as people do: "file2" comes before "File10".
pub fn compare(a: &str, b: &str) -> Ordering {
    let (mut x, mut y) = (a.chars().peekable(), b.chars().peekable());
    loop {
        let (Some(&c), Some(&d)) = (x.peek(), y.peek()) else {
            return x.peek().is_some().cmp(&y.peek().is_some()).then_with(|| a.cmp(b));
        };
        let order = if c.is_ascii_digit() && d.is_ascii_digit() {
            let number = |it: &mut std::iter::Peekable<std::str::Chars>| {
                let mut digits = String::new();
                while let Some(c) = it.next_if(|c| c.is_ascii_digit()) {
                    if c != '0' || !digits.is_empty() {
                        digits.push(c);
                    }
                }
                digits
            };
            let (m, n) = (number(&mut x), number(&mut y));
            m.len().cmp(&n.len()).then(m.cmp(&n))
        } else {
            (x.next(), y.next());
            let (c, d) = (plain_letter(c), plain_letter(d));
            // Symbols before digits before letters.
            let class = |c: char| if c.is_alphabetic() { 2 } else { c.is_ascii_digit() as u8 };
            class(c).cmp(&class(d)).then(c.cmp(&d))
        };
        if order != Ordering::Equal {
            return order;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn natural_order() {
        let mut n = ["file10", "File2", "_x", "file1", "Éa", "eb", "Zoo", "7z", "file02", "file", "10", "a b", "ab"];
        n.sort_by(|a, b| compare(a, b));
        assert_eq!(n, ["_x", "7z", "10", "a b", "ab", "Éa", "eb", "file", "file1", "File2", "file02", "file10", "Zoo"]);
        assert_eq!(compare("99999999999999999999999", "100000000000000000000000"), Ordering::Less);
        assert_eq!(compare("a", "a"), Ordering::Equal);
        assert_ne!(compare("A", "a"), Ordering::Equal);
    }

    #[test]
    fn free_names() {
        let taken = |n: &str| ["a.txt", "a (2).txt", "v1.0", ".x"].contains(&n);
        assert_eq!(unused("a.txt", false, taken), "a (3).txt");
        assert_eq!(unused("v1.0", true, taken), "v1.0 (2)");
        assert_eq!(unused(".x", false, taken), ".x (2)");
        assert_eq!(unused("b", false, taken), "b");
    }

    #[test]
    fn checks() {
        assert!(check("a.txt").is_ok() && check(".nomedia").is_ok() && check("NUL").is_ok());
        for bad in ["", "..", ". ", "a/b", "a\\b", "a:b", "x?", "a\nb", ".ledgetrash"] {
            assert!(check(bad).is_err(), "{bad:?}");
        }
        assert!(check(&"é".repeat(128)).is_err());
    }
}
