//! Renders parsed Markdown release notes (`clipboardx_model::NoteBlock`) in the About → update
//! card: section headings, nested bullets, bold / italic / strike, monospace inline code and
//! clickable links that open the browser.

use clipboardx_model::{NoteBlock, NoteSpan, styled_line};
use clipboardx_platform::open_external_url;
use gpui_kit::{
    AnyElement, FontStyle, HighlightStyle, InteractiveText, SharedString, StrikethroughStyle,
    StyledText, UnderlineStyle, div, prelude::*, px,
};

use crate::{
    icons::was_blind_drag_consumed,
    theme::{ThemePalette, mono_font_family, ui_weight_bold},
};

/// Left indent per nested list level.
const INDENT_PER_LEVEL: f32 = 12.0;

/// Builds one element per block. Body text uses the normal weight; only headings and `**bold**`
/// spans are bold.
pub(super) fn release_note_elements(
    blocks: &[NoteBlock],
    palette: &ThemePalette,
) -> Vec<AnyElement> {
    blocks
        .iter()
        .enumerate()
        .map(|(ix, block)| render_block(ix, block, palette))
        .collect()
}

fn render_block(ix: usize, block: &NoteBlock, palette: &ThemePalette) -> AnyElement {
    match block {
        NoteBlock::Heading { level, spans } => div()
            .w_full()
            .when(ix > 0, |el| el.pt(px(4.0)))
            .text_size(crate::theme::fs(if *level <= 2 { 11.0 } else { 10.5 }))
            .line_height(crate::theme::fs(15.0))
            .font_weight(ui_weight_bold())
            .text_color(palette.text_primary)
            .child(rich_text(ix, spans, palette))
            .into_any_element(),
        NoteBlock::ListItem {
            depth,
            marker,
            spans,
        } => {
            let indent = INDENT_PER_LEVEL * (*depth).min(6) as f32;
            let bullet: AnyElement = match marker {
                Some(m) => div()
                    .flex_shrink_0()
                    .min_w(px(12.0))
                    .text_size(crate::theme::fs(10.0))
                    .line_height(crate::theme::fs(14.5))
                    .text_color(palette.text_muted)
                    .child(m.clone())
                    .into_any_element(),
                None => div()
                    .pt(px(5.0))
                    .flex_shrink_0()
                    .child(if *depth == 0 {
                        div()
                            .size(px(4.0))
                            .rounded(px(999.0))
                            .bg(palette.accent_green)
                    } else {
                        // Nested levels: a smaller hollow dot.
                        div()
                            .mt(px(0.5))
                            .size(px(4.0))
                            .rounded(px(999.0))
                            .border_1()
                            .border_color(palette.text_muted)
                    })
                    .into_any_element(),
            };
            div()
                .w_full()
                .pl(px(indent))
                .flex()
                .items_start()
                .gap(px(6.0))
                .child(bullet)
                .child(
                    div()
                        .flex_1()
                        .min_w_0()
                        .text_size(crate::theme::fs(10.0))
                        .line_height(crate::theme::fs(14.5))
                        .text_color(palette.text_secondary)
                        .child(rich_text(ix, spans, palette)),
                )
                .into_any_element()
        }
        NoteBlock::Paragraph { spans } => div()
            .w_full()
            .text_size(crate::theme::fs(10.0))
            .line_height(crate::theme::fs(14.5))
            .text_color(palette.text_secondary)
            .child(rich_text(ix, spans, palette))
            .into_any_element(),
        NoteBlock::Quote { spans } => div()
            .w_full()
            .pl(px(8.0))
            .border_l_2()
            .border_color(palette.text_muted)
            .text_size(crate::theme::fs(10.0))
            .line_height(crate::theme::fs(14.5))
            .text_color(palette.text_muted)
            .child(rich_text(ix, spans, palette))
            .into_any_element(),
        NoteBlock::CodeBlock { text } => div()
            .w_full()
            .rounded(px(6.0))
            .bg(palette.bg_elevated)
            .px(px(8.0))
            .py(px(6.0))
            .font_family(mono_font_family())
            .text_size(crate::theme::fs(9.5))
            .line_height(crate::theme::fs(13.5))
            .text_color(palette.text_primary)
            .child(text.clone())
            .into_any_element(),
        NoteBlock::Rule => div()
            .w_full()
            .h(px(1.0))
            .my(px(2.0))
            .bg(palette.bg_hover)
            .into_any_element(),
    }
}

/// One `StyledText` for the spans of a block, with highlight runs for inline styles, monospace
/// font overrides for code, and click targets for links.
fn rich_text(ix: usize, spans: &[NoteSpan], palette: &ThemePalette) -> AnyElement {
    let line = styled_line(spans);
    let mut highlights = Vec::with_capacity(line.styles.len());
    let mut mono = Vec::new();
    for s in &line.styles {
        let mut h = HighlightStyle::default();
        if s.bold {
            h.font_weight = Some(ui_weight_bold());
            h.color = Some(palette.text_primary);
        }
        if s.italic {
            h.font_style = Some(FontStyle::Italic);
        }
        if s.strike {
            h.strikethrough = Some(StrikethroughStyle {
                thickness: px(1.0),
                color: Some(palette.text_muted),
            });
        }
        if s.code {
            h.background_color = Some(palette.bg_elevated);
            h.color = Some(palette.text_primary);
            mono.push((s.range.clone(), SharedString::from(mono_font_family())));
        }
        if s.url.is_some() {
            h.color = Some(palette.accent_blue);
            h.underline = Some(UnderlineStyle {
                thickness: px(1.0),
                color: Some(palette.accent_blue),
                wavy: false,
            });
        }
        highlights.push((s.range.clone(), h));
    }

    let links = line.links();
    let mut text = StyledText::new(line.text).with_highlights(highlights);
    if !mono.is_empty() {
        text = text.with_font_family_overrides(mono);
    }
    if links.is_empty() {
        return text.into_any_element();
    }

    let ranges = links.iter().map(|(r, _)| r.clone()).collect();
    let urls: Vec<String> = links.into_iter().map(|(_, u)| u).collect();
    InteractiveText::new(("release-note-text", ix), text)
        .on_click(ranges, move |link_ix, _, _| {
            if was_blind_drag_consumed() {
                return;
            }
            if let Some(url) = urls.get(link_ix) {
                let _ = open_external_url(url);
            }
        })
        .into_any_element()
}
