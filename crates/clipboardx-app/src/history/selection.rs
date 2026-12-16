//! Mouse text selection and JSON click-to-copy for the read-only preview panes.
//!
//! The panes keep drawing their text with `StyledText`. Each pane hands this module the text
//! layouts it drew (one per row) plus where each row sits in the pane's source text; a `canvas`
//! laid over the pane then maps mouse positions to source byte offsets and forwards them to the
//! panel as [`PaneEvent`]s. The selection itself lives in the panel and comes back on the next
//! render as a background highlight merged into each row's runs.

use std::ops::Range;
use std::rc::Rc;

use clipboardx_core::text_select::{floor_char_boundary, line_range_at, word_range_at};
use clipboardx_model::ClipItemId;
use gpui_kit::{
    AnyElement, App, Bounds, CursorStyle, DispatchPhase, HighlightStyle, Hitbox, HitboxBehavior,
    IntoElement, MouseButton, MouseDownEvent, MouseMoveEvent, MouseUpEvent, Pixels, Point,
    ScrollHandle, Styled, TextLayout, Window, canvas, point, px,
};

/// A preview area whose text can be selected.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum PaneKind {
    /// OCR text under an image preview.
    Ocr,
    /// Code and JSON (with or without folds).
    Code,
    /// Plain and rich text.
    Plain,
    /// The full URL line of a URL clip.
    Url,
}

/// Mouse movement below this many logical pixels between press and release is a click.
pub const CLICK_SLOP_PX: f32 = 4.0;

/// How a drag extends the selection, set by the click count that started it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DragGranularity {
    Char,
    Word,
    Line,
}

/// A live drag: where it started and the unit it grows by.
#[derive(Clone, Debug, PartialEq)]
pub struct DragState {
    pub origin: Point<Pixels>,
    pub granularity: DragGranularity,
    /// The word or line the drag started on (for word / line drags).
    pub base: Range<usize>,
    /// The press landed exactly on text (not beside it), so a click may copy a JSON token.
    pub press_exact: bool,
    pub press_offset: usize,
    pub moved: bool,
}

/// One left-button press inside a pane.
#[derive(Clone, Copy, Debug)]
pub struct Press {
    /// Source offset nearest to the pointer.
    pub offset: usize,
    pub click_count: usize,
    pub origin: Point<Pixels>,
    /// The pointer was over the text itself, not beside it.
    pub exact: bool,
}

/// Selection in one pane of one clip, as byte offsets into that pane's source text.
#[derive(Clone, Debug, PartialEq)]
pub struct PaneSelection {
    pub item_id: ClipItemId,
    pub pane: PaneKind,
    pub anchor: usize,
    pub head: usize,
    pub drag: Option<DragState>,
}

impl PaneSelection {
    pub fn range(&self) -> Range<usize> {
        self.anchor.min(self.head)..self.anchor.max(self.head)
    }

    pub fn is_empty(&self) -> bool {
        self.anchor == self.head
    }

    /// Starts a selection at a press with `click_count` clicks (1 = caret, 2 = word, 3+ = line);
    /// `extend_from` keeps the anchor of an existing selection for shift+click.
    pub fn press(
        item_id: ClipItemId,
        pane: PaneKind,
        source: &str,
        press: Press,
        extend_from: Option<&PaneSelection>,
    ) -> Self {
        let Press {
            offset,
            click_count,
            origin,
            exact: press_exact,
        } = press;
        let offset = floor_char_boundary(source, offset);
        let (granularity, base) = match click_count {
            0 | 1 => (DragGranularity::Char, offset..offset),
            2 => (DragGranularity::Word, word_range_at(source, offset)),
            _ => (DragGranularity::Line, line_range_at(source, offset)),
        };
        let (anchor, head) = match extend_from {
            Some(prev) if granularity == DragGranularity::Char => (prev.anchor, offset),
            _ => (base.start, base.end),
        };
        Self {
            item_id,
            pane,
            anchor,
            head,
            drag: Some(DragState {
                origin,
                granularity,
                base,
                press_exact: press_exact && click_count <= 1 && extend_from.is_none(),
                press_offset: offset,
                moved: false,
            }),
        }
    }

