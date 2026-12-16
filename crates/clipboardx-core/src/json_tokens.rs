//! Clickable tokens of pretty-printed JSON previews.
//!
//! One lexical pass over the formatted text records every property name, scalar value and opening
//! bracket with its byte span and JSON path, so the preview can hit-test a click without
//! re-parsing. Malformed input yields an empty map: the preview then has nothing to click.

use std::ops::Range;

use crate::json_fold::FoldKind;

/// What a clickable span is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum JsonTokenKind {
    /// A property name (span includes its quotes).
    Key,
    /// A string value (span includes its quotes).
    String,
    Number,
    /// `true` or `false`.
    Bool,
    Null,
    /// An opening `{` or `[`; the token's `value_end` closes it.
    Open(FoldKind),
}

/// One clickable span of the text.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct JsonToken {
    pub span: Range<usize>,
    pub kind: JsonTokenKind,
    /// Path of the value this token names or holds, e.g. `$.account.userId` or `$.items[2]`.
    pub path: String,
    /// End of the value the token stands for: after the closing bracket for `Open`, after the
    /// value for a `Key` once its value is seen, and `span.end` for scalars.
    pub value_end: usize,
}

impl JsonToken {
    /// Whether the click copies a property name (as opposed to a value).
    pub fn is_key(&self) -> bool {
        self.kind == JsonTokenKind::Key
    }
}

/// Every token of one text, sorted by span start, non-overlapping.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct JsonTokenMap {
    tokens: Vec<JsonToken>,
}

enum Frame {
    Object {
        path: String,
        open_token: usize,
        expect_key: bool,
        key: Option<String>,
        key_token: Option<usize>,
    },
    Array {
        path: String,
        open_token: usize,
        index: usize,
    },
}

impl Frame {
    fn open_token(&self) -> usize {
        match self {
            Frame::Object { open_token, .. } | Frame::Array { open_token, .. } => *open_token,
        }
    }
}

/// Path of the value about to be read under the innermost frame.
fn child_path(stack: &[Frame]) -> String {
    match stack.last() {
        None => "$".to_owned(),
        Some(Frame::Object { path, key, .. }) => match key {
            Some(k) => join_key(path, k),
            None => path.clone(),
        },
        Some(Frame::Array { path, index, .. }) => format!("{path}[{index}]"),
    }
}

fn join_key(base: &str, key: &str) -> String {
    let plain = !key.is_empty()
        && key
            .chars()
            .all(|c| c.is_alphanumeric() || c == '_' || c == '$')
        && !key.starts_with(|c: char| c.is_ascii_digit());
    if plain {
        format!("{base}.{key}")
    } else {
        let quoted = serde_json::to_string(key).unwrap_or_else(|_| format!("\"{key}\""));
        format!("{base}[{quoted}]")
    }
}

/// Byte just past the string starting with the quote at `start`, or `None` when unterminated.
fn scan_string(bytes: &[u8], start: usize) -> Option<usize> {
    let mut pos = start + 1;
    let mut escaped = false;
    while let Some(&b) = bytes.get(pos) {
        if escaped {
            escaped = false;
        } else if b == b'\\' {
            escaped = true;
        } else if b == b'"' {
            return Some(pos + 1);
        } else if b == b'\n' {
            return None;
        }
        pos += 1;
    }
    None
}

impl JsonTokenMap {
    /// Scans `text` once; returns an empty map for invalid or partial JSON.
    pub fn build(text: &str) -> Self {
        Self::scan(text).unwrap_or_default()
    }

