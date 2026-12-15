//! A small, dependency-free Markdown parser for GitHub release notes.
//!
//! The desktop update dialog shows the release body of the newest GitHub release. This module
//! turns that Markdown into a flat list of [`NoteBlock`]s whose text is a list of styled
//! [`NoteSpan`]s, which the GPUI layer maps onto `StyledText` highlights. It covers what release
//! bodies actually use (ATX headings, nested `-` / `*` / `+` / `•` and ordered lists, `**bold**`,
//! `*italic*`, `~~strike~~`, `` `code` ``, `[text](url)`, `<url>` and bare URLs, fenced code,
//! quotes and horizontal rules) and is deliberately not a full CommonMark implementation. It
//! mirrors the Android parser in `android/core/.../Markdown.kt` so both apps show the same notes.

use std::ops::Range;

/// A run of text with its inline styles. `url` is set for links.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct NoteSpan {
    pub text: String,
    pub bold: bool,
    pub italic: bool,
    pub code: bool,
    pub strike: bool,
    pub url: Option<String>,
}

impl NoteSpan {
    /// An unstyled run of text.
    pub fn plain(text: impl Into<String>) -> Self {
        Self {
            text: text.into(),
            ..Self::default()
        }
    }

    fn same_style(&self, other: &Self) -> bool {
        self.bold == other.bold
            && self.italic == other.italic
            && self.code == other.code
            && self.strike == other.strike
            && self.url == other.url
    }

    /// Whether the span carries any style at all.
    pub fn is_styled(&self) -> bool {
        self.bold || self.italic || self.code || self.strike || self.url.is_some()
    }
}

/// One block of release notes.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum NoteBlock {
    /// An ATX heading (`#` … `######`); `level` is 1–6.
    Heading {
        level: u8,
        spans: Vec<NoteSpan>,
    },
    Paragraph {
        spans: Vec<NoteSpan>,
    },
    /// One list item. `depth` 0 is top level; `marker` is `None` for bullets, else `"1."` etc.
    ListItem {
        depth: usize,
        marker: Option<String>,
        spans: Vec<NoteSpan>,
    },
    Quote {
        spans: Vec<NoteSpan>,
    },
    CodeBlock {
        text: String,
    },
    Rule,
}

impl NoteBlock {
    /// The inline spans of the block (empty for code blocks and rules).
    pub fn spans(&self) -> &[NoteSpan] {
        match self {
            Self::Heading { spans, .. }
            | Self::Paragraph { spans }
            | Self::ListItem { spans, .. }
            | Self::Quote { spans } => spans,
            Self::CodeBlock { .. } | Self::Rule => &[],
        }
    }

    /// Plain text of the block without any Markdown markers.
    pub fn plain_text(&self) -> String {
        match self {
            Self::CodeBlock { text } => text.clone(),
            Self::Rule => String::new(),
            _ => spans_plain_text(self.spans()),
        }
    }
}

/// Concatenated text of `spans`.
pub fn spans_plain_text(spans: &[NoteSpan]) -> String {
    spans.iter().map(|s| s.text.as_str()).collect()
}

/// A byte range of [`StyledLine::text`] with the style of the span it came from.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StyledRange {
    pub range: Range<usize>,
    pub bold: bool,
    pub italic: bool,
    pub code: bool,
    pub strike: bool,
    pub url: Option<String>,
}

/// The text of a block plus the byte ranges of its styled spans, ready for `StyledText`.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct StyledLine {
    pub text: String,
    /// Styled ranges, sorted by start and non-overlapping, on `char` boundaries.
    pub styles: Vec<StyledRange>,
}

impl StyledLine {
    /// The link ranges with their targets, in order.
    pub fn links(&self) -> Vec<(Range<usize>, String)> {
        self.styles
            .iter()
            .filter_map(|s| s.url.as_ref().map(|u| (s.range.clone(), u.clone())))
            .collect()
    }
}

/// Flattens `spans` into one string with byte ranges for every styled span.
pub fn styled_line(spans: &[NoteSpan]) -> StyledLine {
    let mut line = StyledLine::default();
    for span in spans {
        let start = line.text.len();
        line.text.push_str(&span.text);
        let end = line.text.len();
        if span.is_styled() && end > start {
            line.styles.push(StyledRange {
                range: start..end,
                bold: span.bold,
                italic: span.italic,
                code: span.code,
                strike: span.strike,
                url: span.url.clone(),
            });
        }
    }
    line
}

