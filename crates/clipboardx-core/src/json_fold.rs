//! Fold ranges for pretty-printed JSON previews.
//!
//! The map is built once from the formatted text with a single bracket scan that skips string
//! contents (including escaped quotes), so folding never re-parses on render. Any unbalanced,
//! mismatched, or unterminated input yields an empty map: the preview simply shows no chevrons.

use std::collections::BTreeSet;
use std::ops::Range;

/// Bracket pair a region spans.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FoldKind {
    /// `{ ... }`; `children` counts keys.
    Object,
    /// `[ ... ]`; `children` counts items.
    Array,
}

/// One foldable block spanning more than one line (0-based, inclusive line indices).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct FoldRegion {
    pub start_line: usize,
    pub end_line: usize,
    pub kind: FoldKind,
    /// Direct children: keys of an object or items of an array.
    pub children: usize,
    /// Nesting depth of the opening bracket (0 for the outermost block).
    pub depth: usize,
    /// Byte offset of the closing bracket within the text.
    pub close_byte: usize,
}

/// Every foldable region of one text, sorted by `start_line`, at most one per line.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct FoldMap {
    regions: Vec<FoldRegion>,
}

struct OpenFrame {
    kind: FoldKind,
    line: usize,
    commas: usize,
    has_item: bool,
}

impl FoldMap {
    /// Scans `text` once; returns an empty map for invalid or partial JSON.
    pub fn build(text: &str) -> Self {
        let bytes = text.as_bytes();
        let mut stack: Vec<OpenFrame> = Vec::new();
        let mut regions = Vec::new();
        let mut line = 0usize;
        let mut in_string = false;
        let mut escaped = false;

        for (pos, &b) in bytes.iter().enumerate() {
            if in_string {
                if escaped {
                    escaped = false;
                } else if b == b'\\' {
                    escaped = true;
                } else if b == b'"' {
                    in_string = false;
                } else if b == b'\n' {
                    // JSON strings cannot contain raw newlines: treat as malformed.
                    return Self::default();
                }
                continue;
            }
            match b {
                b'\n' => line += 1,
                b' ' | b'\t' | b'\r' => {}
                b'"' => {
                    in_string = true;
                    mark_item(&mut stack);
                }
                b'{' | b'[' => {
                    mark_item(&mut stack);
                    stack.push(OpenFrame {
                        kind: if b == b'{' {
                            FoldKind::Object
                        } else {
                            FoldKind::Array
                        },
                        line,
                        commas: 0,
                        has_item: false,
                    });
                }
                b'}' | b']' => {
                    let Some(frame) = stack.pop() else {
                        return Self::default();
                    };
                    let expected = if b == b'}' {
                        FoldKind::Object
                    } else {
                        FoldKind::Array
                    };
                    if frame.kind != expected {
                        return Self::default();
                    }
                    if line > frame.line {
                        regions.push(FoldRegion {
                            start_line: frame.line,
                            end_line: line,
                            kind: frame.kind,
                            children: if frame.has_item { frame.commas + 1 } else { 0 },
                            depth: stack.len(),
                            close_byte: pos,
                        });
                    }
                }
                b',' => match stack.last_mut() {
                    Some(top) => top.commas += 1,
                    None => return Self::default(),
                },
                b':' => {}
                _ => mark_item(&mut stack),
            }
        }
        if in_string || !stack.is_empty() {
            return Self::default();
        }

        // Keep the outermost block when several open on one line.
        regions.sort_by(|a, b| {
            a.start_line
                .cmp(&b.start_line)
                .then(b.end_line.cmp(&a.end_line))
        });
        regions.dedup_by_key(|r| r.start_line);
        Self { regions }
    }

    pub fn regions(&self) -> &[FoldRegion] {
        &self.regions
    }

    pub fn is_empty(&self) -> bool {
        self.regions.is_empty()
    }

    /// Index of the region opening on `line`, if any.
    pub fn region_at(&self, line: usize) -> Option<usize> {
        self.regions
            .binary_search_by_key(&line, |r| r.start_line)
            .ok()
    }

    /// Indices of every region nested inside region `idx` (contiguous, since regions are sorted).
    pub fn descendants(&self, idx: usize) -> Range<usize> {
        let Some(region) = self.regions.get(idx) else {
            return idx..idx;
        };
        let end = self.regions[idx + 1..]
            .iter()
            .position(|r| r.start_line > region.end_line)
            .map_or(self.regions.len(), |off| idx + 1 + off);
        idx + 1..end
    }
}

fn mark_item(stack: &mut [OpenFrame]) {
    if let Some(top) = stack.last_mut() {
        top.has_item = true;
    }
}

/// One rendered row: its original line index, and the region collapsed onto it when folded.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct VisibleLine {
    pub line: usize,
    pub folded: Option<usize>,
}

