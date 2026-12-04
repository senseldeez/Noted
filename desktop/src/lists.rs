//! Numbered lists, kept in order after every edit. Same rules as the Android app
//! (app/src/main/java/app/noted/ui/Lists.kt):
//!
//! - After any change (typing, Enter, paste, cut, block moves, commands) the text before and
//!   after are compared line by line. Every numbered list the change touched is counted again
//!   1, 2, 3… from its start, with nothing skipped or repeated. Lists the change did not touch
//!   are left exactly as they are.
//! - A list keeps the start it had before the edit: deleting or moving its first item never
//!   makes it start at 2. Only typing a different number on the first item changes the start.
//! - An item indented deeper than the item above is nested under it and counted on its own;
//!   blank lines don't end a list; a line of text that isn't indented under the item does, and
//!   so does a heading. `1.` and `1)` lists are separate lists. Code blocks are left alone.

use std::collections::{HashMap, VecDeque};

/// Visual width of leading whitespace, a tab counting 4.
fn indent_cols(l: &str) -> usize {
    l.chars().take_while(|c| *c == ' ' || *c == '\t').map(|c| if c == '\t' { 4 } else { 1 }).sum()
}

/// `(indent bytes, number, delimiter, end of the number in bytes)` for a numbered item line.
pub fn num_item(l: &str) -> Option<(usize, u64, char, usize)> {
    let w = l.len() - l.trim_start_matches([' ', '\t']).len();
    let rest = &l[w..];
    let d = rest.find(|c: char| !c.is_ascii_digit()).unwrap_or(rest.len());
    if d == 0 || d > 9 {
        return None;
    }
    let delim = rest[d..].chars().next()?;
    if delim != '.' && delim != ')' {
        return None;
    }
    if !rest[d + 1..].chars().next().map(|c| c == ' ' || c == '\t').unwrap_or(true) {
        return None;
    }
    Some((w, rest[..d].parse().ok()?, delim, w + d))
}

fn is_bullet(l: &str) -> bool {
    let t = l.trim_start_matches([' ', '\t']);
    let mut cs = t.chars();
    matches!(cs.next(), Some('-' | '*' | '+')) && matches!(cs.next(), None | Some(' ' | '\t'))
}

fn is_heading(l: &str) -> bool {
    let lead = l.len() - l.trim_start_matches(' ').len();
    if lead > 3 {
        return false;
    }
    let t = &l[lead..];
    let h = t.chars().take_while(|c| *c == '#').count();
    (1..=6).contains(&h) && matches!(t[h..].chars().next(), None | Some(' ' | '\t'))
}

/// One list at one nesting level: its item lines, top to bottom.
#[derive(Debug, Clone, PartialEq)]
pub struct Run {
    pub ordered: bool,
    pub delim: char,
    pub items: Vec<usize>,
}

/// Every list in `lines`, ordered by first item.
pub fn runs(lines: &[&str]) -> Vec<Run> {
    struct Level {
        indent: usize,
        run: usize,
    }
    let mut runs: Vec<Run> = Vec::new();
    let mut stack: Vec<Level> = Vec::new();
    let mut fence: Option<&str> = None;
    for (i, l) in lines.iter().enumerate() {
        let t = l.trim_start_matches([' ', '\t']);
        if let Some(f) = fence {
            if t.starts_with(f) {
                fence = None;
            }
            continue;
        }
        if t.trim().is_empty() {
            continue;
        }
        let ind = indent_cols(l);
        let num = num_item(l);
        if num.is_none() && !is_bullet(l) {
            // Text indented under an item belongs to it; anything else ends the lists it isn't inside.
            if is_heading(l) {
                stack.clear();
            } else {
                while stack.last().map(|s| ind <= s.indent).unwrap_or(false) {
                    stack.pop();
                }
            }
            if t.starts_with("```") {
                fence = Some("```");
            } else if t.starts_with("~~~") {
                fence = Some("~~~");
            }
            continue;
        }
        // Leave the levels this item isn't inside.
        while let Some(top) = stack.last() {
            if ind >= top.indent {
                break;
            }
            if stack.len() >= 2 && ind > stack[stack.len() - 2].indent {
                break; // a sibling, just less indented
            }
            stack.pop();
        }
        let ordered = num.is_some();
        let delim = num.map(|n| n.2).unwrap_or('-');
        if let Some(top) = stack.last() {
            if ind <= top.indent {
                let r = &mut runs[top.run];
                if r.ordered == ordered && r.delim == delim {
                    r.items.push(i);
                    continue;
                }
                stack.pop();
            }
        }
        runs.push(Run { ordered, delim, items: vec![i] });
        stack.push(Level { indent: ind, run: runs.len() - 1 });
    }
    runs
}