    /// Moves the head of a live drag to `offset`; returns whether the selection changed.
    pub fn drag_to(&mut self, source: &str, offset: usize, position: Point<Pixels>) -> bool {
        let Some(drag) = self.drag.as_mut() else {
            return false;
        };
        if !drag.moved {
            let dx = f32::from(position.x - drag.origin.x);
            let dy = f32::from(position.y - drag.origin.y);
            if dx * dx + dy * dy >= CLICK_SLOP_PX * CLICK_SLOP_PX {
                drag.moved = true;
            }
        }
        let offset = floor_char_boundary(source, offset);
        let unit = |off: usize| match drag.granularity {
            DragGranularity::Char => off..off,
            DragGranularity::Word => word_range_at(source, off),
            DragGranularity::Line => line_range_at(source, off),
        };
        let (anchor, head) = if drag.granularity == DragGranularity::Char {
            (self.anchor, offset)
        } else if offset < drag.base.start {
            (drag.base.end, unit(offset).start)
        } else {
            (drag.base.start, unit(offset).end.max(drag.base.end))
        };
        let changed = anchor != self.anchor || head != self.head;
        self.anchor = anchor;
        self.head = head;
        changed
    }
}

/// One drawn row of a pane: its layout and where it sits in the pane's source text.
#[derive(Clone)]
pub struct SelectRow {
    pub layout: TextLayout,
    pub src_start: usize,
    /// Byte length of the text the row draws.
    pub display_len: usize,
    /// Source offset a hit at or past the row's end maps to: the row's own end, or the end of
    /// the block a folded JSON row hides.
    pub src_end: usize,
}

impl SelectRow {
    /// A row that draws `len` bytes of the source starting at `start`.
    pub fn plain(layout: TextLayout, start: usize, len: usize) -> Self {
        Self {
            layout,
            src_start: start,
            display_len: len,
            src_end: start + len,
        }
    }
}

/// A clickable JSON token drawn in row `row`, as a byte range of that row's text.
#[derive(Clone, Debug)]
pub struct TokenTarget {
    pub row: usize,
    pub range: Range<usize>,
}

/// What the overlay reports to the panel.
#[derive(Clone, Debug)]
pub enum PaneEvent {
    Down {
        pane: PaneKind,
        offset: usize,
        exact: bool,
        click_count: usize,
        shift: bool,
        position: Point<Pixels>,
    },
    Drag {
        pane: PaneKind,
        offset: usize,
        position: Point<Pixels>,
        /// Viewport to auto-scroll while the pointer is held beyond it (scrolling panes only).
        viewport: Option<Bounds<Pixels>>,
    },
    Up {
        pane: PaneKind,
    },
    /// The source offset exactly under the pointer, if any (for token hover).
    Hover {
        pane: PaneKind,
        offset: Option<usize>,
    },
    ContextMenu {
        pane: PaneKind,
        position: Point<Pixels>,
    },
}

pub type PaneEventSink = Rc<dyn Fn(PaneEvent, &mut Window, &mut App)>;

/// Maps a window position to a source offset: the row under (or nearest to) `position`, then the
/// glyph boundary nearest to it. `exact` is true only when the pointer is over the row's text.
fn hit(rows: &[SelectRow], position: Point<Pixels>) -> Option<(usize, bool)> {
    let last = rows.last()?;
    let row = rows
        .iter()
        .find(|r| position.y < r.layout.bounds().bottom())
        .unwrap_or(last);
    let (idx, exact) = match row.layout.index_for_position(position) {
        Ok(i) => (i, true),
        Err(i) => (i, false),
    };
    let exact = exact && row.layout.bounds().contains(&position) && idx < row.display_len;
    let src = if idx >= row.display_len {
        row.src_end
    } else {
        row.src_start + idx
    };
    Some((src, exact))
}

/// Bounds of a token drawn on one visual line, or `None` when it wraps.
fn token_bounds(row: &SelectRow, range: &Range<usize>) -> Option<Bounds<Pixels>> {
    let start = row.layout.position_for_index(range.start)?;
    let end = row.layout.position_for_index(range.end)?;
    if f32::from(start.y - end.y).abs() > 0.5 || end.x <= start.x {
        return None;
    }
    let line_h = row.layout.line_height();
    Some(Bounds::from_corners(start, point(end.x, end.y + line_h)))
}

