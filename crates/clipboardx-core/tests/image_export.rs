use std::fs;

use clipboardx_core::ClipboardService;
use clipboardx_model::{AppConfig, CapturedClipboardEvent, ClipboardPayload};
use clipboardx_storage::{BlobStore, HistoryStore};
use zeroize::Zeroizing;

type TestResult<T = ()> = Result<T, Box<dyn std::error::Error>>;

fn make_service(name: &str) -> TestResult<(std::path::PathBuf, ClipboardService)> {
    let dir = std::env::temp_dir().join(format!(
        "clipboardx_image_export_svc_{}_{name}",
        std::process::id()
    ));
    if dir.exists() {
        fs::remove_dir_all(&dir)?;
    }
    fs::create_dir_all(&dir)?;
    let key_hex = "0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20";
    let blobs = BlobStore::new(dir.join("blobs"), Zeroizing::new([0x33; 32]))?;
    let store = HistoryStore::open(&dir.join("history.db"), key_hex, blobs)?;
    Ok((dir, ClipboardService::new(store)))
}

fn event(payload: ClipboardPayload, at: i64) -> CapturedClipboardEvent {
    CapturedClipboardEvent {
        payload,
        source_app_name: None,
        source_app_id: None,
        captured_at_ms: at,
    }
}

#[test]
fn image_clip_exports_plain_png_at_stable_absolute_path() -> TestResult {
    let (dir, svc) = make_service("png")?;
    let cfg = AppConfig::default();
    let png = b"\x89PNG\r\n\x1a\nfake-image-bytes".to_vec();
    let Some(id) = svc.ingest_event(
        event(
            ClipboardPayload::Image {
                png_bytes: png.clone(),
                width: 4,
                height: 3,
            },
            1_000,
        ),
        &cfg,
    )?
    else {
        return Err("image not ingested".into());
    };

    let exports = dir.join("image-cache");
    let path = svc.export_image_file(id, &exports)?;
    assert!(path.starts_with(&exports));
    assert_eq!(path.extension().and_then(|e| e.to_str()), Some("png"));
    // The cached copy is the decrypted PNG, not the encrypted blob.
    assert_eq!(fs::read(&path)?, png);

    // Second preview reuses the same file.
    assert_eq!(svc.export_image_file(id, &exports)?, path);
    assert_eq!(fs::read_dir(&exports)?.count(), 1);

    // Text clips have no image file.
    let Some(text_id) = svc.ingest_event(
        event(
            ClipboardPayload::Text {
                plain: "hello".to_owned(),
            },
            2_000,
        ),
        &cfg,
    )?
    else {
        return Err("text not ingested".into());
    };
    assert!(svc.export_image_file(text_id, &exports).is_err());

    // The database stays locked on Windows while the service is alive.
    drop(svc);
    let _ = fs::remove_dir_all(&dir);
    Ok(())
}
