//! `.cbx` interop with the Android app (`android/core/.../CbxArchive.kt`).
//!
//! * `imports_archives_written_by_android` imports the archives the Android JVM tests write
//!   (committed under `android/core/src/test/resources/cbx/`) into a desktop store.
//! * `write_desktop_fixtures_for_android` (ignored) regenerates the desktop-made archives the
//!   Android tests import: `cargo test -p clipboardx-core --test android_cbx_interop -- --ignored`.

use std::fs;
use std::path::PathBuf;
use std::sync::Arc;

use clipboardx_core::{CbxArchive, ClipboardService, VaultService};
use clipboardx_model::{
    AppConfig, CapturedClipboardEvent, ClipKind, ClipboardPayload, FilterTab, SecretStore,
    StorageError, VaultEntryDraft,
};
use clipboardx_storage::{BlobStore, HistoryStore, VaultStore};
use zeroize::Zeroizing;

const KEY_HEX: &str = "0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20";

/// 4x3 RGBA PNG used as the image clip on both sides.
const TINY_PNG: [u8; 75] = [
    0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44, 0x52,
    0x00, 0x00, 0x00, 0x04, 0x00, 0x00, 0x00, 0x03, 0x08, 0x06, 0x00, 0x00, 0x00, 0xb4, 0xf4, 0xae,
    0xc6, 0x00, 0x00, 0x00, 0x12, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9c, 0x63, 0x90, 0x5b, 0x70, 0xe7,
    0x3f, 0x32, 0x66, 0x20, 0x28, 0x00, 0x00, 0x0a, 0x08, 0x1f, 0x2d, 0xcb, 0x11, 0x0b, 0xc4, 0x00,
    0x00, 0x00, 0x00, 0x49, 0x45, 0x4e, 0x44, 0xae, 0x42, 0x60, 0x82,
];

struct StubSecretStore;

impl SecretStore for StubSecretStore {
    fn get_or_create_master_key(&self) -> Result<Zeroizing<Vec<u8>>, StorageError> {
        Ok(Zeroizing::new(vec![0x11; 32]))
    }

    fn save_vault_trusted_dek(&self, _: &[u8]) -> Result<(), StorageError> {
        Ok(())
    }

    fn load_vault_trusted_dek(&self) -> Result<Option<Zeroizing<Vec<u8>>>, StorageError> {
        Ok(None)
    }

    fn clear_vault_trusted_dek(&self) -> Result<(), StorageError> {
        Ok(())
    }
}

fn fixture_dir() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("..")
        .join("..")
        .join("android")
        .join("core")
        .join("src")
        .join("test")
        .join("resources")
        .join("cbx")
}

fn temp_dir(name: &str) -> Result<PathBuf, std::io::Error> {
    let dir = std::env::temp_dir().join(format!(
        "clipboardx_android_interop_{}_{name}",
        std::process::id()
    ));
    if dir.exists() {
        fs::remove_dir_all(&dir)?;
    }
    fs::create_dir_all(&dir)?;
    Ok(dir)
}

fn open_store(dir: &std::path::Path) -> Result<(HistoryStore, VaultService), String> {
    let blobs =
        BlobStore::new(dir.join("blobs"), Zeroizing::new([0x22; 32])).map_err(|e| e.to_string())?;
    let history =
        HistoryStore::open(&dir.join("history.db"), KEY_HEX, blobs).map_err(|e| e.to_string())?;
    let vault = VaultService::new(
        VaultStore::new(dir.join("vault.db")),
        Arc::new(StubSecretStore),
    );
    vault
        .init_with_passphrase(b"vault-pass", false)
        .map_err(|e| e.to_string())?;
    Ok((history, vault))
}

fn text_event(text: &str, at: i64) -> CapturedClipboardEvent {
    CapturedClipboardEvent {
        payload: ClipboardPayload::Text {
            plain: text.to_owned(),
        },
        source_app_name: Some("Desktop".to_owned()),
        source_app_id: None,
        captured_at_ms: at,
    }
}