/// Mouse layers of one pane: `under` goes first in the viewport's wrapper, `over` last.
///
/// `under` is painted before the content, so its listeners run after the content's (fold
/// chevrons and the fold summary keep their clicks) and before every ancestor's. It touches the
/// row layouts only when an event arrives, after the frame is fully laid out. `over` is prepainted
/// after the rows, so it can read their bounds to put I-beam and pointer cursors on the text and
/// on clickable JSON tokens.
pub struct SelectionLayers {
    pub under: AnyElement,
    pub over: AnyElement,
}

pub fn selection_layers(
    pane: PaneKind,
    rows: Vec<SelectRow>,
    tokens: Vec<TokenTarget>,
    scrollable: bool,
    sink: PaneEventSink,
) -> SelectionLayers {
    let rows = Rc::new(rows);
    let rows_for_cursor = Rc::clone(&rows);
    let under = canvas(
        move |bounds, window, _cx| window.insert_hitbox(bounds, HitboxBehavior::Normal),
        move |bounds, pane_hitbox, window, _cx| {
            let down_rows = Rc::clone(&rows);
            let down_sink = Rc::clone(&sink);
            let down_hitbox = pane_hitbox.clone();
            window.on_mouse_event(move |ev: &MouseDownEvent, phase, window, cx| {
                if phase != DispatchPhase::Bubble || !down_hitbox.is_hovered(window) {
                    return;
                }
                match ev.button {
                    MouseButton::Left => {
                        let Some((offset, exact)) = hit(&down_rows, ev.position) else {
                            return;
                        };
                        // The press selects text: keep it from dragging the window, and from
                        // reaching the list or card handlers behind the pane.
                        crate::icons::shield_blind_drag();
                        cx.stop_propagation();
                        down_sink(
                            PaneEvent::Down {
                                pane,
                                offset,
                                exact,
                                click_count: ev.click_count,
                                shift: ev.modifiers.shift,
                                position: ev.position,
                            },
                            window,
                            cx,
                        );
                    }
                    MouseButton::Right => {
                        cx.stop_propagation();
                        down_sink(
                            PaneEvent::ContextMenu {
                                pane,
                                position: ev.position,
                            },
                            window,
                            cx,
                        );
                    }
                    _ => {}
                }
            });

            let move_rows = Rc::clone(&rows);
            let move_sink = Rc::clone(&sink);
            window.on_mouse_event(move |ev: &MouseMoveEvent, phase, window, cx| {
                if phase != DispatchPhase::Bubble {
                    return;
                }
                if ev.pressed_button == Some(MouseButton::Left) {
                    if let Some((offset, _)) = hit(&move_rows, ev.position) {
                        move_sink(
                            PaneEvent::Drag {
                                pane,
                                offset,
                                position: ev.position,
                                viewport: scrollable.then_some(bounds),
                            },
                            window,
                            cx,
                        );
                    }
                } else {
                    let offset = pane_hitbox
                        .is_hovered(window)
                        .then(|| hit(&move_rows, ev.position))
                        .flatten()
                        .and_then(|(off, exact)| exact.then_some(off));
                    move_sink(PaneEvent::Hover { pane, offset }, window, cx);
                }
            });

            let up_sink = Rc::clone(&sink);
            window.on_mouse_event(move |ev: &MouseUpEvent, phase, window, cx| {
                if phase == DispatchPhase::Bubble && ev.button == MouseButton::Left {
                    up_sink(PaneEvent::Up { pane }, window, cx);
                }
            });
        },
    )
    .absolute()
    .top_0()
    .left_0()
    .size_full()
    .into_any_element();

    let over = canvas(
        move |bounds, window, _cx| {
            let rows = rows_for_cursor
                .iter()
                .map(|r| {
                    let clipped = r.layout.bounds().intersect(&bounds);
                    window.insert_hitbox(clipped, HitboxBehavior::Normal)
                })
                .collect::<Vec<_>>();
            let tokens = tokens
                .iter()
                .filter_map(|t| {
                    let row = rows_for_cursor.get(t.row)?;
                    let b = token_bounds(row, &t.range)?.intersect(&bounds);
                    Some(window.insert_hitbox(b, HitboxBehavior::Normal))
                })
                .collect::<Vec<_>>();
            (rows, tokens)
        },
        move |_bounds, (rows, tokens): (Vec<Hitbox>, Vec<Hitbox>), window, _cx| {
            for hb in &rows {
                window.set_cursor_style(CursorStyle::IBeam, hb);
            }
            for hb in &tokens {
                window.set_cursor_style(CursorStyle::PointingHand, hb);
            }
        },
    )
    .absolute()
    .top_0()
    .left_0()
    .size_full()
    .into_any_element();

    SelectionLayers { under, over }
}

