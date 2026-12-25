//! What Kotlin calls; see Native.kt for the format of the answers.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Mutex, TryLockError};

use jni::objects::{JObject, JObjectArray, JString};
use jni::sys::{jboolean, jint, jstring};
use jni::JNIEnv;

use crate::group::{Dates, GroupBy};
use crate::list::{self, Kind, SortKey};
use crate::meter::{problem, Done, Failure, Meter, Result};
use crate::names::{name_of, plain};
use crate::{archive, clock, ops, trash};

static RUNNING: Mutex<()> = Mutex::new(());
static STOP: AtomicBool = AtomicBool::new(false);
static PROGRESS: AtomicU32 = AtomicU32::new(0);

fn answer(result: Result<String>) -> String {
    match result {
        Ok(text) => format!("ok/{text}"),
        Err(Failure::Stopped) => "stopped/".into(),
        Err(Failure::Problem(text)) => format!("error/{text}"),
    }
}

fn done(d: Done) -> String {
    let mut text = d.skipped.to_string();
    for path in &d.made {
        text.push('/');
        text += &name_of(path);
    }
    text
}

fn list(path: &str, hidden: bool, sort: i32, descending: bool, group: i32, first_day: i32) -> Result<String> {
    let entries = list::read(Path::new(path), hidden)
        .map_err(|e| problem(format!("Couldn't open this folder: {}.", plain(&e))))?;
    let sort = [SortKey::Name, SortKey::Modified, SortKey::Size, SortKey::Type].get(sort as usize).copied();
    let by = [GroupBy::None, GroupBy::Date, GroupBy::Type, GroupBy::Size, GroupBy::Name].get(group as usize).copied();
    let dates = Dates::at(clock::now(), first_day);
    let all = list::arrange(entries, sort.unwrap_or(SortKey::Name), descending, by.unwrap_or(GroupBy::None), &dates);
    Ok(lines(&all))
}

fn letter(kind: Kind) -> char {
    match kind {
        Kind::Dir => 'd',
        Kind::File => 'f',
        Kind::Link => 'l',
    }
}

fn lines(all: &[(String, list::Entry)]) -> String {
    let mut text = String::with_capacity(all.len() * 48);
    for (label, e) in all {
        text += &format!("{label}/{}/{}/{}/{}/", letter(e.kind), e.size, e.modified, e.name);
    }
    text
}

fn list_zip(zip: &str, inside: &str, hidden: bool, sort: i32, descending: bool) -> Result<String> {
    let mut entries = archive::list(Path::new(zip), inside)?;
    entries.retain(|e| hidden || !e.name.starts_with('.'));
    let sort = [SortKey::Name, SortKey::Modified, SortKey::Size, SortKey::Type].get(sort as usize).copied();
    list::sort(&mut entries, sort.unwrap_or(SortKey::Name), descending, false);
    Ok(lines(&entries.into_iter().map(|e| (String::new(), e)).collect::<Vec<_>>()))
}

fn list_trash(top: &str) -> Result<String> {
    let all = trash::read(Path::new(top)).map_err(|e| problem(format!("Couldn't open the trash: {}.", plain(&e))))?;
    let line = |t: trash::Trashed| {
        format!("{}/{}/{}/{}/{}/{}/", t.id, letter(t.kind), t.size, t.deleted, t.name, t.folder.replace('/', "\0"))
    };
    Ok(all.into_iter().map(line).collect())
}

