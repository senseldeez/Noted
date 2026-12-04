//! Sync conflicts. A sync app that finds a note changed on two devices keeps one version under
//! the note's name and the other as a copy named like `Note (conflict 2026-12-03-20-07-21).md`.
//! Noted merges such copies back into the note line by line and deletes them. Only when both
//! versions changed the same lines is the user asked, in the compare view.
//! Mirrors the Android app's data/Conflicts.kt.
use crate::store;
use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

/// A piece of a merge: lines both versions agree on, or a clash between them.
#[derive(Clone, Debug, PartialEq)]
pub enum Chunk {
    Same(Vec<String>),
    Clash(Vec<String>, Vec<String>),
}

/// What to keep from a clash.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Pick {
    Mine,
    Other,
    Both,
}

/// The note open in the editor. Its copies wait until editing ends, so autosave can't race a merge.
pub static EDITING: Mutex<Option<PathBuf>> = Mutex::new(None);

fn is_note_name(n: &str) -> bool {
    store::is_note(n)
}

/// Byte range of a Syncthing tag: `.sync-conflict-20261203-200721-ABCDEFG`.
fn syncthing_tag(name: &str) -> Option<(usize, usize)> {
    let lower = name.to_lowercase();
    let at = lower.find(".sync-conflict-")?;
    let b = name.as_bytes();
    let mut i = at + ".sync-conflict-".len();
    let digits = |i: &mut usize, n: usize| -> bool {
        for _ in 0..n {
            if *i >= b.len() || !b[*i].is_ascii_digit() {
                return false;
            }
            *i += 1;
        }
        true
    };
    if !digits(&mut i, 8) || i >= b.len() || b[i] != b'-' {
        return None;
    }
    i += 1;
    if !digits(&mut i, 6) {
        return None;
    }
    if i < b.len() && b[i] == b'-' && i + 1 < b.len() && b[i + 1].is_ascii_alphanumeric() {
        i += 1;
        while i < b.len() && b[i].is_ascii_alphanumeric() {
            i += 1;
        }
    }
    Some((at, i))
}

/// Byte range of the last `(… conflict …)` or `[… conflict …]`, with the spaces before it.
fn bracket_tag(name: &str) -> Option<(usize, usize)> {
    let b = name.as_bytes();
    let mut found = None;
    for (i, &c) in b.iter().enumerate() {
        if c != b'(' && c != b'[' {
            continue;
        }
        let Some(len) = b[i + 1..].iter().position(|&x| matches!(x, b'(' | b'[' | b')' | b']')) else { continue };
        let close = i + 1 + len;
        if !matches!(b[close], b')' | b']') {
            continue;
        }
        if name[i + 1..close].to_lowercase().contains("conflict") {
            let mut start = i;
            while start > 0 && b[start - 1].is_ascii_whitespace() {
                start -= 1;
            }
            found = Some((start, close + 1));
        }
    }
    found
}

/// The note a conflict copy belongs to, e.g. `Note.md` for `Note (conflict 2026-12-03-20-07-21).md`.
pub fn original_name(name: &str) -> Option<String> {
    if name.starts_with('.') {
        return None;
    }
    let (a, b) = syncthing_tag(name).or_else(|| bracket_tag(name))?;
    let out = format!("{}{}", &name[..a], &name[b..]).trim().to_string();
    (is_note_name(&out) && out != name).then_some(out)
}

/// Is this file a conflict copy of a note that's in the same folder?
pub fn is_copy(p: &Path) -> bool {
    let n = store::file_name(p);
    match (original_name(&n), p.parent()) {
        (Some(o), Some(d)) => d.join(o).is_file(),
        _ => false,
    }
}