/// Default label for GitHub's `**Full Changelog**: …/compare/a...b` footer.
pub const FULL_CHANGELOG_LABEL_ZH: &str = "完整变更记录";

/// Parses `source`. GitHub's "Full Changelog" footer becomes a single link labelled
/// `full_changelog_label`, or is dropped when the label is `None`.
pub fn parse_release_notes(source: &str, full_changelog_label: Option<&str>) -> Vec<NoteBlock> {
    let normalized = strip_html_comments(&source.replace("\r\n", "\n").replace('\r', "\n"));
    let lines: Vec<&str> = normalized.split('\n').collect();
    let mut p = BlockParser::default();

    let mut i = 0;
    while i < lines.len() {
        let line = lines[i];
        i += 1;

        if line.trim().is_empty() {
            p.flush_all();
            continue;
        }

        if let Some(fence) = fence_open(line) {
            p.flush_all();
            p.list_indents.clear();
            let mut body: Vec<&str> = Vec::new();
            while i < lines.len() && !lines[i].trim_start().starts_with(fence.as_str()) {
                body.push(lines[i]);
                i += 1;
            }
            if i < lines.len() {
                i += 1; // closing fence
            }
            p.out.push(NoteBlock::CodeBlock {
                text: body.join("\n"),
            });
            continue;
        }

        if let Some(url) = full_changelog_url(line) {
            p.flush_all();
            p.list_indents.clear();
            if let Some(label) = full_changelog_label {
                p.out.push(NoteBlock::Paragraph {
                    spans: vec![NoteSpan {
                        text: label.to_owned(),
                        url: Some(url),
                        ..NoteSpan::default()
                    }],
                });
            }
            continue;
        }

        if let Some((level, text)) = heading(line) {
            p.flush_all();
            p.list_indents.clear();
            p.out.push(NoteBlock::Heading {
                level,
                spans: parse_inline(text),
            });
            continue;
        }

        if is_rule(line) {
            p.flush_all();
            p.list_indents.clear();
            p.out.push(NoteBlock::Rule);
            continue;
        }

        if let Some(item) = list_item(line) {
            p.flush_all();
            while p
                .list_indents
                .last()
                .is_some_and(|&last| item.indent < last)
            {
                p.list_indents.pop();
            }
            if p.list_indents.last().is_none_or(|&last| item.indent > last) {
                p.list_indents.push(item.indent);
            }
            p.open_item = Some(OpenItem {
                depth: p.list_indents.len().saturating_sub(1),
                marker: item.marker,
                text: item.text.to_owned(),
            });
            continue;
        }

        if let Some(rest) = quote(line) {
            p.flush_item();
            p.list_indents.clear();
            if !p.para.is_empty() && !p.para_is_quote {
                p.flush_para();
            }
            p.para_is_quote = true;
            if !rest.trim().is_empty() {
                p.para.push(rest.to_owned());
            }
            continue;
        }

        // Plain text: continues an open list item (lazy continuation), else a paragraph.
        if let Some(item) = p.open_item.as_mut() {
            item.text.push('\n');
            item.text.push_str(line.trim());
            continue;
        }
        if p.para_is_quote {
            p.flush_para();
        }
        p.list_indents.clear();
        p.para.push(line.to_owned());
    }
    p.flush_all();
    p.out
}

/// Plain text of `blocks`, one line per block, list items indented and bulleted.
pub fn notes_plain_text(blocks: &[NoteBlock]) -> String {
    blocks
        .iter()
        .map(|b| match b {
            NoteBlock::ListItem {
                depth,
                marker,
                spans,
            } => format!(
                "{}{} {}",
                "  ".repeat(*depth),
                marker.as_deref().unwrap_or("•"),
                spans_plain_text(spans)
            ),
            NoteBlock::Rule => "---".to_owned(),
            other => other.plain_text(),
        })
        .collect::<Vec<_>>()
        .join("\n")
}