/// Scrolls the viewport a step toward the pointer while a drag is held above or below it.
pub fn auto_scroll(handle: &ScrollHandle, viewport: Bounds<Pixels>, position: Point<Pixels>) {
    let step = if position.y < viewport.top() {
        (viewport.top() - position.y).min(px(24.0))
    } else if position.y > viewport.bottom() {
        -(position.y - viewport.bottom()).min(px(24.0))
    } else {
        return;
    };
    let max = handle.max_offset();
    let mut offset = handle.offset();
    offset.y = (offset.y + step).min(px(0.0)).max(-max.y);
    handle.set_offset(offset);
}

/// Part of `range` (source offsets) that falls on a row drawing `len` bytes from `start`, in the
/// row's own byte offsets.
pub fn row_slice(range: &Range<usize>, start: usize, len: usize) -> Option<Range<usize>> {
    let s = range.start.max(start);
    let e = range.end.min(start + len);
    (s < e).then(|| s - start..e - start)
}

/// Lays `style` over `range` of a sorted, non-overlapping highlight list, splitting runs at its
/// edges and merging styles where they meet (the overlay's set fields win).
pub fn overlay_highlight(
    base: Vec<(Range<usize>, HighlightStyle)>,
    range: Range<usize>,
    style: HighlightStyle,
) -> Vec<(Range<usize>, HighlightStyle)> {
    if range.start >= range.end {
        return base;
    }
    let mut out = Vec::with_capacity(base.len() + 3);
    let mut cursor = range.start;
    for (r, s) in base {
        if r.end <= range.start || r.start >= range.end {
            if r.start >= range.end && cursor < range.end {
                out.push((cursor..range.end, style));
                cursor = range.end;
            }
            out.push((r, s));
            continue;
        }
        if r.start < range.start {
            out.push((r.start..range.start, s));
        }
        let inner_start = r.start.max(range.start);
        if cursor < inner_start {
            out.push((cursor..inner_start, style));
        }
        let inner_end = r.end.min(range.end);
        out.push((inner_start..inner_end, s.highlight(style)));
        cursor = inner_end;
        if r.end > range.end {
            if cursor < range.end {
                out.push((cursor..range.end, style));
            }
            cursor = range.end;
            out.push((range.end..r.end, s));
        }
    }
    if cursor < range.end {
        out.push((cursor..range.end, style));
    }
    out
}

