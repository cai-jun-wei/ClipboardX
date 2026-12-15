#![forbid(unsafe_code)]

//! Single Source of Truth (SSOT) contract layer for ClipboardX.
//!
//! Centralizes domain models, strongly typed newtype IDs, theme semantic tokens,
//! pixel layout constants, shortcut actions, application settings, standardized
//! domain errors, and multi-backend port traits.

pub mod clip;
pub mod error;
pub mod ports;
pub mod release_notes;
pub mod settings;
pub mod shortcuts;
pub mod theme;

pub use clip::*;
pub use error::*;
pub use ports::*;
pub use release_notes::{
    FULL_CHANGELOG_LABEL_ZH, NoteBlock, NoteSpan, StyledLine, StyledRange, notes_plain_text,
    parse_inline, parse_release_notes, spans_plain_text, styled_line,
};
pub use settings::*;
pub use shortcuts::*;
pub use theme::*;
