//! Compare view for a sync conflict whose two versions changed the same lines. Lines both agree
//! on are shown dimmed; for each clash the user clicks the version to keep, or keeps both.
//! Saving writes the note and deletes the conflict copy. Mirrors ResolveScreen.kt.
use crate::app::{Action, App};
use crate::conflicts::{self, Chunk, Pick};
use crate::theme::*;
use crate::widgets;
use egui::{pos2, vec2, Rect, Sense, Stroke, StrokeKind, Ui};

/// Bar at the top of the reader and editor when a conflict copy of the note needs a look.
pub fn bar(ui: &mut Ui, x: f32, w: f32, path: &std::path::Path) -> Option<Action> {
    let (r, _) = ui.allocate_exact_size(vec2(ui.available_width(), 52.0), Sense::hover());
    let rect = Rect::from_min_size(pos2(x, r.min.y + 4.0), vec2(w, 44.0));
    ui.painter().rect_filled(rect, 16, PILL);
    ui.painter().text(
        pos2(rect.min.x + 16.0, rect.center().y),
        egui::Align2::LEFT_CENTER,
        "Changed on another device too",
        sans(13.0),
        TEXT2,
    );
    let bw = widgets::pill_width(ui, "Review", false);
    let br = Rect::from_min_size(pos2(rect.max.x - 6.0 - bw, rect.min.y + 6.0), vec2(bw, 32.0));
    let click = ui.interact(rect, ui.id().with("conflict-bar"), Sense::click()).on_hover_cursor(egui::CursorIcon::PointingHand);
    let b = widgets::pillbtn(ui, br, "Review", None, true);
    (click.clicked() || b.clicked()).then(|| Action::ReviewConflict(path.to_path_buf()))
}

pub fn show(app: &mut App, ui: &mut Ui) {
    let Some(mut rv) = app.resolve.take() else { return };
    let rect = ui.max_rect();
    let mut act: Option<Action> = None;
    let other = format!("Other version · {}", conflicts::copy_label(&rv.copy));
    egui::ScrollArea::vertical().id_salt(("resolve", &rv.copy)).auto_shrink([false, false]).show(ui, |ui| {
        let avail = ui.available_width();
        let (left, w) = crate::reader::column(avail);
        let x0 = ui.max_rect().min.x + left;
        ui.add_space(8.0);
        let title = widgets::layout(ui, widgets::simple_job("Sync conflict", xbold(30.0), WHITE, w, 0));
        let (tr, _) = ui.allocate_exact_size(vec2(avail, title.size().y), Sense::hover());
        ui.painter().galley(pos2(x0, tr.min.y), title, WHITE);
        ui.add_space(8.0);
        let mut j = widgets::simple_job(
            "This note was changed on two devices in the same place. Everything else is merged already. Click the version to keep, or keep both.",
            sans(13.0),
            TEXT3,
            w,
            0,
        );
        j.sections[0].format.line_height = Some(19.0);
        let g = widgets::layout(ui, j);
        let (gr, _) = ui.allocate_exact_size(vec2(avail, g.size().y), Sense::hover());
        ui.painter().galley(pos2(x0, gr.min.y), g, TEXT3);
        ui.add_space(18.0);

        let n = rv.chunks.len();
        let mut k = 0;
        for (ci, c) in rv.chunks.clone().iter().enumerate() {
            match c {
                Chunk::Same(lines) => context(ui, x0, w, avail, lines, ci == 0, ci == n - 1),
                Chunk::Clash(a, t) => {
                    let idx = k;
                    k += 1;
                    let p = rv.picks.get(idx).copied().unwrap_or(Pick::Both);
                    if version(ui, x0, w, avail, ("mine", idx), "This note", a, matches!(p, Pick::Mine | Pick::Both)) {
                        rv.picks[idx] = Pick::Mine;
                    }
                    ui.add_space(8.0);
                    if version(ui, x0, w, avail, ("other", idx), &other, t, matches!(p, Pick::Other | Pick::Both)) {
                        rv.picks[idx] = Pick::Other;
                    }
                    ui.add_space(8.0);
                    let (cr, _) = ui.allocate_exact_size(vec2(avail, 32.0), Sense::hover());
                    let cw = widgets::pill_width(ui, "Keep both", false) - 8.0;
                    if widgets::pillbtn(ui, Rect::from_min_size(pos2(x0, cr.min.y), vec2(cw, 32.0)), "Keep both", None, p == Pick::Both).clicked() {
                        rv.picks[idx] = Pick::Both;
                    }
                    ui.add_space(14.0);
                }
            }
        }
        ui.add_space(16.0);
        let (br, _) = ui.allocate_exact_size(vec2(avail, 40.0), Sense::hover());
        let half = (w - 10.0) / 2.0;
        if widgets::pillbtn(ui, Rect::from_min_size(pos2(x0, br.min.y), vec2(half, 40.0)), "Cancel", None, false).clicked() {
            act = Some(Action::CloseConflict);
        }
        if widgets::pillbtn(ui, Rect::from_min_size(pos2(x0 + half + 10.0, br.min.y), vec2(half, 40.0)), "Save", None, true).clicked() {
            act = Some(Action::SaveConflict);
        }
        ui.add_space(80.0);
    });
    let _ = rect;
    app.resolve = Some(rv);
    if let Some(a) = act {
        app.actions.push(a);
    }
}