/// The conflict copies in `dir`, by the name of the note they belong to, oldest first.
pub fn copies_in(dir: &Path) -> HashMap<String, Vec<PathBuf>> {
    let mut out: HashMap<String, Vec<PathBuf>> = HashMap::new();
    if let Ok(rd) = fs::read_dir(dir) {
        for e in rd.flatten() {
            if !e.file_type().map(|t| t.is_file()).unwrap_or(false) {
                continue;
            }
            let n = e.file_name().to_string_lossy().to_string();
            if let Some(o) = original_name(&n) {
                out.entry(o).or_default().push(e.path());
            }
        }
    }
    for v in out.values_mut() {
        v.sort();
    }
    out
}

pub fn copies_of(note: &Path) -> Vec<PathBuf> {
    note.parent().and_then(|d| copies_in(d).remove(&store::file_name(note))).unwrap_or_default()
}

/// "2026-12-03 20:07" out of a copy's name, for labels; the name itself when there's no date.
pub fn copy_label(copy: &Path) -> String {
    let n = store::file_name(copy);
    let digits: Vec<(usize, char)> = n.char_indices().collect();
    // Find "YYYY?MM?DD?HH?MM" where ? is an optional separator.
    for s in 0..digits.len() {
        let mut ds = String::new();
        let mut i = s;
        let mut seps = 0;
        while i < digits.len() && ds.len() < 12 {
            let c = digits[i].1;
            if c.is_ascii_digit() {
                ds.push(c);
            } else if "-_:. T".contains(c) && !ds.is_empty() && seps < 5 {
                seps += 1;
            } else {
                break;
            }
            i += 1;
        }
        if ds.len() == 12 && digits[s].1.is_ascii_digit() {
            return format!("{}-{}-{} {}:{}", &ds[0..4], &ds[4..6], &ds[6..8], &ds[8..10], &ds[10..12]);
        }
    }
    store::strip_ext(&n)
}

/* ---------- merging ---------- */

pub fn lines(s: &str) -> Vec<String> {
    s.split('\n').map(|l| l.to_string()).collect()
}

/// Matching line pairs of a longest common subsequence. Very large middles stay unmatched.
pub fn lcs(a: &[String], b: &[String]) -> Vec<(usize, usize)> {
    let mut p = 0;
    while p < a.len() && p < b.len() && a[p] == b[p] {
        p += 1;
    }
    let mut s = 0;
    while s < a.len() - p && s < b.len() - p && a[a.len() - 1 - s] == b[b.len() - 1 - s] {
        s += 1;
    }
    let mut out: Vec<(usize, usize)> = (0..p).map(|i| (i, i)).collect();
    let n = a.len() - p - s;
    let m = b.len() - p - s;
    if n > 0 && m > 0 && (n as u64) * (m as u64) <= 4_000_000 {
        let w = m + 1;
        let mut dp = vec![0u32; (n + 1) * w];
        for i in (0..n).rev() {
            for j in (0..m).rev() {
                dp[i * w + j] = if a[p + i] == b[p + j] {
                    dp[(i + 1) * w + j + 1] + 1
                } else {
                    dp[(i + 1) * w + j].max(dp[i * w + j + 1])
                };
            }
        }
        let (mut i, mut j) = (0, 0);
        while i < n && j < m {
            if a[p + i] == b[p + j] {
                out.push((p + i, p + j));
                i += 1;
                j += 1;
            } else if dp[(i + 1) * w + j] >= dp[i * w + j + 1] {
                i += 1;
            } else {
                j += 1;
            }
        }
    }
    for k in 0..s {
        out.push((a.len() - s + k, b.len() - s + k));
    }
    out
}