struct OpenItem {
    depth: usize,
    marker: Option<String>,
    text: String,
}

#[derive(Default)]
struct BlockParser {
    out: Vec<NoteBlock>,
    para: Vec<String>,
    para_is_quote: bool,
    /// Indents of the open list levels; empty when not inside a list.
    list_indents: Vec<usize>,
    /// The list item still accepting continuation lines (until a blank line or another block).
    open_item: Option<OpenItem>,
}

impl BlockParser {
    fn flush_item(&mut self) {
        if let Some(item) = self.open_item.take() {
            self.out.push(NoteBlock::ListItem {
                depth: item.depth,
                marker: item.marker,
                spans: parse_inline(item.text.trim()),
            });
        }
    }

    fn flush_para(&mut self) {
        if !self.para.is_empty() {
            let joined = self
                .para
                .iter()
                .map(|l| l.trim())
                .collect::<Vec<_>>()
                .join("\n");
            let spans = parse_inline(&joined);
            self.out.push(if self.para_is_quote {
                NoteBlock::Quote { spans }
            } else {
                NoteBlock::Paragraph { spans }
            });
            self.para.clear();
        }
        self.para_is_quote = false;
    }

    fn flush_all(&mut self) {
        self.flush_item();
        self.flush_para();
    }
}

// ---- block helpers ---------------------------------------------------------------------------

/// Strips up to three leading spaces (the CommonMark block indent).
fn strip_block_indent(line: &str) -> Option<&str> {
    let spaces = line.len() - line.trim_start_matches(' ').len();
    if spaces <= 3 {
        Some(&line[spaces..])
    } else {
        None
    }
}

fn fence_open(line: &str) -> Option<String> {
    let rest = strip_block_indent(line)?;
    for ch in ['`', '~'] {
        let n = rest.chars().take_while(|&c| c == ch).count();
        if n >= 3 {
            return Some(ch.to_string().repeat(n));
        }
    }
    None
}

fn heading(line: &str) -> Option<(u8, &str)> {
    let rest = strip_block_indent(line)?;
    let level = rest.chars().take_while(|&c| c == '#').count();
    if !(1..=6).contains(&level) {
        return None;
    }
    let after = &rest[level..];
    if !after.is_empty() && !after.starts_with([' ', '\t']) {
        return None;
    }
    let mut text = after.trim();
    // Optional closing sequence: whitespace followed by only `#`s.
    let without_hashes = text.trim_end_matches('#');
    if without_hashes.len() != text.len()
        && (without_hashes.is_empty() || without_hashes.ends_with([' ', '\t']))
    {
        text = without_hashes.trim_end();
    }
    u8::try_from(level).ok().map(|l| (l, text))
}

fn is_rule(line: &str) -> bool {
    let Some(rest) = strip_block_indent(line) else {
        return false;
    };
    let rest = rest.trim_end();
    let Some(first) = rest.chars().next() else {
        return false;
    };
    if !matches!(first, '-' | '*' | '_') {
        return false;
    }
    let mut count = 0;
    for c in rest.chars() {
        if c == first {
            count += 1;
        } else if c != ' ' && c != '\t' {
            return false;
        }
    }
    count >= 3
}

struct ListLine<'a> {
    indent: usize,
    marker: Option<String>,
    text: &'a str,
}

fn list_item(line: &str) -> Option<ListLine<'_>> {
    let body = line.trim_start_matches([' ', '\t']);
    let ws = &line[..line.len() - body.len()];
    let indent = ws.chars().map(|c| if c == '\t' { 4 } else { 1 }).sum();

    let (marker, after) = if let Some(after) = body
        .strip_prefix('-')
        .or_else(|| body.strip_prefix('*'))
        .or_else(|| body.strip_prefix('+'))
        .or_else(|| body.strip_prefix('•'))
    {
        (None, after)
    } else {
        let digits = body.chars().take_while(char::is_ascii_digit).count();
        if !(1..=9).contains(&digits) {
            return None;
        }
        let after_digits = &body[digits..];
        let after = after_digits
            .strip_prefix('.')
            .or_else(|| after_digits.strip_prefix(')'))?;
        (Some(format!("{}.", &body[..digits])), after)
    };

    if after.is_empty() {
        return Some(ListLine {
            indent,
            marker,
            text: "",
        });
    }
    // A `•` bullet is often written without a space ("•item"); the others need whitespace.
    let bullet_without_space = marker.is_none() && body.starts_with('•');
    if !after.starts_with([' ', '\t']) && !bullet_without_space {
        return None;
    }
    Some(ListLine {
        indent,
        marker,
        text: after.trim_start_matches([' ', '\t']),
    })
}

