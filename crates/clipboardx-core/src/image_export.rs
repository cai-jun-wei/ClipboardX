//! Plain PNG copies of image clips, so an image item has a real absolute path on disk.
//!
//! Image blobs are stored encrypted, so the stored blob itself is not a usable image file.
//! When an image clip is previewed, its PNG is written once to `image-cache/<hash16>.png`
//! under the data directory, named by the first 16 hex digits of the clip's SHA-256, so the
//! same image copied twice shares one file and the shown path stays short. The directory is a cache and is emptied on every start.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};

/// Hex digits of the content hash kept in the file name (64 bits, collision-safe here).
const FILE_HASH_CHARS: usize = 16;

/// Absolute path of the cached PNG for an image whose SHA-256 is `content_hash`.
///
/// Returns `None` for anything that is not a 64-char lowercase or uppercase hex digest, so a
/// corrupt hash can never escape the cache directory.
pub fn image_export_path(dir: &Path, content_hash: &str) -> Option<PathBuf> {
    let valid = content_hash.len() == 64 && content_hash.bytes().all(|b| b.is_ascii_hexdigit());
    valid.then(|| {
        let short = content_hash[..FILE_HASH_CHARS].to_ascii_lowercase();
        dir.join(format!("{short}.png"))
    })
}

/// Writes `png_bytes` to the image's cache path unless an identical-size copy is already
/// there, and returns that path. The write goes through a temp file and a rename so a half
/// written PNG is never visible under the final name.
pub fn write_image_export(dir: &Path, content_hash: &str, png_bytes: &[u8]) -> io::Result<PathBuf> {
    let path = image_export_path(dir, content_hash)
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "invalid content hash"))?;
    if fs::metadata(&path).is_ok_and(|m| m.is_file() && m.len() == png_bytes.len() as u64) {
        return Ok(path);
    }
    fs::create_dir_all(dir)?;
    let tmp = path.with_extension("png.tmp");
    fs::write(&tmp, png_bytes)?;
    if let Err(err) = fs::rename(&tmp, &path) {
        let _ = fs::remove_file(&tmp);
        return Err(err);
    }
    Ok(path)
}

/// Removes every cached PNG; called on start so decrypted copies do not pile up.
pub fn purge_image_exports(dir: &Path) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        let is_ours = path
            .extension()
            .and_then(|e| e.to_str())
            .is_some_and(|e| e == "png" || e == "tmp");
        if is_ours && path.is_file() {
            let _ = fs::remove_file(&path);
        }
    }
}

/// Shortens `text` to at most `max_chars` characters by replacing its middle with `…`, so
/// both the drive/root and the file name of a long path stay readable.
pub fn ellipsize_middle(text: &str, max_chars: usize) -> String {
    let count = text.chars().count();
    if count <= max_chars {
        return text.to_owned();
    }
    if max_chars <= 1 {
        return "…".to_owned();
    }
    let keep = max_chars - 1;
    let tail = keep / 2 + keep % 2;
    let head = keep - tail;
    let mut out: String = text.chars().take(head).collect();
    out.push('…');
    out.extend(text.chars().skip(count - tail));
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    const HASH: &str = "ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12ab12";

    fn temp_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "clipboardx_image_export_{}_{name}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&dir);
        dir
    }

    #[test]
    fn export_path_is_hash_named_and_rejects_bad_hashes() {
        let dir = Path::new("/data/image-cache");
        let upper = HASH.to_ascii_uppercase();
        assert_eq!(
            image_export_path(dir, &upper),
            Some(dir.join("ab12ab12ab12ab12.png"))
        );
        assert_eq!(image_export_path(dir, "../../etc/passwd"), None);
        assert_eq!(image_export_path(dir, ""), None);
        assert_eq!(image_export_path(dir, &HASH[..63]), None);
    }

    #[test]
    fn write_dedupes_by_hash_and_purge_clears() {
        let dir = temp_dir("dedupe");
        let first = write_image_export(&dir, HASH, b"png-bytes").unwrap();
        assert!(first.starts_with(&dir));
        assert_eq!(fs::read(&first).unwrap(), b"png-bytes");

        let modified = fs::metadata(&first).unwrap().modified().unwrap();
        let second = write_image_export(&dir, HASH, b"png-bytes").unwrap();
        assert_eq!(first, second);
        assert_eq!(fs::metadata(&second).unwrap().modified().unwrap(), modified);
        assert_eq!(fs::read_dir(&dir).unwrap().count(), 1);

        purge_image_exports(&dir);
        assert!(!first.exists());
        purge_image_exports(&dir.join("missing"));
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn write_replaces_a_truncated_copy() {
        let dir = temp_dir("truncated");
        fs::create_dir_all(&dir).unwrap();
        let path = image_export_path(&dir, HASH).unwrap();
        fs::write(&path, b"png").unwrap();
        write_image_export(&dir, HASH, b"png-full").unwrap();
        assert_eq!(fs::read(&path).unwrap(), b"png-full");
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn middle_ellipsis_keeps_both_ends() {
        let path = r"C:\Users\cai\AppData\Local\ClipboardX\image-cache\abcdef.png";
        let short = ellipsize_middle(path, 24);
        assert_eq!(short.chars().count(), 24);
        assert!(short.starts_with(r"C:\Users\c"));
        assert!(short.ends_with("abcdef.png"));
        assert!(short.contains('…'));
        assert_eq!(ellipsize_middle("short", 24), "short");
        assert_eq!(ellipsize_middle("中文路径很长很长", 5), "中文…很长");
        assert_eq!(ellipsize_middle("abc", 1), "…");
    }
}