#[test]
fn imports_archives_written_by_android() {
    let cases: [(&str, Option<&[u8]>); 2] = [
        ("android-plain.cbx", None),
        ("android-encrypted.cbx", Some(b"android-pass-2026")),
    ];
    for (name, pass) in cases {
        let path = fixture_dir().join(name);
        assert!(path.exists(), "missing Android fixture {}", path.display());
        let dir = temp_dir(name).unwrap();
        let (history, vault) = open_store(&dir).unwrap();

        if pass.is_some() {
            assert!(CbxArchive::import_from_path(&path, &history, Some(&vault), None).is_err());
        }
        let stats = CbxArchive::import_from_path(&path, &history, Some(&vault), pass).unwrap();
        assert_eq!(stats.encrypted, pass.is_some(), "{name}");
        assert_eq!(stats.history_imported, 5, "{name}");
        assert_eq!(stats.groups_created, 1, "{name}");
        assert_eq!(stats.vault_imported, 1, "{name}");

        let svc = ClipboardService::new(history.clone());

        // Favorites, alias and group survive; pinyin is rebuilt on import so `jtb` matches.
        let favs = svc
            .query_summaries(FilterTab::Favorites, None, "", 10)
            .unwrap();
        assert_eq!(favs.len(), 1, "{name}");
        assert_eq!(favs[0].alias, "安卓备注");
        assert!(favs[0].group_id.is_some());
        let py = svc
            .query_summaries(FilterTab::All, None, "jtb", 10)
            .unwrap();
        assert!(
            py.iter().any(|s| s.preview_text.contains("剪贴板")),
            "{name}"
        );

        // Smart subtypes the Android inspector assigned match the desktop's.
        let colors = svc.query_summaries(FilterTab::Color, None, "", 10).unwrap();
        assert_eq!(colors.len(), 1, "{name}");
        let code = svc.query_summaries(FilterTab::Code, None, "", 10).unwrap();
        assert_eq!(code.len(), 1, "{name}");

        // The pinned item is pinned on the desktop too.
        let all = svc.query_summaries(FilterTab::All, None, "", 10).unwrap();
        assert!(all[0].is_pinned(), "{name}");

        // The image blob is restored and pastes back as an image.
        let images = svc.query_summaries(FilterTab::Image, None, "", 10).unwrap();
        assert_eq!(images.len(), 1, "{name}");
        match svc.load_payload_for_paste(images[0].id, false).unwrap() {
            ClipboardPayload::Image {
                png_bytes,
                width,
                height,
            } => {
                assert_eq!(png_bytes, TINY_PNG.to_vec());
                assert_eq!((width, height), (4, 3));
            }
            other => panic!("expected image payload, got {other:?}"),
        }
        assert_eq!(images[0].kind, ClipKind::Image);

        let entries = vault.list_entries("GitHub", 10).unwrap();
        assert_eq!(entries.len(), 1, "{name}");
        assert_eq!(entries[0].username, "octo@example.com");
        assert_eq!(entries[0].password, "Andr0id!Vault#42");

        // Importing again only skips duplicates.
        let again = CbxArchive::import_from_path(&path, &history, Some(&vault), pass).unwrap();
        assert_eq!(again.history_imported, 0);
        assert_eq!(again.history_skipped_duplicates, 5);
        assert_eq!(again.vault_imported, 0);

        let _ = fs::remove_dir_all(&dir);
    }
}

#[test]
#[ignore = "regenerates the desktop-made .cbx fixtures used by the Android tests"]
fn write_desktop_fixtures_for_android() {
    let dir = temp_dir("writer").unwrap();
    let (history, vault) = open_store(&dir).unwrap();
    let svc = ClipboardService::new(history.clone());
    let cfg = AppConfig::default();

    let gid = svc.create_group("工作").unwrap();
    let zh = svc
        .ingest_event(text_event("跨平台离线剪贴板", 1_700_000_000_000), &cfg)
        .unwrap()
        .unwrap();
    svc.update_alias(zh, "中文备注").unwrap();
    let json = svc
        .ingest_event(text_event("{\"ok\":true}", 1_700_000_001_000), &cfg)
        .unwrap()
        .unwrap();
    svc.toggle_favorite(json).unwrap();
    svc.assign_group(json, Some(gid)).unwrap();
    let color = svc
        .ingest_event(text_event("#3b82f6", 1_700_000_002_000), &cfg)
        .unwrap()
        .unwrap();
    svc.ingest_event(
        text_event("https://example.com/a?utm_source=x&id=7", 1_700_000_003_000),
        &cfg,
    )
    .unwrap();
    svc.ingest_event(
        CapturedClipboardEvent {
            payload: ClipboardPayload::RichText {
                plain: "Bold text".to_owned(),
                html: Some("<b>Bold text</b>".to_owned()),
                rtf: None,
            },
            source_app_name: Some("Word".to_owned()),
            source_app_id: None,
            captured_at_ms: 1_700_000_004_000,
        },
        &cfg,
    )
    .unwrap();
    svc.ingest_event(
        CapturedClipboardEvent {
            payload: ClipboardPayload::Image {
                png_bytes: TINY_PNG.to_vec(),
                width: 4,
                height: 3,
            },
            source_app_name: Some("Snipping Tool".to_owned()),
            source_app_id: None,
            captured_at_ms: 1_700_000_005_000,
        },
        &cfg,
    )
    .unwrap();
    svc.ingest_event(
        CapturedClipboardEvent {
            payload: ClipboardPayload::Files {
                paths: vec!["C:\\Users\\me\\report.pdf".to_owned()],
            },
            source_app_name: Some("Explorer".to_owned()),
            source_app_id: None,
            captured_at_ms: 1_700_000_006_000,
        },
        &cfg,
    )
    .unwrap();
    svc.pin_item(color).unwrap();
    svc.pin_item(json).unwrap();

    vault
        .create_entry(&VaultEntryDraft {
            title: "Gitea 内网".to_owned(),
            username: "dev@corp.local".to_owned(),
            password: "Desk!Vault#2026".to_owned(),
            note: "desktop note".to_owned(),
            auto_submit: true,
        })
        .unwrap();

    let out = fixture_dir();
    fs::create_dir_all(&out).unwrap();
    let plain =
        CbxArchive::export_to_path(&out.join("desktop-plain.cbx"), &history, Some(&vault), None)
            .unwrap();
    assert_eq!(plain.history_exported, 7);
    let enc = CbxArchive::export_to_path(
        &out.join("desktop-encrypted.cbx"),
        &history,
        Some(&vault),
        Some(b"desktop-pass-2026"),
    )
    .unwrap();
    assert!(enc.encrypted);
    let _ = fs::remove_dir_all(&dir);
}
