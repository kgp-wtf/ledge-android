//! Sorting files into groups with a heading: by date, type, size or name.

use std::collections::BTreeMap;
use std::ops::Range;

use crate::clock;

#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum GroupBy {
    None,
    Date,
    Type,
    Size,
    Name,
}

#[derive(Clone, PartialEq, Debug)]
pub struct Group {
    pub label: String,
    pub rows: Range<usize>,
}

/// Decides the order of groups, then their label.
pub type Key = (u32, String);

/// Puts `shown` in the order of its groups. The order inside each stays the
/// same.
pub fn arrange(
    shown: Vec<usize>,
    mut key: impl FnMut(usize) -> Key,
) -> (Vec<usize>, Vec<Group>) {
    let mut found: BTreeMap<(u32, String, String), Vec<usize>> = BTreeMap::new();
    for i in shown {
        let (rank, label) = key(i);
        found.entry((rank, label.to_lowercase(), label)).or_default().push(i);
    }
    let (mut rows, mut groups) = (Vec::new(), Vec::new());
    for ((_, _, label), files) in found {
        let first = rows.len();
        rows.extend(files);
        groups.push(Group { label, rows: first..rows.len() });
    }
    (rows, groups)
}

const DATES: [&str; 8] = [
    "Today", "Yesterday", "Earlier this week", "Last week",
    "Earlier this month", "Last month", "Earlier this year", "Older",
];

/// When each of `DATES` but the last begins, in seconds since 1970.
pub struct Dates([i64; 7]);

impl Dates {
    /// `first` is the first day of the week, 0 for Monday.
    pub fn at(now: i64, first: i32) -> Self {
        let t = clock::local(now);
        let (y, m, d) = (t.tm_year + 1900, t.tm_mon + 1, t.tm_mday);
        // Each midnight is worked out by itself: days aren't always 24 hours long.
        let day = |y, m, d| clock::seconds(y, m, d, 0, 0, 0).unwrap_or(i64::MIN);
        // tm_wday counts from Sunday.
        let week = d - (t.tm_wday + 13 - first.clamp(0, 6)) % 7;
        let last_month = if m == 1 { day(y - 1, 12, 1) } else { day(y, m - 1, 1) };
        Dates([day(y, m, d), day(y, m, d - 1), day(y, m, week), day(y, m, week - 7), day(y, m, 1), last_month, day(y, 1, 1)])
    }

    pub fn key(&self, modified: i64) -> Key {
        let at = self.0.iter().position(|&start| modified >= start).unwrap_or(7);
        (at as u32, DATES[at].into())
    }
}

pub fn size_key(is_dir: bool, size: u64) -> Key {
    match size {
        _ if is_dir => (0, "Folders".into()),
        0x640_0000.. => (1, "Large (over 100 MB)".into()),
        0x10_0000.. => (2, "Medium (1 to 100 MB)".into()),
        _ => (3, "Small (under 1 MB)".into()),
    }
}

pub fn name_key(name: &str) -> Key {
    match name.chars().next() {
        Some(c) if c.is_alphabetic() => (2, c.to_uppercase().collect()),
        Some(c) if c.is_ascii_digit() => (1, "0 to 9".into()),
        _ => (0, "Symbols".into()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(y: i32, m: i32, d: i32) -> i64 {
        clock::seconds(y, m, d, 12, 0, 0).unwrap()
    }
    fn label(today: i64, first: i32, file: i64) -> String {
        Dates::at(today, first).key(file).1
    }

    #[test]
    fn dates() {
        let thursday = at(2026, 12, 24);
        for ((y, m, d), want) in [
            ((2026, 12, 25), "Today"), // a wrong clock somewhere
            ((2026, 12, 24), "Today"),
            ((2026, 12, 23), "Yesterday"),
            ((2026, 12, 21), "Earlier this week"),
            ((2026, 12, 20), "Last week"),
            ((2026, 12, 14), "Last week"),
            ((2026, 12, 13), "Earlier this month"),
            ((2026, 12, 1), "Earlier this month"),
            ((2026, 11, 30), "Last month"),
            ((2026, 10, 31), "Earlier this year"),
            ((2025, 12, 31), "Older"),
            ((1980, 1, 2), "Older"),
        ] {
            assert_eq!(label(thursday, 0, at(y, m, d)), want, "{y}-{m}-{d}");
        }
        assert_eq!(label(thursday, 6, at(2026, 12, 20)), "Earlier this week");
        assert_eq!(label(at(2027, 1, 1), 0, at(2026, 12, 31)), "Yesterday");
        assert_eq!(label(at(2027, 1, 20), 0, at(2026, 12, 31)), "Last month");
        assert_eq!(label(at(2027, 1, 20), 0, at(2026, 11, 30)), "Older");
        assert_eq!(label(at(2026, 12, 27), 0, at(2026, 12, 21)), "Earlier this week");
        assert_eq!(label(at(2026, 12, 21), 0, at(2026, 12, 19)), "Last week");
    }

    #[test]
    fn sizes_and_names() {
        assert_eq!(size_key(true, 0).1, "Folders");
        assert_eq!((size_key(false, 1 << 20).0, size_key(false, (1 << 20) - 1).0, size_key(false, 100 << 20).0), (2, 3, 1));
        assert_eq!(name_key("éa").1, "É");
        assert_eq!((name_key("7z").0, name_key("_x").0, name_key("").0), (1, 0, 0));
    }

    #[test]
    fn arranges() {
        let names = ["b1", "a1", "B2", "c", "a2"];
        let key = |i: usize| name_key(names[i]);
        let (rows, groups) = arrange((0..5).collect(), key);
        assert_eq!(rows, [1, 4, 0, 2, 3]);
        assert_eq!(groups.iter().map(|g| (g.label.as_str(), g.rows.clone())).collect::<Vec<_>>(), [("A", 0..2), ("B", 2..4), ("C", 4..5)]);
        assert!(arrange(Vec::new(), key).1.is_empty());
    }
}
