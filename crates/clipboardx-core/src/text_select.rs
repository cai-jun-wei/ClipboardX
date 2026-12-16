//! Word and line boundaries for mouse text selection in read-only previews.
//!
//! Offsets are UTF-8 byte indices into the text. Every returned range starts and ends on a char
//! boundary, so callers can slice with it directly.

use std::ops::Range;

/// What a double-click groups together.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum CharClass {
    /// Letters, digits and `_` of alphabetic scripts.
    Word,
    /// Han, kana, Hangul and fullwidth forms: a run of them counts as one word.
    Cjk,
    Space,
    /// Any other single character (punctuation, symbols, newline).
    Other,
}

fn classify(c: char) -> CharClass {
    if c == '\n' || c == '\r' {
        return CharClass::Other;
    }
    if c.is_whitespace() {
        return CharClass::Space;
    }
    if is_cjk(c) {
        return CharClass::Cjk;
    }
    if c.is_alphanumeric() || c == '_' {
        CharClass::Word
    } else {
        CharClass::Other
    }
}

/// CJK ideographs, kana, Hangul syllables and the fullwidth letter/digit block.
pub fn is_cjk(c: char) -> bool {
    matches!(c as u32,
        0x3040..=0x30FF   // Hiragana, Katakana
        | 0x3400..=0x4DBF // CJK Extension A
        | 0x4E00..=0x9FFF // CJK Unified Ideographs
        | 0xAC00..=0xD7AF // Hangul syllables
        | 0xF900..=0xFAFF // CJK compatibility ideographs
        | 0xFF10..=0xFF19 // fullwidth digits
        | 0xFF21..=0xFF3A // fullwidth A-Z
        | 0xFF41..=0xFF5A // fullwidth a-z
        | 0x20000..=0x3134F // Extensions B-G
    )
}

/// Largest char boundary not after `byte` (clamped to the text length).
pub fn floor_char_boundary(text: &str, byte: usize) -> usize {
    let mut idx = byte.min(text.len());
    while idx > 0 && !text.is_char_boundary(idx) {
        idx -= 1;
    }
    idx
}

/// The word under `byte`: a run of word characters, a run of CJK, a run of spaces, or a single
/// other character. At the very end of the text the word before it is used.
pub fn word_range_at(text: &str, byte: usize) -> Range<usize> {
    if text.is_empty() {
        return 0..0;
    }
    let mut at = floor_char_boundary(text, byte);
    if at >= text.len() {
        at = text[..at].char_indices().last().map_or(0, |(i, _)| i);
    }
    let Some(c) = text[at..].chars().next() else {
        return at..at;
    };
    let class = classify(c);
    if class == CharClass::Other {
        return at..at + c.len_utf8();
    }
    let start = text[..at]
        .char_indices()
        .rev()
        .take_while(|(_, ch)| classify(*ch) == class)
        .last()
        .map_or(at, |(i, _)| i);
    let end = text[at..]
        .char_indices()
        .find(|(_, ch)| classify(*ch) != class)
        .map_or(text.len(), |(i, _)| at + i);
    start..end
}

/// The line holding `byte`, without its line break.
pub fn line_range_at(text: &str, byte: usize) -> Range<usize> {
    let at = floor_char_boundary(text, byte);
    let start = text[..at].rfind('\n').map_or(0, |i| i + 1);
    let end = text[at..].find('\n').map_or(text.len(), |i| at + i);
    let end = if end > start && text.as_bytes()[end - 1] == b'\r' {
        end - 1
    } else {
        end
    };
    start..end
}

/// Ordered range between a selection anchor and its moving head, snapped to char boundaries.
pub fn ordered_range(text: &str, anchor: usize, head: usize) -> Range<usize> {
    let a = floor_char_boundary(text, anchor);
    let h = floor_char_boundary(text, head);
    a.min(h)..a.max(h)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ascii_word_and_punctuation() {
        let text = "hello, world_1 foo";
        assert_eq!(&text[word_range_at(text, 1)], "hello");
        assert_eq!(&text[word_range_at(text, 5)], ",");
        assert_eq!(&text[word_range_at(text, 9)], "world_1");
        assert_eq!(&text[word_range_at(text, 6)], " ");
        assert_eq!(&text[word_range_at(text, text.len())], "foo");
    }

    #[test]
    fn cjk_run_is_one_word_and_stops_at_latin() {
        let text = "回源侧配好了：origin转7001端口";
        let r = word_range_at(text, 3);
        assert_eq!(&text[r], "回源侧配好了");
        let at = text.find("origin").unwrap_or(0) + 2;
        assert_eq!(&text[word_range_at(text, at)], "origin");
        let at = text.find('端').unwrap_or(0);
        assert_eq!(&text[word_range_at(text, at)], "端口");
        let at = text.find('：').unwrap_or(0);
        assert_eq!(&text[word_range_at(text, at)], "：");
    }

    #[test]
    fn mid_char_offsets_snap_to_boundary() {
        let text = "a中b";
        assert_eq!(floor_char_boundary(text, 2), 1);
        assert_eq!(&text[word_range_at(text, 2)], "中");
        assert_eq!(ordered_range(text, 3, 2), 1..1);
    }

    #[test]
    fn line_range_excludes_breaks() {
        let text = "one\r\ntwo\nthree";
        assert_eq!(&text[line_range_at(text, 1)], "one");
        assert_eq!(&text[line_range_at(text, 6)], "two");
        assert_eq!(&text[line_range_at(text, text.len())], "three");
        assert_eq!(line_range_at("", 0), 0..0);
    }

    #[test]
    fn empty_text_has_empty_word() {
        assert_eq!(word_range_at("", 3), 0..0);
    }
}