/// Three-way merge of two versions of a note, line by line. `base` is a version both grew
/// from; without one, every line either version has is kept and only lines that the two
/// changed differently clash.
pub fn merge(base: Option<&[String]>, ours: &[String], theirs: &[String]) -> Vec<Chunk> {
    let own;
    let b: &[String] = match base {
        Some(b) => b,
        None => {
            own = lcs(ours, theirs).into_iter().map(|(i, _)| ours[i].clone()).collect::<Vec<_>>();
            &own
        }
    };
    let mut ma = vec![usize::MAX; b.len()];
    let mut mb = vec![usize::MAX; b.len()];
    for (i, j) in lcs(b, ours) {
        ma[i] = j
    }
    for (i, j) in lcs(b, theirs) {
        mb[i] = j
    }
    let mut out: Vec<Chunk> = vec![];
    fn same(out: &mut Vec<Chunk>, l: &[String]) {
        if l.is_empty() {
            return;
        }
        if let Some(Chunk::Same(prev)) = out.last_mut() {
            prev.extend_from_slice(l);
        } else {
            out.push(Chunk::Same(l.to_vec()));
        }
    }
    fn region(out: &mut Vec<Chunk>, r0: &[String], a: &[String], t: &[String]) {
        if a == t {
            same(out, a)
        } else if a == r0 {
            same(out, t)
        } else if t == r0 {
            same(out, a)
        } else {
            out.push(Chunk::Clash(a.to_vec(), t.to_vec()))
        }
    }
    let (mut pi, mut pa, mut pb) = (0, 0, 0);
    for i in 0..b.len() {
        if ma[i] == usize::MAX || mb[i] == usize::MAX {
            continue;
        }
        region(&mut out, &b[pi..i], &ours[pa..ma[i]], &theirs[pb..mb[i]]);
        same(&mut out, &b[i..i + 1]);
        pi = i + 1;
        pa = ma[i] + 1;
        pb = mb[i] + 1;
    }
    region(&mut out, &b[pi..], &ours[pa..], &theirs[pb..]);
    out
}

pub fn is_clean(chunks: &[Chunk]) -> bool {
    !chunks.iter().any(|c| matches!(c, Chunk::Clash(..)))
}

/// The merged text, with `pick` saying what to keep from each clash, in order.
pub fn text(chunks: &[Chunk], pick: impl Fn(usize) -> Pick) -> String {
    let mut out: Vec<&str> = vec![];
    let mut k = 0;
    for c in chunks {
        match c {
            Chunk::Same(l) => out.extend(l.iter().map(|s| s.as_str())),
            Chunk::Clash(a, t) => {
                match pick(k) {
                    Pick::Mine => out.extend(a.iter().map(|s| s.as_str())),
                    Pick::Other => out.extend(t.iter().map(|s| s.as_str())),
                    Pick::Both => {
                        out.extend(a.iter().map(|s| s.as_str()));
                        out.extend(t.iter().map(|s| s.as_str()));
                    }
                }
                k += 1;
            }
        }
    }
    out.join("\n")
}

/* ---------- on disk ---------- */

/// Merge every conflict copy in `dir` that merges cleanly and delete it (a backup stays in
/// the app's own storage). Returns the names of notes that still have copies, and the names
/// of notes that had a copy merged in.
pub fn resolve_in(dir: &Path) -> (HashSet<String>, Vec<String>) {
    merge_meta_copies(dir);
    let mut left = HashSet::new();
    let mut merged = vec![];
    let editing = EDITING.lock().ok().and_then(|g| g.clone());
    let now = std::time::SystemTime::now();
    for (name, copies) in copies_in(dir) {
        let note = dir.join(&name);
        for copy in copies {
            // Leave files the sync app may still be writing.
            let fresh = fs::metadata(&copy)
                .and_then(|m| m.modified())
                .ok()
                .and_then(|t| now.duration_since(t).ok())
                .map(|d| d.as_secs_f64() < 3.0)
                .unwrap_or(false);
            if fresh || editing.as_deref() == Some(note.as_path()) {
                left.insert(name.clone());
                continue;
            }
            if !note.exists() {
                if fs::rename(&copy, &note).is_ok() {
                    merged.push(store::strip_ext(&name))
                } else {
                    left.insert(name.clone());
                }
                continue;
            }
            if try_auto_merge(&note, &copy) {
                merged.push(store::strip_ext(&name))
            } else {
                left.insert(name.clone());
            }
        }
    }
    (left, merged)
}