fn quote(line: &str) -> Option<&str> {
    let rest = strip_block_indent(line)?.strip_prefix('>')?;
    Some(rest.strip_prefix(' ').unwrap_or(rest))
}

/// GitHub's auto-generated footer: `**Full Changelog**: https://github.com/o/r/compare/a...b`
/// (also accepts the plain `Full Changelog: …` form).
fn full_changelog_url(line: &str) -> Option<String> {
    let t = line.trim();
    let lower = t.to_ascii_lowercase();
    let rest_start = if lower.starts_with("**full changelog**") {
        "**full changelog**".len()
    } else if lower.starts_with("full changelog") {
        "full changelog".len()
    } else {
        return None;
    };
    let rest = t[rest_start..].trim_start().strip_prefix(':')?.trim();
    let rest = rest.strip_prefix('<').unwrap_or(rest);
    let rest = rest.strip_suffix('>').unwrap_or(rest);
    let lower_rest = rest.to_ascii_lowercase();
    if !(lower_rest.starts_with("http://") || lower_rest.starts_with("https://"))
        || rest.contains(char::is_whitespace)
    {
        return None;
    }
    let url = trim_url(rest);
    if url.is_empty() {
        None
    } else {
        Some(url.to_owned())
    }
}

fn strip_html_comments(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(start) = rest.find("<!--") {
        out.push_str(&rest[..start]);
        match rest[start + 4..].find("-->") {
            Some(end) => rest = &rest[start + 4 + end + 3..],
            None => {
                rest = "";
                break;
            }
        }
    }
    out.push_str(rest);
    out
}

/// Drops trailing punctuation that is almost always sentence punctuation, not part of the URL.
fn trim_url(url: &str) -> &str {
    let mut u = url;
    while let Some(last) = u.chars().last() {
        let drop = if ".,;:!?*_~'\"".contains(last) {
            true
        } else if last == ')' {
            u.matches('(').count() < u.matches(')').count()
        } else {
            false
        };
        if !drop {
            break;
        }
        u = &u[..u.len() - last.len_utf8()];
    }
    u
}

// ---- inline ----------------------------------------------------------------------------------

const ESCAPABLE: &str = "\\`*_{}[]()#+-.!|~<>";

#[derive(Debug, Clone, Default)]
struct Style {
    bold: bool,
    italic: bool,
    strike: bool,
    url: Option<String>,
}

impl Style {
    fn span(&self, text: String, code: bool) -> NoteSpan {
        NoteSpan {
            text,
            bold: self.bold,
            italic: self.italic,
            code,
            strike: self.strike,
            url: self.url.clone(),
        }
    }
}

/// Parses inline Markdown (emphasis, code, links) into merged spans.
pub fn parse_inline(text: &str) -> Vec<NoteSpan> {
    let chars: Vec<char> = text.chars().collect();
    let parser = InlineParser { s: &chars };
    merge(parser.parse(0, chars.len(), &Style::default()))
}

struct InlineParser<'a> {
    s: &'a [char],
}

struct LinkMatch {
    text_start: usize,
    text_end: usize,
    url: String,
    end: usize,
}