/// For each line of `new`, the line of `old` it is (same text), or None for a line that was
/// typed, edited or pasted. Unchanged lines around the edit match directly, the edited middle
/// by longest common subsequence, and a line that only moved matches the line it came from.
pub fn line_map(old: &[&str], new: &[&str]) -> Vec<Option<usize>> {
    let mut map = vec![None; new.len()];
    let mut p = 0;
    while p < old.len() && p < new.len() && old[p] == new[p] {
        map[p] = Some(p);
        p += 1;
    }
    let mut s = 0;
    while s < old.len() - p && s < new.len() - p && old[old.len() - 1 - s] == new[new.len() - 1 - s] {
        map[new.len() - 1 - s] = Some(old.len() - 1 - s);
        s += 1;
    }
    let (oa, ob, na, nb) = (p, old.len() - s, p, new.len() - s);
    let mut used = vec![false; old.len()];
    for u in used.iter_mut().take(oa) {
        *u = true;
    }
    for u in used.iter_mut().skip(ob) {
        *u = true;
    }
    let (n, m) = (ob - oa, nb - na);
    if n > 0 && m > 0 && n * m <= 250_000 {
        // dp[i][j]: LCS length of old[oa+i..ob] and new[na+j..nb].
        let w = m + 1;
        let mut dp = vec![0u32; (n + 1) * w];
        for i in (0..n).rev() {
            for j in (0..m).rev() {
                dp[i * w + j] = if old[oa + i] == new[na + j] { dp[(i + 1) * w + j + 1] + 1 } else { dp[(i + 1) * w + j].max(dp[i * w + j + 1]) };
            }
        }
        let (mut i, mut j) = (0, 0);
        while i < n && j < m {
            if old[oa + i] == new[na + j] {
                map[na + j] = Some(oa + i);
                used[oa + i] = true;
                i += 1;
                j += 1;
            } else if dp[(i + 1) * w + j] >= dp[i * w + j + 1] {
                i += 1;
            } else {
                j += 1;
            }
        }
    }
    // Lines that moved: same text, nowhere matched yet.
    if n > 0 && m > 0 {
        let mut free: HashMap<&str, VecDeque<usize>> = HashMap::new();
        for o in oa..ob {
            if !used[o] {
                free.entry(old[o]).or_default().push_back(o);
            }
        }
        for k in na..nb {
            if map[k].is_none() {
                if let Some(o) = free.get_mut(new[k]).and_then(|q| q.pop_front()) {
                    map[k] = Some(o);
                }
            }
        }
    }
    map
}

/// For lines of `new` that `map` left unmatched: the old line they are an edited version of.
/// Between two matched lines, when as many lines were removed as were added, they pair up in
/// order (typing in a line, indenting it, changing its number).
pub fn edited_pairs(old: &[&str], new: &[&str], map: &[Option<usize>]) -> Vec<Option<usize>> {
    let mut pair = vec![None; new.len()];
    let (mut po, mut pn): (isize, isize) = (-1, -1);
    for k in 0..=new.len() {
        let o = if k < new.len() {
            match map[k] {
                Some(o) => o as isize,
                None => continue,
            }
        } else {
            old.len() as isize
        };
        let k = k as isize;
        if o > po && k - pn - 1 > 0 && k - pn == o - po {
            for d in 1..(k - pn) {
                pair[(pn + d) as usize] = Some((po + d) as usize);
            }
        }
        pn = k;
        po = o;
    }
    pair
}