/// Maps `total_lines` original lines to the rows shown, skipping lines hidden by folded regions.
/// `folded` holds the start lines of collapsed regions; entries inside a collapsed parent are kept
/// but have no effect until the parent opens, so nested fold state survives.
pub fn visible_lines(
    total_lines: usize,
    map: &FoldMap,
    folded: &BTreeSet<usize>,
) -> Vec<VisibleLine> {
    let mut out = Vec::with_capacity(total_lines.min(4096));
    let mut line = 0;
    while line < total_lines {
        if folded.contains(&line)
            && let Some(idx) = map.region_at(line)
        {
            out.push(VisibleLine {
                line,
                folded: Some(idx),
            });
            line = map.regions[idx].end_line + 1;
            continue;
        }
        out.push(VisibleLine { line, folded: None });
        line += 1;
    }
    out
}

/// Fold actions from the preview chevrons and header controls.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FoldCommand {
    /// Flip the region opening on `line`; `recursive` (Alt+click) gives every nested region the
    /// same new state.
    Toggle {
        line: usize,
        recursive: bool,
    },
    /// Collapse every region except the outermost, so top-level keys stay readable.
    FoldAll,
    UnfoldAll,
}

/// Applies `cmd` to the set of collapsed start lines.
pub fn apply_fold_command(map: &FoldMap, folded: &mut BTreeSet<usize>, cmd: FoldCommand) {
    match cmd {
        FoldCommand::Toggle { line, recursive } => {
            let Some(idx) = map.region_at(line) else {
                return;
            };
            let collapse = !folded.contains(&line);
            let targets = if recursive {
                idx..map.descendants(idx).end
            } else {
                idx..idx + 1
            };
            for region in &map.regions[targets] {
                if collapse {
                    folded.insert(region.start_line);
                } else {
                    folded.remove(&region.start_line);
                }
            }
        }
        FoldCommand::FoldAll => {
            folded.clear();
            folded.extend(
                map.regions
                    .iter()
                    .filter(|r| r.depth > 0)
                    .map(|r| r.start_line),
            );
        }
        FoldCommand::UnfoldAll => folded.clear(),
    }
}