impl InlineParser<'_> {
    fn substr(&self, from: usize, to: usize) -> String {
        self.s[from..to].iter().collect()
    }

    fn find(&self, pat: &[char], from: usize, to: usize) -> Option<usize> {
        if pat.is_empty() || to < pat.len() {
            return None;
        }
        (from..=to - pat.len()).find(|&k| self.s[k..k + pat.len()] == *pat)
    }

    fn parse(&self, from: usize, to: usize, st: &Style) -> Vec<NoteSpan> {
        let s = self.s;
        let mut out = Vec::new();
        let mut buf = String::new();
        let flush = |buf: &mut String, out: &mut Vec<NoteSpan>| {
            if !buf.is_empty() {
                out.push(st.span(std::mem::take(buf), false));
            }
        };

        let mut i = from;
        while i < to {
            let c = s[i];

            // backslash escape
            if c == '\\' && i + 1 < to && ESCAPABLE.contains(s[i + 1]) {
                buf.push(s[i + 1]);
                i += 2;
                continue;
            }

            // code span
            if c == '`' {
                let n = s[i..to].iter().take_while(|&&ch| ch == '`').count();
                if let Some(close) = self.find_code_close(n, i + n, to) {
                    flush(&mut buf, &mut out);
                    let mut code = self.substr(i + n, close).replace('\n', " ");
                    if code.chars().count() >= 2
                        && code.starts_with(' ')
                        && code.ends_with(' ')
                        && !code.trim().is_empty()
                    {
                        code = code[1..code.len() - 1].to_owned();
                    }
                    out.push(st.span(code, true));
                    i = close + n;
                    continue;
                }
                buf.extend(&s[i..i + n]);
                i += n;
                continue;
            }

            // strong / emphasis / strike
            if c == '*' || c == '_' || c == '~' {
                let n = s[i..to].iter().take_while(|&&ch| ch == c).count();
                let handled = if c == '~' {
                    if n == 2 {
                        self.delim(i, to, &[c, c], st, |x| x.strike = true)
                    } else {
                        None
                    }
                } else if n >= 3 {
                    self.delim(i, to, &[c, c, c], st, |x| {
                        x.bold = true;
                        x.italic = true;
                    })
                    .or_else(|| self.delim(i, to, &[c, c], st, |x| x.bold = true))
                } else if n == 2 {
                    self.delim(i, to, &[c, c], st, |x| x.bold = true)
                } else {
                    self.delim(i, to, &[c], st, |x| x.italic = true)
                };
                if let Some((spans, next)) = handled {
                    flush(&mut buf, &mut out);
                    out.extend(spans);
                    i = next;
                    continue;
                }
                buf.extend(&s[i..i + n]);
                i += n;
                continue;
            }

            // [text](url)
            if c == '['
                && st.url.is_none()
                && let Some(link) = self.link(i, to)
            {
                flush(&mut buf, &mut out);
                let inner = Style {
                    url: Some(link.url),
                    ..st.clone()
                };
                out.extend(self.parse(link.text_start, link.text_end, &inner));
                i = link.end;
                continue;
            }

            // <https://autolink>
            if c == '<'
                && let Some(gt) = (i + 1..to).find(|&k| s[k] == '>')
            {
                let inner = self.substr(i + 1, gt);
                if is_autolink(&inner) {
                    flush(&mut buf, &mut out);
                    let mut span = st.span(inner.clone(), false);
                    if span.url.is_none() {
                        span.url = Some(inner);
                    }
                    out.push(span);
                    i = gt + 1;
                    continue;
                }
            }

            // bare https://url
            if (c == 'h' || c == 'H')
                && st.url.is_none()
                && (i == from || !s[i - 1].is_alphanumeric())
                && let Some(len) = self.bare_url_len(i, to)
            {
                let raw = self.substr(i, i + len);
                let url = trim_url(&raw).to_owned();
                flush(&mut buf, &mut out);
                let url_chars = url.chars().count();
                let mut span = st.span(url.clone(), false);
                span.url = Some(url);
                out.push(span);
                i += url_chars;
                continue;
            }

            buf.push(c);
            i += 1;
        }
        flush(&mut buf, &mut out);
        out
    }

    fn find_code_close(&self, n: usize, from: usize, to: usize) -> Option<usize> {
        let fence = vec!['`'; n];
        let mut j = from;
        while j < to {
            let k = self.find(&fence, j, to)?;
            let before = k > 0 && self.s[k - 1] == '`';
            let after = k + n < self.s.len() && self.s[k + n] == '`';
            if !before && !after {
                return Some(k);
            }
            j = k + 1;
            while j < to && self.s[j] == '`' {
                j += 1;
            }
        }
        None
    }

    /// Tries `open … close` delimiters at `i`; returns the inner spans and the index after the
    /// closer.
    fn delim(
        &self,
        i: usize,
        to: usize,
        d: &[char],
        st: &Style,
        inner: impl Fn(&mut Style),
    ) -> Option<(Vec<NoteSpan>, usize)> {
        let s = self.s;
        let start = i + d.len();
        if start >= to || s[start].is_whitespace() {
            return None;
        }
        let ch = d[0];
        // `_` must not open inside a word (snake_case_names).
        if ch == '_' && i > 0 && s[i - 1].is_alphanumeric() {
            return None;
        }
        let mut j = start;
        while j < to {
            let k = self.find(d, j, to)?;
            if k > start {
                let run_start = s[k - 1] == ch;
                let run_end = k + d.len() < to && s[k + d.len()] == ch;
                let ok_before = !s[k - 1].is_whitespace();
                let ok_after =
                    ch != '_' || k + d.len() >= s.len() || !s[k + d.len()].is_alphanumeric();
                if ok_before && ok_after && !run_end && !(run_start && d.len() == 1) {
                    let mut style = st.clone();
                    inner(&mut style);
                    return Some((self.parse(start, k, &style), k + d.len()));
                }
            }
            j = k + 1;
        }
        None
    }

    fn link(&self, i: usize, to: usize) -> Option<LinkMatch> {
        let s = self.s;
        let mut depth = 0i32;
        let mut j = i;
        while j < to {
            match s[j] {
                '\\' => j += 1,
                '[' => depth += 1,
                ']' => {
                    depth -= 1;
                    if depth == 0 {
                        break;
                    }
                }
                _ => {}
            }
            j += 1;
        }
        if j >= to || j + 1 >= to || s[j + 1] != '(' {
            return None;
        }
        let mut k = j + 2;
        let mut parens = 1;
        while k < to {
            match s[k] {
                '(' => parens += 1,
                ')' => {
                    parens -= 1;
                    if parens == 0 {
                        break;
                    }
                }
                _ => {}
            }
            k += 1;
        }
        if k >= to {
            return None;
        }
        let target = self.substr(j + 2, k);
        let target = target.trim();
        // drop an optional "title"
        let target = target.split_whitespace().next().unwrap_or_default();
        let target = target.strip_prefix('<').unwrap_or(target);
        let target = target.strip_suffix('>').unwrap_or(target);
        if target.is_empty() {
            return None;
        }
        Some(LinkMatch {
            text_start: i + 1,
            text_end: j,
            url: target.to_owned(),
            end: k + 1,
        })
    }

    /// Length in chars of a bare `http(s)://…` URL starting at `i`, before trimming.
    fn bare_url_len(&self, i: usize, to: usize) -> Option<usize> {
        let s = self.s;
        let prefix_len = ["https://", "http://"].iter().find_map(|p| {
            let n = p.chars().count();
            (i + n <= to
                && s[i..i + n]
                    .iter()
                    .zip(p.chars())
                    .all(|(a, b)| a.to_ascii_lowercase() == b))
            .then_some(n)
        })?;
        let body = s[i + prefix_len..to]
            .iter()
            .take_while(|&&c| is_url_char(c))
            .count();
        (body > 0).then_some(prefix_len + body)
    }
}