fn try_auto_merge(note: &Path, copy: &Path) -> bool {
    let (Ok(ours), Ok(theirs)) = (fs::read_to_string(note), fs::read_to_string(copy)) else { return false };
    if ours == theirs {
        discard(copy);
        return true;
    }
    let base = base_for(note, &ours, &theirs).map(|b| lines(&b));
    let chunks = merge(base.as_deref(), &lines(&ours), &lines(&theirs));
    if !is_clean(&chunks) {
        return false;
    }
    let out = text(&chunks, |_| Pick::Both);
    if out != ours {
        if fs::write(note, &out).is_err() {
            return false;
        }
        wrote(note, &out);
    }
    discard(copy);
    true
}

/// The compare view: the note's text, the copy's, and how they merge.
pub struct Review {
    pub note: PathBuf,
    pub copy: PathBuf,
    pub ours: String,
    pub chunks: Vec<Chunk>,
    pub picks: Vec<Pick>,
}

pub fn review(note: &Path) -> Option<Review> {
    let copy = copies_of(note).into_iter().next()?;
    let ours = fs::read_to_string(note).ok()?;
    let theirs = fs::read_to_string(&copy).ok()?;
    let base = base_for(note, &ours, &theirs).map(|b| lines(&b));
    let chunks = merge(base.as_deref(), &lines(&ours), &lines(&theirs));
    let n = chunks.iter().filter(|c| matches!(c, Chunk::Clash(..))).count();
    Some(Review { note: note.to_path_buf(), copy, ours, chunks, picks: vec![Pick::Both; n] })
}

/// Save the user's merge into the note and remove the copy. False when the note changed on
/// disk since the compare view opened (nothing is written then).
pub fn apply(r: &Review) -> bool {
    if fs::read_to_string(&r.note).ok().as_deref() != Some(r.ours.as_str()) {
        return false;
    }
    let out = text(&r.chunks, |k| r.picks.get(k).copied().unwrap_or(Pick::Both));
    if fs::write(&r.note, &out).is_err() {
        return false;
    }
    wrote(&r.note, &out);
    discard(&r.copy);
    true
}

fn app_dir() -> Option<PathBuf> {
    directories::ProjectDirs::from("app", "noted", "Noted").map(|d| d.data_dir().to_path_buf())
}

/// Keep a copy in the app's own storage (the last 50), then delete it from the notes folder.
fn discard(copy: &Path) {
    if let Some(d) = app_dir().map(|d| d.join("resolved")) {
        let _ = fs::create_dir_all(&d);
        let stamp = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis())
            .unwrap_or(0);
        let _ = fs::copy(copy, d.join(format!("{stamp} {}", store::file_name(copy))));
        if let Ok(rd) = fs::read_dir(&d) {
            let mut all: Vec<PathBuf> = rd.flatten().map(|e| e.path()).collect();
            all.sort();
            all.reverse();
            for old in all.into_iter().skip(50) {
                let _ = fs::remove_file(old);
            }
        }
    }
    let _ = fs::remove_file(copy);
}

/// `.noted (conflict …).json`: fold its pins and order into the folder's own and delete it.
fn merge_meta_copies(dir: &Path) {
    let Ok(rd) = fs::read_dir(dir) else { return };
    let metas: Vec<PathBuf> = rd
        .flatten()
        .map(|e| e.path())
        .filter(|p| {
            let n = store::file_name(p);
            p.is_file()
                && n.starts_with(".noted")
                && n.ends_with(".json")
                && n != store::META
                && (syncthing_tag(&n).is_some() || bracket_tag(&n).is_some())
        })
        .collect();
    if metas.is_empty() {
        return;
    }
    let mut meta = store::read_meta(dir);
    for f in &metas {
        if let Some(m) = fs::read_to_string(f).ok().and_then(|s| serde_json::from_str::<store::Meta>(&s).ok()) {
            for x in m.pinned {
                if !meta.pinned.contains(&x) {
                    meta.pinned.push(x)
                }
            }
            for x in m.order {
                if !meta.order.contains(&x) {
                    meta.order.push(x)
                }
            }
        }
    }
    store::write_meta(dir, &meta);
    for f in metas {
        let _ = fs::remove_file(f);
    }
}