/// Lines both versions agree on, dimmed; long runs are cut down to the lines next to a clash.
fn context(ui: &mut Ui, x0: f32, w: f32, avail: f32, lines: &[String], first: bool, last: bool) {
    let keep = 2;
    let shown: Vec<Option<&str>> = if lines.len() <= keep * 2 + 1 {
        lines.iter().map(|l| Some(l.as_str())).collect()
    } else {
        let head = lines[..keep].iter().map(|l| Some(l.as_str()));
        let tail = lines[lines.len() - keep..].iter().map(|l| Some(l.as_str()));
        if first {
            std::iter::once(None).chain(tail).collect()
        } else if last {
            head.chain(std::iter::once(None)).collect()
        } else {
            head.chain(std::iter::once(None)).chain(tail).collect()
        }
    };
    for l in shown {
        let (s, col) = match l {
            Some(l) => (if l.is_empty() { " " } else { l }, MUTED),
            None => ("⋯", SYNTAX),
        };
        let mut j = widgets::simple_job(s, sans(13.0), col, w, 0);
        j.sections[0].format.line_height = Some(19.0);
        let g = widgets::layout(ui, j);
        let (r, _) = ui.allocate_exact_size(vec2(avail, g.size().y), Sense::hover());
        ui.painter().galley(pos2(x0, r.min.y), g, col);
    }
    ui.add_space(10.0);
}

/// One side of a clash as a card; returns true when clicked.
fn version(ui: &mut Ui, x0: f32, w: f32, avail: f32, id: (&str, usize), label: &str, lines: &[String], picked: bool) -> bool {
    let removed = lines.iter().all(|l| l.trim().is_empty());
    let body = if removed { "Removed these lines".to_string() } else { lines.join("\n") };
    let col = if picked { WHITE } else { TEXT3 };
    let mut j = widgets::simple_job(&body, if removed { italic(14.0) } else { sans(14.0) }, if removed { MUTED } else { col }, w - 32.0, 0);
    j.sections[0].format.line_height = Some(21.0);
    let g = widgets::layout(ui, j);
    let h = 14.0 + 16.0 + 6.0 + g.size().y + 14.0;
    let (r, _) = ui.allocate_exact_size(vec2(avail, h), Sense::hover());
    let card = Rect::from_min_size(pos2(x0, r.min.y), vec2(w, h));
    let resp = ui.interact(card, ui.id().with(("version", id.0, id.1)), Sense::click()).on_hover_cursor(egui::CursorIcon::PointingHand);
    let p = ui.painter();
    p.rect_filled(card, 16, if picked { PILL } else { BLACK });
    let stroke = if picked { Stroke::new(2.0, WHITE) } else { Stroke::new(1.0, if resp.hovered() { BORDER_HOVER } else { BORDER }) };
    p.rect_stroke(card, 16, stroke, StrokeKind::Inside);
    p.text(pos2(card.min.x + 16.0, card.min.y + 14.0), egui::Align2::LEFT_TOP, label, bold(11.0), if picked { WHITE } else { MUTED });
    p.galley(pos2(card.min.x + 16.0, card.min.y + 36.0), g, col);
    resp.clicked()
}