/// Snaps a highlight list to char boundaries of `text` and drops empty runs.
pub fn snap_highlights(
    text: &str,
    highlights: Vec<(Range<usize>, HighlightStyle)>,
) -> Vec<(Range<usize>, HighlightStyle)> {
    highlights
        .into_iter()
        .filter_map(|(r, s)| {
            let a = floor_char_boundary(text, r.start);
            let b = floor_char_boundary(text, r.end);
            (a < b).then_some((a..b, s))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use gpui_kit::Hsla;

    fn style(alpha: f32) -> HighlightStyle {
        HighlightStyle {
            background_color: Some(Hsla {
                h: 0.0,
                s: 0.0,
                l: 0.0,
                a: alpha,
            }),
            ..Default::default()
        }
    }

    fn color(l: f32) -> HighlightStyle {
        HighlightStyle {
            color: Some(Hsla {
                h: 0.0,
                s: 0.0,
                l,
                a: 1.0,
            }),
            ..Default::default()
        }
    }

    fn ranges(v: &[(Range<usize>, HighlightStyle)]) -> Vec<Range<usize>> {
        v.iter().map(|(r, _)| r.clone()).collect()
    }

    #[test]
    fn overlay_splits_runs_and_fills_gaps() {
        let base = vec![(2..5, color(0.2)), (8..10, color(0.4))];
        let out = overlay_highlight(base, 3..9, style(0.5));
        assert_eq!(ranges(&out), vec![2..3, 3..5, 5..8, 8..9, 9..10]);
        assert_eq!(out[1].1.color, color(0.2).color);
        assert_eq!(out[1].1.background_color, style(0.5).background_color);
        assert_eq!(out[2].1.color, None);
        assert_eq!(out[4].1.background_color, None);
    }

    #[test]
    fn overlay_on_empty_and_outside_base() {
        assert_eq!(
            ranges(&overlay_highlight(Vec::new(), 1..4, style(0.5))),
            vec![1..4]
        );
        let out = overlay_highlight(vec![(10..12, color(0.1))], 1..4, style(0.5));
        assert_eq!(ranges(&out), vec![1..4, 10..12]);
        let out = overlay_highlight(vec![(0..2, color(0.1))], 5..6, style(0.5));
        assert_eq!(ranges(&out), vec![0..2, 5..6]);
        let out = overlay_highlight(vec![(0..2, color(0.1))], 3..3, style(0.5));
        assert_eq!(ranges(&out), vec![0..2]);
    }

    #[test]
    fn overlay_inside_one_run() {
        let out = overlay_highlight(vec![(0..10, color(0.1))], 3..6, style(0.5));
        assert_eq!(ranges(&out), vec![0..3, 3..6, 6..10]);
    }

    #[test]
    fn row_slice_clips_to_row() {
        assert_eq!(row_slice(&(5..20), 10, 4), Some(0..4));
        assert_eq!(row_slice(&(12..13), 10, 4), Some(2..3));
        assert_eq!(row_slice(&(0..10), 10, 4), None);
    }

    #[test]
    fn snap_drops_mid_char_runs() {
        let text = "中文";
        let out = snap_highlights(text, vec![(1..2, style(0.1)), (0..4, style(0.1))]);
        assert_eq!(ranges(&out), vec![0..3]);
    }

    fn pr(offset: usize, click_count: usize, exact: bool) -> Press {
        Press {
            offset,
            click_count,
            origin: point(px(0.0), px(0.0)),
            exact,
        }
    }

    #[test]
    fn press_and_drag_by_word_and_line() {
        let id = ClipItemId(1);
        let src = "alpha beta\ngamma 中文";
        let mut sel = PaneSelection::press(id, PaneKind::Plain, src, pr(7, 2, true), None);
        assert_eq!(&src[sel.range()], "beta");
        assert!(sel.drag.as_ref().is_some_and(|d| !d.press_exact));
        sel.drag_to(src, 1, point(px(10.0), px(0.0)));
        assert_eq!(&src[sel.range()], "alpha beta");
        sel.drag_to(src, src.len() - 1, point(px(10.0), px(20.0)));
        assert_eq!(&src[sel.range()], "beta\ngamma 中文");

        let line = PaneSelection::press(id, PaneKind::Plain, src, pr(13, 3, false), None);
        assert_eq!(&src[line.range()], "gamma 中文");

        let mut caret = PaneSelection::press(id, PaneKind::Plain, src, pr(2, 1, true), None);
        assert!(caret.is_empty());
        caret.drag_to(src, 3, point(px(2.0), px(1.0)));
        assert!(caret.drag.as_ref().is_some_and(|d| !d.moved));
        caret.drag_to(src, 8, point(px(30.0), px(0.0)));
        assert!(caret.drag.as_ref().is_some_and(|d| d.moved));
        assert_eq!(&src[caret.range()], "pha be");

        let mut ended = caret.clone();
        ended.drag = None;
        let ext = PaneSelection::press(id, PaneKind::Plain, src, pr(10, 1, true), Some(&ended));
        assert_eq!(&src[ext.range()], "pha beta");
        assert!(ext.drag.as_ref().is_some_and(|d| !d.press_exact));
    }
}