fn is_url_char(c: char) -> bool {
    !(c.is_whitespace()
        || matches!(c, '<' | '>' | '"' | '\'' | '`')
        || ('\u{3000}'..='\u{303F}').contains(&c)
        || ('\u{FF00}'..='\u{FFEF}').contains(&c))
}

fn is_autolink(inner: &str) -> bool {
    let lower = inner.to_ascii_lowercase();
    let rest = ["https:", "http:", "mailto:"]
        .iter()
        .find_map(|p| lower.strip_prefix(p));
    rest.is_some_and(|r| !r.is_empty() && !r.contains(|c: char| c.is_whitespace() || c == '<'))
}

fn merge(spans: Vec<NoteSpan>) -> Vec<NoteSpan> {
    let mut out: Vec<NoteSpan> = Vec::with_capacity(spans.len());
    for span in spans {
        if span.text.is_empty() {
            continue;
        }
        match out.last_mut() {
            Some(prev) if prev.same_style(&span) => prev.text.push_str(&span.text),
            _ => out.push(span),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The real body of the v0.4.1 GitHub release (fetched from the releases API).
    const RELEASE_V041: &str = include_str!("../tests/fixtures/release-v0.4.1.md");

    fn bold(t: &str) -> NoteSpan {
        NoteSpan {
            text: t.to_owned(),
            bold: true,
            ..NoteSpan::default()
        }
    }

    fn code(t: &str) -> NoteSpan {
        NoteSpan {
            text: t.to_owned(),
            code: true,
            ..NoteSpan::default()
        }
    }

    fn link(t: &str, url: &str) -> NoteSpan {
        NoteSpan {
            text: t.to_owned(),
            url: Some(url.to_owned()),
            ..NoteSpan::default()
        }
    }

    #[test]
    fn real_v041_body_keeps_headings_bullets_and_changelog_link() {
        let blocks = parse_release_notes(RELEASE_V041, Some(FULL_CHANGELOG_LABEL_ZH));

        let headings: Vec<String> = blocks
            .iter()
            .filter(|b| matches!(b, NoteBlock::Heading { .. }))
            .map(NoteBlock::plain_text)
            .collect();
        assert_eq!(
            headings,
            vec!["📱 安卓：后台捕获（无障碍，可选）", "🧪 测试"]
        );
        assert!(matches!(blocks[0], NoteBlock::Heading { level: 3, .. }));

        // No 8-bullet cap: all eight bullets of both sections survive.
        let items = blocks
            .iter()
            .filter(|b| matches!(b, NoteBlock::ListItem { depth: 0, .. }))
            .count();
        assert_eq!(items, 8);

        // `**后台捕获**` is bold, without asterisks.
        assert_eq!(
            blocks[1].spans(),
            &[
                NoteSpan::plain("新增可选的"),
                bold("后台捕获"),
                NoteSpan::plain(
                    "无障碍服务：在其他应用里复制（点“复制 / 复制链接 / Copy”、出现“已复制 / Copied”提示）后自动记入历史；已配对且开启“自动发送”时同时同步到其他设备。不用再回到 App、点磁贴或通知按钮。"
                ),
            ]
        );

        // Inline code loses its backticks.
        assert_eq!(
            blocks[2].spans(),
            &[
                NoteSpan::plain("只监听复制相关事件，不读取屏幕内容（"),
                code("canRetrieveWindowContent=false"),
                NoteSpan::plain("）；事件文字只在内存里比对，不写日志、不上传。"),
            ]
        );

        // Footer becomes a short link.
        assert_eq!(
            blocks.last(),
            Some(&NoteBlock::Paragraph {
                spans: vec![link(
                    "完整变更记录",
                    "https://github.com/cai-jun-wei/ClipboardX/compare/v0.4.0...v0.4.1"
                )]
            })
        );

        let text = notes_plain_text(&blocks);
        for raw in ["**", "`", "###", "Full Changelog"] {
            assert!(!text.contains(raw), "{raw:?} leaked into {text}");
        }
    }

    #[test]
    fn full_changelog_dropped_without_label() {
        let blocks = parse_release_notes(RELEASE_V041, None);
        assert!(matches!(blocks.last(), Some(NoteBlock::ListItem { .. })));
        assert!(!notes_plain_text(&blocks).contains("compare"));
        let plain = parse_release_notes("Full Changelog: https://x.example/compare/a...b", None);
        assert!(plain.is_empty());
    }

    #[test]
    fn nested_lists_keep_depth_and_ordered_markers() {
        let md =
            "- top\n  - child\n    - grandchild\n  - child 2\n- top 2\n1. one\n2) two\n\t- tabbed";
        let blocks = parse_release_notes(md, None);
        let shape: Vec<(usize, Option<String>, String)> = blocks
            .iter()
            .filter_map(|b| match b {
                NoteBlock::ListItem {
                    depth,
                    marker,
                    spans,
                } => Some((*depth, marker.clone(), spans_plain_text(spans))),
                _ => None,
            })
            .collect();
        assert_eq!(
            shape,
            vec![
                (0, None, "top".to_owned()),
                (1, None, "child".to_owned()),
                (2, None, "grandchild".to_owned()),
                (1, None, "child 2".to_owned()),
                (0, None, "top 2".to_owned()),
                (0, Some("1.".to_owned()), "one".to_owned()),
                (0, Some("2.".to_owned()), "two".to_owned()),
                (1, None, "tabbed".to_owned()),
            ]
        );
    }

    #[test]
    fn inline_links_italic_strike_and_autolinks() {
        assert_eq!(
            parse_inline("see [the docs](https://ex.com/a_(b)) and *this*"),
            vec![
                NoteSpan::plain("see "),
                link("the docs", "https://ex.com/a_(b)"),
                NoteSpan::plain(" and "),
                NoteSpan {
                    text: "this".to_owned(),
                    italic: true,
                    ..NoteSpan::default()
                },
            ]
        );
        assert_eq!(
            parse_inline("~~old~~ <https://a.b/c> https://x.y/z。end"),
            vec![
                NoteSpan {
                    text: "old".to_owned(),
                    strike: true,
                    ..NoteSpan::default()
                },
                NoteSpan::plain(" "),
                link("https://a.b/c", "https://a.b/c"),
                NoteSpan::plain(" "),
                link("https://x.y/z", "https://x.y/z"),
                NoteSpan::plain("。end"),
            ]
        );
        assert_eq!(
            parse_inline("**[bold link](https://b.c)**, ***both***"),
            vec![
                NoteSpan {
                    text: "bold link".to_owned(),
                    bold: true,
                    url: Some("https://b.c".to_owned()),
                    ..NoteSpan::default()
                },
                NoteSpan::plain(", "),
                NoteSpan {
                    text: "both".to_owned(),
                    bold: true,
                    italic: true,
                    ..NoteSpan::default()
                },
            ]
        );
    }

    #[test]
    fn unmatched_markers_snake_case_and_escapes_stay_literal() {
        assert_eq!(
            spans_plain_text(&parse_inline("snake_case_name 2 * 3 = 6 \\*x\\* `open")),
            "snake_case_name 2 * 3 = 6 *x* `open"
        );
        assert_eq!(parse_inline("`` a`b ``"), vec![code("a`b")]);
    }

    #[test]
    fn headings_code_blocks_quotes_rules_and_comments() {
        let md = "## ✨ New ##\r\n<!-- hidden -->\r\n```\nlet x = 1;\n```\n> quoted\n> more\n\n---\npara\nline 2\n#nospace";
        let blocks = parse_release_notes(md, None);
        assert_eq!(
            blocks,
            vec![
                NoteBlock::Heading {
                    level: 2,
                    spans: vec![NoteSpan::plain("✨ New")]
                },
                NoteBlock::CodeBlock {
                    text: "let x = 1;".to_owned()
                },
                NoteBlock::Quote {
                    spans: vec![NoteSpan::plain("quoted\nmore")]
                },
                NoteBlock::Rule,
                NoteBlock::Paragraph {
                    spans: vec![NoteSpan::plain("para\nline 2\n#nospace")]
                },
            ]
        );
    }

    #[test]
    fn list_item_lazy_continuation_and_legacy_bullets() {
        let blocks = parse_release_notes("- first\n  continued\n• legacy\n•tight", None);
        let texts: Vec<String> = blocks.iter().map(NoteBlock::plain_text).collect();
        assert_eq!(texts, vec!["first\ncontinued", "legacy", "tight"]);
    }

    #[test]
    fn styled_line_byte_ranges_are_char_boundaries() {
        let blocks = parse_release_notes(RELEASE_V041, Some(FULL_CHANGELOG_LABEL_ZH));
        for block in &blocks {
            let line = styled_line(block.spans());
            assert_eq!(line.text, block.plain_text());
            let mut last_end = 0;
            for s in &line.styles {
                assert!(s.range.start >= last_end);
                assert!(line.text.is_char_boundary(s.range.start));
                assert!(line.text.is_char_boundary(s.range.end));
                last_end = s.range.end;
            }
        }
        let line = styled_line(&parse_inline("看 [文档](https://d.e) 吧"));
        assert_eq!(line.links(), vec![(4..10, "https://d.e".to_owned())]);
        assert_eq!(&line.text[4..10], "文档");
    }
}
