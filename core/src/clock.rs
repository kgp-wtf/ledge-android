//! The user's own time zone, through the C library.

#[cfg(unix)]
use libc::mktime;
use libc::{time_t, tm};

// Windows is only for tests.
#[cfg(windows)]
extern "C" {
    #[link_name = "_mktime64"]
    fn mktime(t: *mut tm) -> time_t;
}

fn blank() -> tm {
    unsafe { std::mem::zeroed() }
}

/// Seconds since 1970 as local date and time.
pub fn local(seconds: i64) -> tm {
    // Older phones count time in 32 bits, which end in 2038.
    let t = time_t::try_from(seconds).unwrap_or(if seconds < 0 { time_t::MIN } else { time_t::MAX });
    let mut out = blank();
    #[cfg(unix)]
    unsafe {
        libc::localtime_r(&t, &mut out);
    }
    #[cfg(windows)]
    unsafe {
        libc::localtime_s(&mut out, &t);
    }
    out
}

/// Local date and time as seconds since 1970. Months count from 1; days may
/// be 0 or less, which means the month before.
pub fn seconds(year: i32, month: i32, day: i32, h: i32, m: i32, s: i32) -> Option<i64> {
    let mut t = blank();
    (t.tm_year, t.tm_mon, t.tm_mday) = (year - 1900, month - 1, day);
    (t.tm_hour, t.tm_min, t.tm_sec) = (h, m, s);
    t.tm_isdst = -1; // find out
    let at = unsafe { mktime(&mut t) };
    (at != -1).then_some(at as i64)
}

pub fn now() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs() as i64)
}