fn run(action: i32, sources: &[PathBuf], target: &Path) -> Result<Done> {
    let _one = match RUNNING.try_lock() {
        Ok(guard) => guard,
        Err(TryLockError::Poisoned(broken)) => broken.into_inner(),
        Err(TryLockError::WouldBlock) => return Err(problem("Ledge is still busy with something else.")),
    };
    // A stop that came too late for the last action isn't meant for this one.
    STOP.store(false, Ordering::SeqCst);
    PROGRESS.store(0, Ordering::Relaxed);
    if sources.is_empty() {
        return Err(problem("Nothing is selected."));
    }
    let tell = |at| PROGRESS.store(at, Ordering::Relaxed);
    let mut meter = Meter::new(&STOP, &tell);
    match (action, sources) {
        (0, _) => ops::copy(sources, target, &mut meter),
        (1, _) => ops::move_to(sources, target, &mut meter),
        (2, _) => ops::delete(sources, &mut meter),
        (3, _) => archive::compress(sources, target, &mut meter),
        (4, [zip]) => archive::extract(zip, &mut meter),
        (5, [zip, inside @ ..]) if !inside.is_empty() => archive::extract_some(zip, inside, target, &mut meter),
        (6, _) => trash::trash(sources, target, &mut meter),
        (7, _) => trash::restore(sources, &mut meter),
        _ => Err(problem("Ledge doesn't know this action.")),
    }
}

fn broken() -> Failure {
    problem("Something went wrong inside Ledge.")
}

/// A crash in here must not take the app with it.
fn guarded(work: impl FnOnce() -> Result<String>) -> String {
    answer(catch_unwind(AssertUnwindSafe(work)).unwrap_or_else(|_| Err(broken())))
}

fn text(env: &mut JNIEnv, s: &JString) -> Result<String> {
    env.get_string(s).map(Into::into).map_err(|_| broken())
}

fn texts(env: &mut JNIEnv, all: &JObjectArray) -> Result<Vec<PathBuf>> {
    let mut out = Vec::new();
    for i in 0..env.get_array_length(all).map_err(|_| broken())? {
        let one = JString::from(env.get_object_array_element(all, i).map_err(|_| broken())?);
        out.push(text(env, &one)?.into());
        let _ = env.delete_local_ref(one); // there is room for only a few hundred
    }
    Ok(out)
}

fn give(env: &JNIEnv, text: String) -> jstring {
    // If this fails, Java has already been told why.
    env.new_string(text).map_or(std::ptr::null_mut(), |s| s.into_raw())
}

#[no_mangle]
extern "system" fn Java_ledge_core_Native_list(
    mut env: JNIEnv,
    _: JObject,
    path: JString,
    hidden: jboolean,
    sort: jint,
    descending: jboolean,
    group: jint,
    first_day: jint,
) -> jstring {
    let out = guarded(|| list(&text(&mut env, &path)?, hidden != 0, sort, descending != 0, group, first_day));
    give(&env, out)
}

#[no_mangle]
extern "system" fn Java_ledge_core_Native_listZip(
    mut env: JNIEnv,
    _: JObject,
    zip: JString,
    inside: JString,
    hidden: jboolean,
    sort: jint,
    descending: jboolean,
) -> jstring {
    let out = guarded(|| list_zip(&text(&mut env, &zip)?, &text(&mut env, &inside)?, hidden != 0, sort, descending != 0));
    give(&env, out)
}

#[no_mangle]
extern "system" fn Java_ledge_core_Native_listTrash(mut env: JNIEnv, _: JObject, top: JString) -> jstring {
    let out = guarded(|| list_trash(&text(&mut env, &top)?));
    give(&env, out)
}

#[no_mangle]
extern "system" fn Java_ledge_core_Native_run(
    mut env: JNIEnv,
    _: JObject,
    action: jint,
    sources: JObjectArray,
    target: JString,
) -> jstring {
    let out = guarded(|| {
        let (sources, target) = (texts(&mut env, &sources)?, text(&mut env, &target)?);
        run(action, &sources, Path::new(&target)).map(done)
    });
    give(&env, out)
}

#[no_mangle]
extern "system" fn Java_ledge_core_Native_rename(mut env: JNIEnv, _: JObject, path: JString, name: JString) -> jstring {
    let out = guarded(|| ops::rename(Path::new(&text(&mut env, &path)?), &text(&mut env, &name)?).map(done));
    give(&env, out)
}

#[no_mangle]
extern "system" fn Java_ledge_core_Native_newFolder(mut env: JNIEnv, _: JObject, folder: JString, name: JString) -> jstring {
    let out = guarded(|| ops::new_folder(Path::new(&text(&mut env, &folder)?), &text(&mut env, &name)?).map(done));
    give(&env, out)
}