/// `new` (the text right after an edit of `old`) with the numbered lists the edit touched counted again.
pub fn renumber_edit(old: &[&str], new: &[&str]) -> Vec<String> {
    let mut out: Vec<String> = new.iter().map(|s| s.to_string()).collect();
    if old == new {
        return out;
    }
    let new_runs: Vec<Run> = runs(new).into_iter().filter(|r| r.ordered).collect();
    if new_runs.is_empty() {
        return out;
    }
    let old_runs: Vec<Run> = runs(old).into_iter().filter(|r| r.ordered).collect();
    let exact = line_map(old, new);
    let pair = edited_pairs(old, new, &exact);
    // The old line new line k was, same or edited.
    let was = |k: usize| exact[k].or(pair[k]);
    let mut old_run_of = vec![None; old.len()];
    let mut old_item_idx = vec![usize::MAX; old.len()];
    for (r, run) in old_runs.iter().enumerate() {
        for (k, &i) in run.items.iter().enumerate() {
            old_run_of[i] = Some(r);
            old_item_idx[i] = k;
        }
    }
    let old_start: Vec<u64> = old_runs.iter().map(|r| num_item(old[r.items[0]]).map(|n| n.1).unwrap_or(1)).collect();
    let mut new_of = vec![None; old.len()];
    for k in 0..new.len() {
        if let Some(o) = was(k) {
            new_of[o] = Some(k);
        }
    }
    let mut new_run_of = vec![None; new.len()];
    for (r, run) in new_runs.iter().enumerate() {
        for &i in &run.items {
            new_run_of[i] = Some(r);
        }
    }
    let number = |l: &str| num_item(l).map(|n| n.1);
    let same_level = |k: usize| match was(k) {
        Some(o) => old_run_of[o].is_some() && indent_cols(old[o]) == indent_cols(new[k]),
        None => false,
    };

    for (r, run) in new_runs.iter().enumerate() {
        // Untouched: the same items as one old list, in the same order, with the same numbers.
        let olds: Vec<Option<usize>> = run.items.iter().map(|&k| was(k)).collect();
        if let Some(Some(orun)) = olds[0].map(|o| old_run_of[o]) {
            let same_items = olds.len() == old_runs[orun].items.len() && olds.iter().zip(&old_runs[orun].items).all(|(a, b)| *a == Some(*b));
            if same_items && run.items.iter().all(|&k| number(new[k]) == was(k).and_then(|o| number(old[o]))) {
                continue;
            }
        }
        let f = run.items[0];
        let start = if same_level(f) && old_item_idx[was(f).unwrap()] == 0 {
            // Still the list's first item: its number is the start (and typing a new one changes it).
            number(new[f]).unwrap_or(1)
        } else if let Some(&from) = run.items.iter().find(|&&k| same_level(k)) {
            let o = old_run_of[was(from).unwrap()].unwrap();
            // Items of that old list that are now in an earlier list (it was split) still count.
            let before = old_runs[o].items.iter().filter(|&&oi| new_of[oi].and_then(|k| new_run_of[k]).map(|nr| nr < r).unwrap_or(false)).count();
            old_start[o] + before as u64
        } else if was(f).is_some() {
            1 // an item indented or outdented into a list of its own
        } else {
            number(new[f]).unwrap_or(1) // a brand-new list: start where it was written
        };
        for (k, &i) in run.items.iter().enumerate() {
            if let Some((w, _, _, end)) = num_item(new[i]) {
                out[i] = format!("{}{}{}", &new[i][..w], start + k as u64, &new[i][end..]);
            }
        }
    }
    out
}

/// Where char offset `c` of `old` lands in `new`, the same lines with some list numbers changed.
fn offset(old: &[&str], new: &[String], c: usize) -> usize {
    let (mut s, mut ns) = (0, 0);
    for (i, l) in old.iter().enumerate() {
        let (ol, nl) = (l.chars().count(), new[i].chars().count());
        if c <= s + ol || i == old.len() - 1 {
            let col = c.saturating_sub(s);
            let w = ol - l.trim_start().chars().count();
            let nc = if col <= w { col } else { ((col as isize + nl as isize - ol as isize).max(w as isize) as usize).min(nl) };
            return ns + nc;
        }
        s += ol + 1;
        ns += nl + 1;
    }
    c
}