    fn scan(text: &str) -> Option<Self> {
        let bytes = text.as_bytes();
        let mut tokens: Vec<JsonToken> = Vec::new();
        let mut stack: Vec<Frame> = Vec::new();
        let mut pos = 0usize;

        // After a value finishes, a key in the parent object now spans up to it.
        fn finish_value(stack: &mut [Frame], tokens: &mut [JsonToken], end: usize) {
            if let Some(Frame::Object { key_token, .. }) = stack.last_mut()
                && let Some(idx) = key_token.take()
                && let Some(tok) = tokens.get_mut(idx)
            {
                tok.value_end = end;
            }
        }

        while let Some(&b) = bytes.get(pos) {
            match b {
                b' ' | b'\t' | b'\r' | b'\n' => pos += 1,
                b'"' => {
                    let end = scan_string(bytes, pos)?;
                    let is_key = matches!(
                        stack.last(),
                        Some(Frame::Object {
                            expect_key: true,
                            ..
                        })
                    );
                    if is_key {
                        let name: String = serde_json::from_str(&text[pos..end]).ok()?;
                        let path = match stack.last() {
                            Some(Frame::Object { path, .. }) => join_key(path, &name),
                            _ => return None,
                        };
                        let idx = tokens.len();
                        tokens.push(JsonToken {
                            span: pos..end,
                            kind: JsonTokenKind::Key,
                            path,
                            value_end: end,
                        });
                        if let Some(Frame::Object {
                            expect_key,
                            key,
                            key_token,
                            ..
                        }) = stack.last_mut()
                        {
                            *expect_key = false;
                            *key = Some(name);
                            *key_token = Some(idx);
                        }
                    } else {
                        tokens.push(JsonToken {
                            span: pos..end,
                            kind: JsonTokenKind::String,
                            path: child_path(&stack),
                            value_end: end,
                        });
                        finish_value(&mut stack, &mut tokens, end);
                    }
                    pos = end;
                }
                b'{' | b'[' => {
                    let path = child_path(&stack);
                    let open_token = tokens.len();
                    let kind = if b == b'{' {
                        FoldKind::Object
                    } else {
                        FoldKind::Array
                    };
                    tokens.push(JsonToken {
                        span: pos..pos + 1,
                        kind: JsonTokenKind::Open(kind),
                        path: path.clone(),
                        value_end: pos + 1,
                    });
                    stack.push(match kind {
                        FoldKind::Object => Frame::Object {
                            path,
                            open_token,
                            expect_key: true,
                            key: None,
                            key_token: None,
                        },
                        FoldKind::Array => Frame::Array {
                            path,
                            open_token,
                            index: 0,
                        },
                    });
                    pos += 1;
                }
                b'}' | b']' => {
                    let frame = stack.pop()?;
                    let ok = matches!(
                        (&frame, b),
                        (Frame::Object { .. }, b'}') | (Frame::Array { .. }, b']')
                    );
                    if !ok {
                        return None;
                    }
                    let end = pos + 1;
                    if let Some(tok) = tokens.get_mut(frame.open_token()) {
                        tok.value_end = end;
                    }
                    finish_value(&mut stack, &mut tokens, end);
                    pos = end;
                }
                b',' => {
                    match stack.last_mut()? {
                        Frame::Object {
                            expect_key, key, ..
                        } => {
                            *expect_key = true;
                            *key = None;
                        }
                        Frame::Array { index, .. } => *index += 1,
                    }
                    pos += 1;
                }
                b':' => pos += 1,
                _ => {
                    let end = bytes[pos..]
                        .iter()
                        .position(|c| {
                            matches!(c, b',' | b'}' | b']' | b' ' | b'\t' | b'\r' | b'\n' | b':')
                        })
                        .map_or(bytes.len(), |off| pos + off);
                    let lit = text.get(pos..end)?;
                    let kind = match lit {
                        "true" | "false" => JsonTokenKind::Bool,
                        "null" => JsonTokenKind::Null,
                        _ if lit.parse::<f64>().is_ok() => JsonTokenKind::Number,
                        _ => return None,
                    };
                    tokens.push(JsonToken {
                        span: pos..end,
                        kind,
                        path: child_path(&stack),
                        value_end: end,
                    });
                    finish_value(&mut stack, &mut tokens, end);
                    pos = end;
                }
            }
        }
        if !stack.is_empty() {
            return None;
        }
        Some(Self { tokens })
    }

    pub fn tokens(&self) -> &[JsonToken] {
        &self.tokens
    }

    pub fn is_empty(&self) -> bool {
        self.tokens.is_empty()
    }

    /// The token whose span holds `byte`.
    pub fn token_at(&self, byte: usize) -> Option<&JsonToken> {
        let idx = self.tokens.partition_point(|t| t.span.end <= byte);
        self.tokens.get(idx).filter(|t| t.span.contains(&byte))
    }