#[no_mangle]
extern "system" fn Java_ledge_core_Native_progress(_: JNIEnv, _: JObject) -> jint {
    PROGRESS.load(Ordering::Relaxed) as jint
}

#[no_mangle]
extern "system" fn Java_ledge_core_Native_stop(_: JNIEnv, _: JObject) {
    STOP.store(true, Ordering::SeqCst);
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::*;
    use std::fs;

    #[test]
    fn lists() {
        let d = temp("bridge-list");
        let path = d.to_str().unwrap();
        assert_eq!(answer(list(path, true, 0, false, 0, 0)), "ok/");
        fs::create_dir(d.join("dir")).unwrap();
        fs::write(d.join("a b.txt"), "123").unwrap();
        let all = answer(list(path, false, 0, false, 2, 0));
        let f: Vec<_> = all.split('/').collect();
        assert_eq!((f.len(), f[0], f[11]), (12, "ok", ""));
        assert_eq!((f[1], f[2], f[3], f[5]), ("Folders", "d", "0", "dir"));
        assert_eq!((f[6], f[7], f[8], f[10]), ("TXT files", "f", "3", "a b.txt"));
        assert!((f[9].parse::<i64>().unwrap() - clock::now()).abs() < 100);
        // Odd numbers fall back to the plain order.
        assert!(answer(list(path, false, 99, false, -1, 77)).starts_with("ok//d/0/"));
        assert!(answer(list(d.join("no").to_str().unwrap(), false, 0, false, 0, 0)).starts_with("error/Couldn't open"));
    }

    /// All in one test, since run() is one at a time for the whole program.
    #[test]
    fn runs() {
        let d = temp("bridge-run");
        let go = |action, sources: &[PathBuf]| answer(run(action, sources, &d).map(done));
        let file = [d.join("a b.txt")];
        fs::write(&file[0], "123").unwrap();
        STOP.store(true, Ordering::SeqCst); // left over: must not matter
        assert_eq!(go(0, &file), "ok/0/a b (2).txt");
        assert_eq!(go(3, &file), "ok/0/a b.zip");
        assert_eq!(go(4, &[d.join("a b.zip")]), "ok/0/a b");
        assert_eq!(go(2, &file), "ok/0");
        assert_eq!(go(1, &[d.join("a b/a b.txt")]), "ok/0/a b.txt");
        // Into a ZIP, a look inside, one file out again.
        let zip = d.join("a b.zip");
        let path = zip.to_str().unwrap();
        let listed = answer(list_zip(path, "", false, 0, false));
        assert!(listed.starts_with("ok//f/3/") && listed.ends_with("/a b.txt/"), "{listed}");
        assert_eq!(go(5, &[zip.clone(), "a b.txt".into()]), "ok/0/a b (3).txt");
        assert!(go(5, &[zip.clone()]).starts_with("error/"));
        assert!(answer(list_zip(path, "no", false, 0, false)).starts_with("error/"));
        // Into the trash and back.
        let top = d.to_str().unwrap();
        assert_eq!(answer(list_trash(top)), "ok/");
        let gone = go(6, &[d.join("a b (3).txt")]);
        let id = gone.strip_prefix("ok/0/").unwrap();
        let all = answer(list_trash(top));
        let f: Vec<_> = all.split('/').collect();
        assert_eq!((f.len(), f[1], f[2], f[3], f[5], f[6]), (8, id, "f", "3", "a b (3).txt", top.replace('/', "\0").as_str()));
        assert_eq!(go(7, &[d.join(crate::names::TRASH).join(id)]), "ok/0/a b (3).txt");
        for (action, sources) in [(9, &file[..]), (0, &[]), (4, &[d.join("x"), d.join("y")])] {
            assert!(go(action, sources).starts_with("error/"));
        }
        let busy = RUNNING.lock().unwrap();
        assert!(go(2, &file).contains("busy") && file[0].exists());
        drop(busy);
        assert_eq!(answer(Err(Failure::Stopped)), "stopped/");
        assert_eq!(guarded(|| panic!("on purpose")), "error/Something went wrong inside Ledge.");
    }
}