/// Byte ranges of each line of `text` (without the `\n`), matching `str::lines` indexing.
pub fn line_byte_ranges(text: &str) -> Vec<Range<usize>> {
    let mut out = Vec::new();
    let mut start = 0;
    for (pos, b) in text.bytes().enumerate() {
        if b == b'\n' {
            let end = if pos > start && text.as_bytes()[pos - 1] == b'\r' {
                pos - 1
            } else {
                pos
            };
            out.push(start..end);
            start = pos + 1;
        }
    }
    if start < text.len() || out.is_empty() {
        out.push(start..text.len());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pretty(v: &str) -> String {
        let value: serde_json::Value = serde_json::from_str(v).unwrap_or_default();
        serde_json::to_string_pretty(&value).unwrap_or_default()
    }

    #[test]
    fn nested_blocks_and_arrays() {
        let text = pretty(r#"{"a":{"b":1,"c":[1,2,3]},"d":[{"x":1},{"y":2}],"e":5}"#);
        let map = FoldMap::build(&text);
        let r = map.regions();
        assert_eq!(r[0].start_line, 0);
        assert_eq!(r[0].end_line, text.lines().count() - 1);
        assert_eq!(
            (r[0].kind, r[0].children, r[0].depth),
            (FoldKind::Object, 3, 0)
        );
        // "a": { ... } with 2 keys
        assert_eq!((r[1].start_line, r[1].children, r[1].depth), (1, 2, 1));
        // "c": [1,2,3]
        assert_eq!(
            (r[2].kind, r[2].children, r[2].depth),
            (FoldKind::Array, 3, 2)
        );
        // "d": [ {..}, {..} ] then the two inner objects
        assert_eq!((r[3].kind, r[3].children), (FoldKind::Array, 2));
        assert_eq!(
            (r[4].kind, r[4].children, r[4].depth),
            (FoldKind::Object, 1, 2)
        );
        assert_eq!(r.len(), 6);
        assert_eq!(map.descendants(0), 1..6);
        assert_eq!(map.descendants(1), 2..3);
        assert_eq!(map.descendants(3), 4..6);
        assert_eq!(map.descendants(2), 3..3);
    }

    #[test]
    fn brackets_and_escaped_quotes_inside_strings_are_ignored() {
        let text =
            "{\n  \"k\": \"a { [ \\\" ] } b\",\n  \"m\": \"\\\\\",\n  \"n\": [\n    \"]\"\n  ]\n}";
        let map = FoldMap::build(text);
        let r = map.regions();
        assert_eq!(r.len(), 2);
        assert_eq!((r[0].start_line, r[0].end_line, r[0].children), (0, 6, 3));
        assert_eq!((r[1].start_line, r[1].end_line, r[1].children), (3, 5, 1));
    }

    #[test]
    fn empty_and_single_line_blocks_are_not_foldable() {
        let text = pretty(r#"{"a":{},"b":[],"c":[[]]}"#);
        let map = FoldMap::build(&text);
        // Root and "c" (whose inner [] is single-line) fold; {} and [] do not.
        let starts: Vec<_> = map.regions().iter().map(|r| r.start_line).collect();
        assert_eq!(starts, vec![0, 3]);
        assert_eq!(map.regions()[1].children, 1);
        assert!(FoldMap::build(r#"{"a":[1,2],"b":{"c":1}}"#).is_empty());
        assert!(FoldMap::build("[]").is_empty());
        assert_eq!(FoldMap::build("{\n}").regions()[0].children, 0);
    }

    #[test]
    fn invalid_or_partial_json_yields_no_folds() {
        for bad in [
            "{\n  \"a\": [1,\n",
            "{\n  \"a\": 1\n]",
            "}\n{",
            "{\n  \"a\": \"unterminated\n}",
            "[\n  1\n]\n]",
            "",
            "plain text, with comma",
        ] {
            assert!(FoldMap::build(bad).is_empty(), "{bad:?}");
        }
    }

    #[test]
    fn visible_lines_skip_folded_ranges_and_keep_numbering() {
        let text = pretty(r#"{"a":{"b":1,"c":[1,2]},"d":2}"#);
        // 0 {  1 "a": {  2 "b"  3 "c": [  4 1  5 2  6 ]  7 }  8 "d"  9 }
        let total = text.lines().count();
        assert_eq!(total, 10);
        let map = FoldMap::build(&text);
        let mut folded = BTreeSet::new();
        assert_eq!(visible_lines(total, &map, &folded).len(), 10);

        folded.insert(3);
        let rows = visible_lines(total, &map, &folded);
        let lines: Vec<_> = rows.iter().map(|r| r.line).collect();
        assert_eq!(lines, vec![0, 1, 2, 3, 7, 8, 9]);
        assert_eq!(rows[3].folded, map.region_at(3));

        // Folding the parent hides the folded child; opening it restores the child's state.
        folded.insert(1);
        let lines: Vec<_> = visible_lines(total, &map, &folded)
            .iter()
            .map(|r| r.line)
            .collect();
        assert_eq!(lines, vec![0, 1, 8, 9]);
        folded.remove(&1);
        assert_eq!(visible_lines(total, &map, &folded).len(), 7);

        // A stray folded line that opens no region has no effect.
        let mut stray = BTreeSet::from([2]);
        assert_eq!(visible_lines(total, &map, &stray).len(), 10);
        stray.insert(0);
        assert_eq!(visible_lines(total, &map, &stray).len(), 1);
    }

    #[test]
    fn fold_commands() {
        let text = pretty(r#"{"a":{"b":{"c":[1,2]}},"d":[1,2]}"#);
        let map = FoldMap::build(&text);
        let mut folded = BTreeSet::new();
        apply_fold_command(&map, &mut folded, FoldCommand::FoldAll);
        let non_root: BTreeSet<_> = map.regions()[1..].iter().map(|r| r.start_line).collect();
        assert_eq!(folded, non_root);
        apply_fold_command(&map, &mut folded, FoldCommand::UnfoldAll);
        assert!(folded.is_empty());

        apply_fold_command(
            &map,
            &mut folded,
            FoldCommand::Toggle {
                line: 1,
                recursive: true,
            },
        );
        assert_eq!(folded.len(), 3);
        apply_fold_command(
            &map,
            &mut folded,
            FoldCommand::Toggle {
                line: 1,
                recursive: false,
            },
        );
        assert_eq!(folded.len(), 2);
        apply_fold_command(
            &map,
            &mut folded,
            FoldCommand::Toggle {
                line: 1,
                recursive: true,
            },
        );
        assert_eq!(folded.len(), 3);
        apply_fold_command(
            &map,
            &mut folded,
            FoldCommand::Toggle {
                line: 1,
                recursive: true,
            },
        );
        assert!(folded.is_empty());
        apply_fold_command(
            &map,
            &mut folded,
            FoldCommand::Toggle {
                line: 2_000,
                recursive: false,
            },
        );
        assert!(folded.is_empty());
    }

    #[test]
    fn line_ranges_match_str_lines() {
        for text in ["a\nbc\n", "a\r\nb", "", "x", "\n\n"] {
            let ranges = line_byte_ranges(text);
            let lines: Vec<_> = text.lines().collect();
            let got: Vec<_> = ranges.iter().map(|r| &text[r.clone()]).collect();
            if text.is_empty() {
                assert_eq!(got, vec![""]);
            } else {
                assert_eq!(got, lines, "{text:?}");
            }
        }
    }
}