    /// Tokens overlapping `range` (for drawing hover targets of one line).
    pub fn tokens_in(&self, range: Range<usize>) -> &[JsonToken] {
        let first = self.tokens.partition_point(|t| t.span.end <= range.start);
        let last = self.tokens.partition_point(|t| t.span.start < range.end);
        &self.tokens[first..last.max(first)]
    }
}

/// The text a click on `token` copies: a key or string without quotes (escapes decoded), a
/// number / bool / null literally, and an object or array pretty-printed.
pub fn copy_text(text: &str, token: &JsonToken) -> Option<String> {
    match token.kind {
        JsonTokenKind::Key | JsonTokenKind::String => {
            serde_json::from_str::<String>(text.get(token.span.clone())?).ok()
        }
        JsonTokenKind::Number | JsonTokenKind::Bool | JsonTokenKind::Null => {
            text.get(token.span.clone()).map(str::to_owned)
        }
        JsonTokenKind::Open(_) => {
            let raw = text.get(token.span.start..token.value_end)?;
            let value: serde_json::Value = serde_json::from_str(raw).ok()?;
            serde_json::to_string_pretty(&value).ok()
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pretty(raw: &str) -> String {
        let v: serde_json::Value = serde_json::from_str(raw).unwrap();
        serde_json::to_string_pretty(&v).unwrap()
    }

    fn at<'a>(map: &'a JsonTokenMap, text: &str, needle: &str) -> &'a JsonToken {
        let pos = text.find(needle).unwrap();
        map.token_at(pos).unwrap()
    }

    #[test]
    fn keys_and_values_have_distinct_spans() {
        let text = pretty(r#"{"code":200,"message":"","ok":true,"none":null}"#);
        let map = JsonTokenMap::build(&text);
        let key = at(&map, &text, "\"code\"");
        assert_eq!(key.kind, JsonTokenKind::Key);
        assert_eq!(&text[key.span.clone()], "\"code\"");
        assert_eq!(copy_text(&text, key).as_deref(), Some("code"));
        assert_eq!(key.path, "$.code");

        let num = at(&map, &text, "200");
        assert_eq!(num.kind, JsonTokenKind::Number);
        assert_eq!(copy_text(&text, num).as_deref(), Some("200"));
        assert_eq!(num.path, "$.code");
        // The key reaches past its value once the value is read.
        assert_eq!(key.value_end, num.span.end);

        let empty = at(&map, &text, "\"\"");
        assert_eq!(empty.kind, JsonTokenKind::String);
        assert_eq!(copy_text(&text, empty).as_deref(), Some(""));

        assert_eq!(
            copy_text(&text, at(&map, &text, "true")).as_deref(),
            Some("true")
        );
        let null = at(&map, &text, "null");
        assert_eq!(null.kind, JsonTokenKind::Null);
        assert_eq!(copy_text(&text, null).as_deref(), Some("null"));

        // Whitespace, colons and commas are not clickable.
        let colon = text.find(':').unwrap();
        assert!(map.token_at(colon).is_none());
        assert!(map.token_at(colon + 1).is_none());
    }

    #[test]
    fn escaped_strings_copy_decoded() {
        let text = pretty(r#"{"say \"hi\"":"a\\b\"c\nline","tab":"\t"}"#);
        let map = JsonTokenMap::build(&text);
        let key = map.tokens().iter().find(|t| t.is_key()).unwrap();
        assert_eq!(copy_text(&text, key).as_deref(), Some("say \"hi\""));
        assert_eq!(key.path, r#"$["say \"hi\""]"#);
        let val = map
            .tokens()
            .iter()
            .find(|t| t.kind == JsonTokenKind::String)
            .unwrap();
        assert_eq!(copy_text(&text, val).as_deref(), Some("a\\b\"c\nline"));
        // A click on the escaped quote inside the string still hits the string.
        let inner = text.find("\\\"c").unwrap();
        assert_eq!(map.token_at(inner), Some(val));
    }

    #[test]
    fn unicode_keys_and_values() {
        let text = pretty(r#"{"组织":"测试1号","emoji":"😀","esc":"\u6d4b"}"#);
        let map = JsonTokenMap::build(&text);
        let key = at(&map, &text, "\"组织\"");
        assert_eq!(copy_text(&text, key).as_deref(), Some("组织"));
        assert_eq!(key.path, "$.组织");
        let val = at(&map, &text, "测试");
        assert_eq!(copy_text(&text, val).as_deref(), Some("测试1号"));
        // A byte in the middle of a multibyte char still resolves to its token.
        let mid = text.find("测试").unwrap() + 1;
        assert_eq!(map.token_at(mid), Some(val));
        assert_eq!(
            copy_text(&text, at(&map, &text, "😀")).as_deref(),
            Some("😀")
        );
    }

    #[test]
    fn nested_paths_and_brackets() {
        let raw = r#"{"account":{"userId":294,"tags":["a",{"x":-1.5e3}]},"list":[[1,2],[]]}"#;
        let text = pretty(raw);
        let map = JsonTokenMap::build(&text);
        assert_eq!(at(&map, &text, "\"userId\"").path, "$.account.userId");
        assert_eq!(at(&map, &text, "294").path, "$.account.userId");
        assert_eq!(at(&map, &text, "\"a\"").path, "$.account.tags[0]");
        assert_eq!(at(&map, &text, "\"x\"").path, "$.account.tags[1].x");
        // serde prints -1.5e3 as -1500.0.
        let num = at(&map, &text, "-1500.0");
        assert_eq!(num.kind, JsonTokenKind::Number);
        assert_eq!(num.path, "$.account.tags[1].x");
        let compact = r#"{"x":-1.5e3,"y":[true]}"#;
        let raw_map = JsonTokenMap::build(compact);
        let exp = at(&raw_map, compact, "-1.5e3");
        assert_eq!(exp.kind, JsonTokenKind::Number);
        assert_eq!(copy_text(compact, exp).as_deref(), Some("-1.5e3"));
        assert_eq!(at(&raw_map, compact, "true").path, "$.y[0]");

        let root = map.token_at(0).unwrap();
        assert_eq!(root.kind, JsonTokenKind::Open(FoldKind::Object));
        assert_eq!(root.path, "$");
        assert_eq!(root.value_end, text.len());
        assert_eq!(copy_text(&text, root).as_deref(), Some(text.as_str()));

        let account_open = text.find("\"account\": {").unwrap() + "\"account\": ".len();
        let account = map.token_at(account_open).unwrap();
        assert_eq!(account.kind, JsonTokenKind::Open(FoldKind::Object));
        assert_eq!(account.path, "$.account");
        let copied = copy_text(&text, account).unwrap();
        let expected = pretty(r#"{"userId":294,"tags":["a",{"x":-1.5e3}]}"#);
        assert_eq!(copied, expected);

        let list_open = text.find("\"list\": [").unwrap() + "\"list\": ".len();
        let list = map.token_at(list_open).unwrap();
        assert_eq!(list.kind, JsonTokenKind::Open(FoldKind::Array));
        let inner = map.token_at(list_open + text[list_open + 1..].find('[').unwrap() + 1);
        assert_eq!(inner.map(|t| t.path.as_str()), Some("$.list[0]"));
        let empty_arr = text.rfind("[]").unwrap();
        let empty = map.token_at(empty_arr).unwrap();
        assert_eq!(empty.path, "$.list[1]");
        assert_eq!(copy_text(&text, empty).as_deref(), Some("[]"));
    }

    #[test]
    fn tokens_in_returns_line_tokens_only() {
        let text = pretty(r#"{"a":1,"b":"two"}"#);
        let map = JsonTokenMap::build(&text);
        let line_start = text.find("\"b\"").unwrap();
        let line_end = text[line_start..].find('\n').unwrap() + line_start;
        let line: Vec<_> = map
            .tokens_in(line_start..line_end)
            .iter()
            .map(|t| &text[t.span.clone()])
            .collect();
        assert_eq!(line, vec!["\"b\"", "\"two\""]);
    }

    #[test]
    fn malformed_input_is_empty() {
        for bad in ["{\"a\":", "{\"a\":1]", "[1,2", "{\"a\":nope}", "\"open"] {
            assert!(JsonTokenMap::build(bad).is_empty(), "{bad}");
        }
        let scalar = JsonTokenMap::build("42");
        assert_eq!(scalar.tokens().len(), 1);
        assert_eq!(scalar.tokens()[0].path, "$");
    }
}
