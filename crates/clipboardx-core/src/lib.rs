#![forbid(unsafe_code)]

//! Pure business domain engine for ClipboardX:
//! - Standard OS data/config directory resolution (zero extra dependencies)
//! - TOML configuration management
//! - Smart subtype detection & pinyin indexing
//! - Clipboard ingestion, deduplication, and payload reconstruction

pub mod archive;
pub mod config;
pub mod image_export;
pub mod inspector;
pub mod json_fold;
pub mod json_tokens;
pub mod paths;
pub mod pinyin_index;
pub mod search;
pub mod service;
pub mod text_select;
pub mod vault_service;

pub use archive::{CbxArchive, CbxExportStats, CbxImportStats};
pub use config::ConfigStore;
pub use paths::AppPaths;
pub use service::ClipboardService;
pub use vault_service::VaultService;