/* ---------- what Noted remembers about each note ---------- */
// In its own storage, never in the synced folder: the last text it wrote, and the last few
// versions a sync app brought in. Those are versions both devices had, so the newest one that
// differs from both sides of a conflict is the base of the merge.

#[derive(serde::Serialize, serde::Deserialize, Default)]
struct Rec {
    #[serde(default)]
    wrote: String,
    #[serde(default)]
    seen: Vec<String>,
}

static LOCK: Mutex<()> = Mutex::new(());

fn key(s: &str) -> String {
    // FNV-1a, 64 bit, twice with different seeds: enough to tell texts and paths apart.
    let h = |seed: u64| {
        let mut x = seed;
        for b in s.bytes() {
            x ^= b as u64;
            x = x.wrapping_mul(0x100000001b3);
        }
        x
    };
    format!("{:016x}{:016x}", h(0xcbf29ce484222325), h(0x84222325cbf29ce4))
}

fn rec_file(note: &Path) -> Option<PathBuf> {
    app_dir().map(|d| d.join("seen").join(format!("{}.json", key(&note.to_string_lossy()))))
}

fn load(note: &Path) -> Rec {
    rec_file(note)
        .and_then(|f| fs::read_to_string(f).ok())
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

fn save(note: &Path, r: &Rec) {
    let Some(f) = rec_file(note) else { return };
    let _ = fs::create_dir_all(f.parent().unwrap());
    let _ = fs::write(f, serde_json::to_string(r).unwrap_or_default());
}

/// Noted wrote `text` to `note`.
pub fn wrote(note: &Path, text: &str) {
    let _g = LOCK.lock();
    let mut r = load(note);
    r.wrote = key(text);
    save(note, &r);
}

/// Noted read `text` from `note`; remember it if Noted didn't write it itself.
pub fn saw(note: &Path, text: &str) {
    if text.len() > 200_000 {
        return;
    }
    let _g = LOCK.lock();
    let mut r = load(note);
    if key(text) == r.wrote || r.seen.last().map(|s| s.as_str()) == Some(text) {
        return;
    }
    r.seen.retain(|s| s != text);
    r.seen.push(text.to_string());
    while r.seen.len() > 4 {
        r.seen.remove(0);
    }
    save(note, &r);
}

fn base_for(note: &Path, ours: &str, theirs: &str) -> Option<String> {
    let _g = LOCK.lock();
    load(note).seen.into_iter().rev().find(|s| s != ours && s != theirs)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ls(s: &str) -> Vec<String> {
        lines(s)
    }

    #[test]
    fn names() {
        assert_eq!(original_name("Geschenke (conflict 2026-11-29-22-29-38).md").as_deref(), Some("Geschenke.md"));
        assert_eq!(original_name("To do (2) (Conflict 2026-12-03).md").as_deref(), Some("To do (2).md"));
        assert_eq!(original_name("Note.md (conflict 2026-12-03-20-07-21)").as_deref(), Some("Note.md"));
        assert_eq!(original_name("Note (Daniel's conflicted copy 2026-12-03).md").as_deref(), Some("Note.md"));
        assert_eq!(original_name("Note.sync-conflict-20261203-200721-ABCDEFG.md").as_deref(), Some("Note.md"));
        assert_eq!(original_name("Geschenke.md"), None);
        assert_eq!(original_name("Conflict resolution.md"), None);
        assert_eq!(original_name("Notes (2026).md"), None);
        assert_eq!(original_name(".noted (conflict 2026-12-03).json"), None);
    }

    #[test]
    fn label() {
        assert_eq!(copy_label(Path::new("Geschenke (conflict 2026-12-03-20-07-21).md")), "2026-12-03 20:07");
        assert_eq!(copy_label(Path::new("Note (conflict).md")), "Note (conflict)");
    }

    #[test]
    fn two_way_keeps_additions() {
        let a = ls("# Gifts\n- Leo: lego\n- Mum: scarf\n- Dad: book");
        let b = ls("# Gifts\n- Mum: scarf\n- Dad: book\n- Anna: tea");
        let c = merge(None, &a, &b);
        assert!(is_clean(&c));
        assert_eq!(text(&c, |_| Pick::Both), "# Gifts\n- Leo: lego\n- Mum: scarf\n- Dad: book\n- Anna: tea");
    }

    #[test]
    fn two_way_clash() {
        let c = merge(None, &ls("a\nb mine\nc"), &ls("a\nb theirs\nc"));
        assert!(!is_clean(&c));
        assert_eq!(text(&c, |_| Pick::Mine), "a\nb mine\nc");
        assert_eq!(text(&c, |_| Pick::Other), "a\nb theirs\nc");
        assert_eq!(text(&c, |_| Pick::Both), "a\nb mine\nb theirs\nc");
    }

    #[test]
    fn three_way() {
        let base = ls("a\nb\nc\nd\ne");
        let c = merge(Some(&base), &ls("a\nB!\nc\nd\ne"), &ls("a\nb\nc\nd\ne\nf"));
        assert!(is_clean(&c));
        assert_eq!(text(&c, |_| Pick::Both), "a\nB!\nc\nd\ne\nf");
        let c2 = merge(Some(&base), &ls("a\nc\nd\ne"), &ls("a\nb\nc\nd\nE!"));
        assert_eq!(text(&c2, |_| Pick::Both), "a\nc\nd\nE!");
        let c3 = merge(Some(&ls("a\nb\nc")), &ls("a\nmine\nc"), &ls("a\ntheirs\nc"));
        assert_eq!(
            c3,
            vec![
                Chunk::Same(ls("a")),
                Chunk::Clash(ls("mine"), ls("theirs")),
                Chunk::Same(ls("c"))
            ]
        );
    }

    #[test]
    fn resolves_on_disk() {
        let dir = std::env::temp_dir().join(format!("noted-conflicts-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        let old = std::time::SystemTime::now() - std::time::Duration::from_secs(60);
        let put = |name: &str, text: &str| {
            let p = dir.join(name);
            fs::write(&p, text).unwrap();
            fs::File::options().write(true).open(&p).unwrap().set_modified(old).unwrap();
        };
        put("Geschenke.md", "# Geschenke\n- Mum: scarf\n- Dad: book\n");
        put("Geschenke (conflict 2026-11-29-22-29-38).md", "# Geschenke\n- Leo: lego\n- Mum: scarf\n- Dad: book\n");
        put("Geschenke (conflict 2026-12-03-20-07-21).md", "# Geschenke\n- Mum: scarf\n- Dad: book\n- Anna: tea\n");
        put("Plan.md", "a\nmine\nc");
        put("Plan (conflict 2026-12-03-20-07-21).md", "a\ntheirs\nc");
        let (left, merged) = resolve_in(&dir);
        assert_eq!(merged.len(), 2);
        assert!(left.contains("Plan.md") && left.len() == 1);
        assert_eq!(
            fs::read_to_string(dir.join("Geschenke.md")).unwrap(),
            "# Geschenke\n- Leo: lego\n- Mum: scarf\n- Dad: book\n- Anna: tea\n"
        );
        assert!(copies_of(&dir.join("Geschenke.md")).is_empty());
        let mut r = review(&dir.join("Plan.md")).unwrap();
        r.picks[0] = Pick::Other;
        assert!(apply(&r));
        assert_eq!(fs::read_to_string(dir.join("Plan.md")).unwrap(), "a\ntheirs\nc");
        assert!(copies_of(&dir.join("Plan.md")).is_empty());
        let scanned = store::scan(&dir);
        assert_eq!(scanned.children.len(), 2);
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn trailing_newline() {
        let c = merge(None, &ls("a\n"), &ls("a\nb\n"));
        assert_eq!(text(&c, |_| Pick::Both), "a\nb\n");
    }
}