/// `after` (an edit of `before`) with the touched numbered lists counted again, and the char
/// offsets `sel` moved to stay on the same characters.
pub fn renumber_after_edit(before: &str, after: &str, sel: (usize, usize)) -> (String, (usize, usize)) {
    if before == after {
        return (after.to_string(), sel);
    }
    let lines: Vec<&str> = after.split('\n').collect();
    let old: Vec<&str> = before.split('\n').collect();
    let out = renumber_edit(&old, &lines);
    if lines.iter().zip(&out).all(|(a, b)| *a == b.as_str()) {
        return (after.to_string(), sel);
    }
    (out.join("\n"), (offset(&lines, &out, sel.0), offset(&lines, &out, sel.1)))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn edit(old: &str, new: &str) -> String {
        let o: Vec<&str> = old.split('\n').collect();
        let n: Vec<&str> = new.split('\n').collect();
        renumber_edit(&o, &n).join("\n")
    }

    #[test]
    fn insert_anywhere() {
        assert_eq!(edit("1. a\n2. b\n3. c", "1. a\n2. x\n2. b\n3. c"), "1. a\n2. x\n3. b\n4. c");
        assert_eq!(edit("1. a\n2. b\n3. c", "1. a\n2. b\n3. c\n4. x"), "1. a\n2. b\n3. c\n4. x");
        assert_eq!(edit("1. a\n2. b", "1. x\n1. a\n2. b"), "1. x\n2. a\n3. b");
        assert_eq!(edit("1. a\n2. b", "2. b\n1. a\n2. b"), "1. b\n2. a\n3. b");
        assert_eq!(edit("1. a\n2. b", "1. a\n1. x\n2. y\n2. b"), "1. a\n2. x\n3. y\n4. b");
    }

    #[test]
    fn delete_anywhere() {
        assert_eq!(edit("1. a\n2. b\n3. c", "2. b\n3. c"), "1. b\n2. c");
        assert_eq!(edit("1. a\n2. b\n3. c", "1. a\n3. c"), "1. a\n2. c");
        assert_eq!(edit("Intro\n1. a\n2. b", "Intro\n2. b"), "Intro\n1. b");
        assert_eq!(edit("5. a\n6. b\n7. c", "6. b\n7. c"), "5. b\n6. c");
    }

    #[test]
    fn move_items() {
        assert_eq!(edit("1. a\n2. b\n3. c", "3. c\n1. a\n2. b"), "1. c\n2. a\n3. b");
        assert_eq!(edit("1. a\n2. b\n3. c", "2. b\n3. c\n1. a"), "1. b\n2. c\n3. a");
        let nine: Vec<String> = (1..=9).map(|i| format!("{i}. i{i}")).collect();
        let mut moved = nine[1..].to_vec();
        moved.push(nine[0].clone());
        let want: Vec<String> = (1..=8).map(|i| format!("{i}. i{}", i + 1)).chain(["9. i1".to_string()]).collect();
        assert_eq!(edit(&nine.join("\n"), &moved.join("\n")), want.join("\n"));
    }

    #[test]
    fn start_is_what_you_type() {
        assert_eq!(edit("1. a\n2. b", "4. a\n2. b"), "4. a\n5. b");
        assert_eq!(edit("1. a\n2. b", "10. a\n2. b"), "10. a\n11. b");
        assert_eq!(edit("Text", "Text\n2024. was a year"), "Text\n2024. was a year");
    }

    #[test]
    fn untouched_lists_stay() {
        assert_eq!(edit("1. a\n1. b\n\ntext\n\n1. x\n2. y", "1. a\n1. b\n\ntext!\n\n1. x\n2. y"), "1. a\n1. b\n\ntext!\n\n1. x\n2. y");
        assert_eq!(edit("3. a\n7. b", "3. a\n7. b!"), "3. a\n7. b!");
    }

    #[test]
    fn nesting() {
        assert_eq!(edit("1. a\n2. b\n3. c", "1. a\n   2. b\n3. c"), "1. a\n   1. b\n2. c");
        assert_eq!(edit("1. a\n   1. x\n   2. y\n2. b", "1. a\n   1. x\n2. y\n2. b"), "1. a\n   1. x\n2. y\n3. b");
        assert_eq!(edit("1. a\n   - k\n2. b", "1. a\n   - k\n1. n\n2. b"), "1. a\n   - k\n2. n\n3. b");
        assert_eq!(edit("1. a\n\t1. x\n2. b", "1. a\n\t1. x\n\t1. y\n2. b"), "1. a\n\t1. x\n\t2. y\n2. b");
        assert_eq!(edit("1. a\n  1. x\n2. b", "1. a\n  1. x\n  1. y\n2. b"), "1. a\n  1. x\n  2. y\n2. b");
        assert_eq!(edit("1. a\n   1. x\n2. b\n   1. y", "1. a\n   1. x\n2. b\n   1. y\n   1. z"), "1. a\n   1. x\n2. b\n   1. y\n   2. z");
    }

    #[test]
    fn join_and_split() {
        assert_eq!(edit("1. a\n2. b\ntext\n1. c\n2. d", "1. a\n2. b\n1. c\n2. d"), "1. a\n2. b\n3. c\n4. d");
        assert_eq!(edit("1. a\n2. b\n3. c", "1. a\ntext\n2. b\n3. c"), "1. a\ntext\n2. b\n3. c");
        assert_eq!(edit("1. a\n\n2. b", "1. a\n\n2. b\n1. c"), "1. a\n\n2. b\n3. c");
        assert_eq!(edit("1. a\n# H\n1. b", "1. a\n# H\n1. b\n1. c"), "1. a\n# H\n1. b\n2. c");
    }

    #[test]
    fn left_alone() {
        assert_eq!(edit("```\n1. a\n```", "```\n1. a\n1. b\n```"), "```\n1. a\n1. b\n```");
        assert_eq!(edit("1) a\n1. c", "1) a\n1) b\n1. c"), "1) a\n2) b\n1. c");
        assert_eq!(edit("- a", "- a\n- b"), "- a\n- b");
    }

    #[test]
    fn cursor_follows() {
        let (t, s) = renumber_after_edit("1. a\n2. b", "1. a\n2. x\n2. b", (9, 9));
        assert_eq!(t, "1. a\n2. x\n3. b");
        assert_eq!(s, (9, 9));
        let nine: Vec<String> = (1..=9).map(|i| format!("{i}. i")).collect();
        let (t, s) = renumber_after_edit(&nine.join("\n"), &format!("{}\n1. new", nine.join("\n")), (47, 47));
        assert_eq!(t.split('\n').last(), Some("10. new"));
        assert_eq!(s, (48, 48));
    }

    /// Random documents and random edits: lists come out counted 1 by 1, only numbers change,
    /// and a later edit elsewhere leaves them alone. Same as the Android test.
    #[test]
    fn random_edits() {
        let pool = ["1. a", "2. b", "3. c", "   1. x", "   2. y", "- d", "text", "", "# H", "1) p", "\t1. t", "```", "9. z", "  1. q", "10. w"];
        let mut seed: u64 = 7;
        let mut rnd = |n: usize| {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            ((seed >> 33) as usize) % n.max(1)
        };
        let strip = |l: &str| {
            let w = l.len() - l.trim_start().len();
            let d = l[w..].chars().take_while(|c| c.is_ascii_digit()).count();
            if d > 0 { format!("{}#{}", &l[..w], &l[w + d..]) } else { l.to_string() }
        };
        for _ in 0..4000 {
            let len = 1 + rnd(11);
            let raw: Vec<String> = (0..len).map(|_| pool[rnd(pool.len())].to_string()).collect();
            // Start from a document whose lists are in order.
            let mut old = raw.clone();
            {
                let r: Vec<&str> = raw.iter().map(|s| s.as_str()).collect();
                for run in runs(&r).into_iter().filter(|r| r.ordered) {
                    let mut n = num_item(r[run.items[0]]).unwrap().1;
                    for i in run.items {
                        let (w, _, _, end) = num_item(r[i]).unwrap();
                        old[i] = format!("{}{}{}", &r[i][..w], n, &r[i][end..]);
                        n += 1;
                    }
                }
            }
            let mut new = old.clone();
            for _ in 0..1 + rnd(2) {
                match rnd(5) {
                    0 => {
                        let at = rnd(new.len() + 1);
                        new.insert(at, pool[rnd(pool.len())].to_string())
                    }
                    1 if new.len() > 1 => {
                        let at = rnd(new.len());
                        new.remove(at);
                    }
                    2 if new.len() > 1 => {
                        let l = new.remove(rnd(new.len()));
                        let at = rnd(new.len() + 1);
                        new.insert(at, l);
                    }
                    3 => {
                        let i = rnd(new.len());
                        new[i] = format!("   {}", new[i]);
                    }
                    _ => {
                        let i = rnd(new.len());
                        new[i].push('!');
                    }
                }
            }
            let o: Vec<&str> = old.iter().map(|s| s.as_str()).collect();
            let n: Vec<&str> = new.iter().map(|s| s.as_str()).collect();
            let out = renumber_edit(&o, &n);
            assert_eq!(out.len(), n.len());
            for i in 0..n.len() {
                assert_eq!(strip(n[i]), strip(&out[i]), "only numbers change");
            }
            let ov: Vec<&str> = out.iter().map(|s| s.as_str()).collect();
            for run in runs(&ov).into_iter().filter(|r| r.ordered) {
                if run.items.iter().any(|&i| ov[i] != n[i]) {
                    for w in run.items.windows(2) {
                        assert_eq!(num_item(ov[w[0]]).unwrap().1 + 1, num_item(ov[w[1]]).unwrap().1, "{o:?} -> {n:?} -> {ov:?}");
                    }
                }
            }
            let mut later = ov.clone();
            later.push("after");
            assert_eq!(renumber_edit(&ov, &later), later.iter().map(|s| s.to_string()).collect::<Vec<_>>(), "stable");
        }
    }
}
