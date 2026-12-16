#![forbid(unsafe_code)]
//! Opt-in multi-device clipboard sync through a self-hosted Cloudflare relay.
//!
//! Devices that share a pairing code share one history. Uploads go over plain HTTPS;
//! new items arrive over a WebSocket the relay pushes to. There is no account and no
//! payload encryption: the pairing code is the only credential, as the user asked for
//! the simplest possible setup.

use std::collections::VecDeque;
use std::collections::hash_map::DefaultHasher;
use std::hash::{Hash, Hasher};
use std::io::{Cursor, ErrorKind};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use clipboardx_model::{ClipboardPayload, normalize_pair_code};
use reqwest::Url;
use serde::Deserialize;
use tungstenite::Message;

mod proxy;

const HTTP_TIMEOUT: Duration = Duration::from_secs(20);
const SOCKET_POLL: Duration = Duration::from_millis(800);
const PING_EVERY: Duration = Duration::from_secs(30);
/// Poll interval when the WebSocket cannot get through and we fall back to HTTP.
const POLL_EVERY: Duration = Duration::from_secs(2);
/// How long to stay on HTTP polling before trying the WebSocket again.
const POLL_MODE_FOR: Duration = Duration::from_secs(300);
/// WebSocket failures in a row before falling back to polling.
const WS_FAILS_BEFORE_POLL: u32 = 2;
const MAX_UPLOAD_IMAGE_BYTES: usize = 10 * 1024 * 1024;
const MAX_UPLOAD_TEXT_BYTES: usize = 256 * 1024;
const ECHO_WINDOW: Duration = Duration::from_secs(8);
/// How long after writing a received image a clipboard read of the same size counts as
/// reading that write back. Covers slow clipboard reads of large (long) screenshots.
const READBACK_WINDOW: Duration = Duration::from_secs(6);

#[derive(Debug, thiserror::Error)]
pub enum SyncError {
    #[error("服务器地址无效：{0}")]
    BadUrl(String),
    #[error("网络错误：{0}")]
    Http(String),
    #[error("服务器返回 {status}：{body}")]
    Status { status: u16, body: String },
    #[error("图片解码失败：{0}")]
    Image(String),
    #[error("连接失败：{0}")]
    Socket(String),
}

/// What the background connection is doing right now, for the settings page.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub enum SyncStatus {
    #[default]
    Stopped,
    Connecting,
    Connected,
    Error(String),
}

/// Connection parameters taken from `SyncSettings`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncParams {
    pub server_url: String,
    pub pair_code: String,
    pub device_id: String,
    pub device_name: String,
    pub send_images: bool,
}

/// An item another device sent, ready to ingest or write to the clipboard.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RemoteClip {
    pub payload: ClipboardPayload,
    pub device_name: String,
    pub created_at_ms: i64,
}

pub type RemoteHandler = Box<dyn Fn(RemoteClip) + Send + Sync + 'static>;
/// Called whenever the connection status changes, so the UI can refresh.
pub type StatusHandler = Box<dyn Fn() + Send + Sync + 'static>;

struct StatusCell {
    value: Mutex<SyncStatus>,
    on_change: StatusHandler,
}

impl StatusCell {
    fn get(&self) -> SyncStatus {
        self.value
            .lock()
            .map(|s| s.clone())
            .unwrap_or(SyncStatus::Stopped)
    }

    fn set(&self, next: SyncStatus) {
        let changed = match self.value.lock() {
            Ok(mut s) if *s != next => {
                *s = next;
                true
            }
            _ => false,
        };
        if changed {
            (self.on_change)();
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
struct WireItem {
    id: i64,
    kind: String,
    text: Option<String>,
    device: String,
    #[serde(default)]
    device_name: String,
    created_at: i64,
}

#[derive(Debug, Deserialize)]
struct WireList {
    items: Vec<WireItem>,
}

#[derive(Debug, Deserialize)]
struct WirePush {
    #[serde(rename = "type")]
    kind: String,
    item: Option<WireItem>,
}

#[derive(Debug, Deserialize)]
struct WirePair {
    code: String,
}

/// Thin blocking HTTP client for the relay API.
#[derive(Clone)]
struct Api {
    http: reqwest::blocking::Client,
    room: Url,
}

fn base_url(server_url: &str) -> Result<Url, SyncError> {
    let trimmed = server_url.trim().trim_end_matches('/');
    let with_scheme = if trimmed.contains("://") {
        trimmed.to_owned()
    } else {
        format!("https://{trimmed}")
    };
    let url = Url::parse(&with_scheme).map_err(|e| SyncError::BadUrl(e.to_string()))?;
    match url.scheme() {
        "http" | "https" => Ok(url),
        other => Err(SyncError::BadUrl(format!("unsupported scheme {other}"))),
    }
}

fn http_client() -> Result<reqwest::blocking::Client, SyncError> {
    reqwest::blocking::Client::builder()
        .timeout(HTTP_TIMEOUT)
        .user_agent(concat!("ClipboardX-Sync/", env!("CARGO_PKG_VERSION")))
        .build()
        .map_err(|e| SyncError::Http(e.to_string()))
}

fn check(resp: reqwest::blocking::Response) -> Result<reqwest::blocking::Response, SyncError> {
    let status = resp.status();
    if status.is_success() {
        return Ok(resp);
    }
    let body = resp.text().unwrap_or_default();
    Err(SyncError::Status {
        status: status.as_u16(),
        body: body.chars().take(200).collect(),
    })
}

/// Asks the relay for a fresh random pairing code.
pub fn request_pair_code(server_url: &str) -> Result<String, SyncError> {
    let url = base_url(server_url)?
        .join("/api/pair")
        .map_err(|e| SyncError::BadUrl(e.to_string()))?;
    let resp = http_client()?
        .post(url)
        .send()
        .map_err(|e| SyncError::Http(e.to_string()))?;
    let pair: WirePair = check(resp)?
        .json()
        .map_err(|e| SyncError::Http(e.to_string()))?;
    Ok(pair.code)
}

/// Builds a random device id without pulling in an RNG crate (`RandomState` is
/// seeded per process from OS randomness).
pub fn generate_device_id() -> String {
    use std::hash::BuildHasher;
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let state = std::collections::hash_map::RandomState::new();
    let a = state.hash_one((0u8, nanos, std::process::id()));
    let b = std::collections::hash_map::RandomState::new().hash_one((1u8, nanos));
    format!("{:08x}{:08x}", a as u32, b as u32)
}

impl Api {
    fn new(params: &SyncParams) -> Result<Self, SyncError> {
        let code = normalize_pair_code(&params.pair_code);
        let room = base_url(&params.server_url)?
            .join(&format!("/api/rooms/{code}/"))
            .map_err(|e| SyncError::BadUrl(e.to_string()))?;
        Ok(Self {
            http: http_client()?,
            room,
        })
    }

    fn url(&self, path: &str) -> Result<Url, SyncError> {
        self.room
            .join(path)
            .map_err(|e| SyncError::BadUrl(e.to_string()))
    }

    fn list_since(&self, since: i64, limit: u32) -> Result<Vec<WireItem>, SyncError> {
        let mut url = self.url("items")?;
        url.query_pairs_mut()
            .append_pair("since", &since.to_string())
            .append_pair("limit", &limit.to_string());
        let resp = self
            .http
            .get(url)
            .send()
            .map_err(|e| SyncError::Http(e.to_string()))?;
        let list: WireList = check(resp)?
            .json()
            .map_err(|e| SyncError::Http(e.to_string()))?;
        Ok(list.items)
    }

    fn push_text(&self, params: &SyncParams, text: &str) -> Result<(), SyncError> {
        let body = serde_json::json!({
            "device": params.device_id,
            "device_name": params.device_name,
            "text": text,
        });
        let resp = self
            .http
            .post(self.url("items")?)
            .json(&body)
            .send()
            .map_err(|e| SyncError::Http(e.to_string()))?;
        check(resp).map(|_| ())
    }

    fn push_png(&self, params: &SyncParams, png: Vec<u8>) -> Result<(), SyncError> {
        let resp = self
            .http
            .post(self.url("items")?)
            .header("Content-Type", "image/png")
            .header("X-Device", url_encode(&params.device_id))
            .header("X-Device-Name", url_encode(&params.device_name))
            .body(png)
            .send()
            .map_err(|e| SyncError::Http(e.to_string()))?;
        check(resp).map(|_| ())
    }

    fn fetch_image(&self, id: i64) -> Result<Vec<u8>, SyncError> {
        let resp = self
            .http
            .get(self.url(&format!("items/{id}/image"))?)
            .send()
            .map_err(|e| SyncError::Http(e.to_string()))?;
        check(resp)?
            .bytes()
            .map(|b| b.to_vec())
            .map_err(|e| SyncError::Http(e.to_string()))
    }

    fn ws_url(&self, device_id: &str) -> Result<Url, SyncError> {
        let mut url = self.url("ws")?;
        let scheme = if url.scheme() == "https" { "wss" } else { "ws" };
        url.set_scheme(scheme)
            .map_err(|()| SyncError::BadUrl("cannot switch to websocket scheme".to_owned()))?;
        url.query_pairs_mut().append_pair("device", device_id);
        Ok(url)
    }
}

fn url_encode(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for b in raw.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(char::from(b));
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

/// Decodes any image the relay holds (PNG, JPEG, WebP) into the PNG payload the
/// history store expects.
pub fn decode_to_png_payload(bytes: &[u8]) -> Result<ClipboardPayload, SyncError> {
    let img = image::load_from_memory(bytes).map_err(|e| SyncError::Image(e.to_string()))?;
    let (width, height) = (img.width(), img.height());
    let mut png = Vec::new();
    img.write_to(&mut Cursor::new(&mut png), image::ImageFormat::Png)
        .map_err(|e| SyncError::Image(e.to_string()))?;
    Ok(ClipboardPayload::Image {
        png_bytes: png,
        width,
        height,
    })
}

/// Stable fingerprint used to avoid re-uploading what this device just received.
pub fn payload_fingerprint(payload: &ClipboardPayload) -> Option<u64> {
    let mut h = DefaultHasher::new();
    match payload {
        ClipboardPayload::Text { plain } | ClipboardPayload::RichText { plain, .. } => {
            0u8.hash(&mut h);
            plain.trim().hash(&mut h);
        }
        ClipboardPayload::Image { width, height, .. } => {
            // Re-encoding changes the PNG bytes, so dimensions are the stable part.
            1u8.hash(&mut h);
            width.hash(&mut h);
            height.hash(&mut h);
        }
        ClipboardPayload::Files { .. } => return None,
    }
    Some(h.finish())
}

#[derive(Default)]
struct EchoGuard {
    recent: VecDeque<(u64, Instant)>,
}

impl EchoGuard {
    fn remember(&mut self, fp: u64) {
        self.prune();
        self.recent.push_back((fp, Instant::now()));
    }

    fn contains(&mut self, fp: u64) -> bool {
        self.prune();
        self.recent.iter().any(|(f, _)| *f == fp)
    }

    fn prune(&mut self) {
        while let Some((_, at)) = self.recent.front() {
            if at.elapsed() > ECHO_WINDOW {
                self.recent.pop_front();
            } else {
                break;
            }
        }
    }
}

/// Remembers the last image written to the clipboard from another device.
///
/// The OS re-encodes clipboard images, so the bytes read back never match the bytes
/// written and the watcher's hash-based self-write suppression misses them. Image
/// dimensions survive re-encoding, so a same-size read shortly after the write is
/// treated as the write coming back rather than a new copy.
#[derive(Debug, Clone, Default)]
pub struct WrittenImageGuard {
    last: Arc<Mutex<Option<(u32, u32, Instant)>>>,
}

impl WrittenImageGuard {
    pub fn new() -> Self {
        Self::default()
    }

    /// Records an image about to be written to the clipboard.
    pub fn mark(&self, payload: &ClipboardPayload) {
        if let ClipboardPayload::Image { width, height, .. } = payload
            && let Ok(mut g) = self.last.lock()
        {
            *g = Some((*width, *height, Instant::now()));
        }
    }

    /// `true` once for a captured image that is the marked write read back.
    pub fn take_readback(&self, payload: &ClipboardPayload) -> bool {
        let ClipboardPayload::Image { width, height, .. } = payload else {
            return false;
        };
        let Ok(mut g) = self.last.lock() else {
            return false;
        };
        match *g {
            Some((w, h, at)) if at.elapsed() <= READBACK_WINDOW => {
                if (w, h) == (*width, *height) {
                    *g = None;
                    true
                } else {
                    false
                }
            }
            Some(_) => {
                *g = None;
                false
            }
            None => false,
        }
    }
}

enum Outgoing {
    Text(String),
    Png(Vec<u8>),
}

/// Running sync connection. Dropping it stops both background threads.
pub struct SyncEngine {
    params: SyncParams,
    tx: Sender<Outgoing>,
    stop: Arc<AtomicBool>,
    status: Arc<StatusCell>,
    echo: Arc<Mutex<EchoGuard>>,
}

impl SyncEngine {
    pub fn start(
        params: SyncParams,
        on_remote: RemoteHandler,
        on_status: StatusHandler,
    ) -> Result<Self, SyncError> {
        let api = Api::new(&params)?;
        let stop = Arc::new(AtomicBool::new(false));
        let status = Arc::new(StatusCell {
            value: Mutex::new(SyncStatus::Connecting),
            on_change: on_status,
        });
        let echo = Arc::new(Mutex::new(EchoGuard::default()));
        let (tx, rx) = mpsc::channel();

        {
            let api = api.clone();
            let params = params.clone();
            let stop = Arc::clone(&stop);
            let status = Arc::clone(&status);
            thread::Builder::new()
                .name("clipboardx-sync-up".to_owned())
                .spawn(move || upload_loop(&api, &params, &rx, &stop, &status))
                .map_err(|e| SyncError::Socket(e.to_string()))?;
        }
        {
            let params = params.clone();
            let stop = Arc::clone(&stop);
            let status = Arc::clone(&status);
            let echo = Arc::clone(&echo);
            thread::Builder::new()
                .name("clipboardx-sync-down".to_owned())
                .spawn(move || receive_loop(&api, &params, &stop, &status, &echo, &on_remote))
                .map_err(|e| SyncError::Socket(e.to_string()))?;
        }

        Ok(Self {
            params,
            tx,
            stop,
            status,
            echo,
        })
    }

    pub fn params(&self) -> &SyncParams {
        &self.params
    }

    pub fn status(&self) -> SyncStatus {
        self.status.get()
    }

    /// Queues a locally captured clipboard item for upload. Items that are echoes of
    /// something just received from another device are skipped.
    pub fn push(&self, payload: &ClipboardPayload) {
        let Some(fp) = payload_fingerprint(payload) else {
            return;
        };
        if self
            .echo
            .lock()
            .map(|mut g| g.contains(fp))
            .unwrap_or(false)
        {
            return;
        }
        let out = match payload {
            ClipboardPayload::Text { plain } | ClipboardPayload::RichText { plain, .. } => {
                if plain.trim().is_empty() || plain.len() > MAX_UPLOAD_TEXT_BYTES {
                    return;
                }
                Outgoing::Text(plain.clone())
            }
            ClipboardPayload::Image { png_bytes, .. } => {
                if !self.params.send_images || png_bytes.len() > MAX_UPLOAD_IMAGE_BYTES {
                    return;
                }
                Outgoing::Png(png_bytes.clone())
            }
            ClipboardPayload::Files { .. } => return,
        };
        let _ = self.tx.send(out);
    }
}

impl Drop for SyncEngine {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
    }
}

fn set_status(status: &StatusCell, value: SyncStatus) {
    status.set(value);
}

fn upload_loop(
    api: &Api,
    params: &SyncParams,
    rx: &Receiver<Outgoing>,
    stop: &AtomicBool,
    status: &StatusCell,
) {
    while !stop.load(Ordering::Acquire) {
        let item = match rx.recv_timeout(SOCKET_POLL) {
            Ok(item) => item,
            Err(RecvTimeoutError::Timeout) => continue,
            Err(RecvTimeoutError::Disconnected) => return,
        };
        let result = match item {
            Outgoing::Text(text) => api.push_text(params, &text),
            Outgoing::Png(png) => api.push_png(params, png),
        };
        if let Err(err) = result {
            tracing::warn!(error = %err, "sync upload failed");
            set_status(status, SyncStatus::Error(err.to_string()));
        }
    }
}

fn receive_loop(
    api: &Api,
    params: &SyncParams,
    stop: &AtomicBool,
    status: &StatusCell,
    echo: &Mutex<EchoGuard>,
    on_remote: &RemoteHandler,
) {
    // `0` means "not caught up yet": the first connect only records the newest id so an
    // existing history is not replayed into the clipboard.
    let last_id = AtomicI64::new(0);
    let mut backoff = Duration::from_secs(2);
    let mut ws_fails = 0u32;
    while !stop.load(Ordering::Acquire) {
        if ws_fails >= WS_FAILS_BEFORE_POLL {
            // The WebSocket cannot get through (blocked network, proxy that drops
            // upgrades...). Plain HTTPS usually still works, so poll for a while.
            match run_polling(api, params, stop, status, echo, on_remote, &last_id) {
                Ok(()) => {
                    ws_fails = 0;
                    backoff = Duration::from_secs(2);
                    continue;
                }
                Err(err) => {
                    tracing::warn!(error = %err, "sync polling failed");
                    set_status(status, SyncStatus::Error(err.to_string()));
                }
            }
        } else {
            set_status(status, SyncStatus::Connecting);
            match run_connection(api, params, stop, status, echo, on_remote, &last_id) {
                Ok(()) => {
                    backoff = Duration::from_secs(2);
                    ws_fails = 0;
                }
                Err(err) => {
                    tracing::warn!(error = %err, "sync connection dropped");
                    if status.get() == SyncStatus::Connected {
                        ws_fails = 0;
                    } else {
                        ws_fails += 1;
                    }
                    set_status(status, SyncStatus::Error(err.to_string()));
                    if ws_fails >= WS_FAILS_BEFORE_POLL {
                        continue;
                    }
                }
            }
        }
        let until = Instant::now() + backoff;
        while Instant::now() < until && !stop.load(Ordering::Acquire) {
            thread::sleep(Duration::from_millis(200));
        }
        backoff = (backoff * 2).min(Duration::from_secs(30));
    }
    set_status(status, SyncStatus::Stopped);
}

fn handle_item(
    api: &Api,
    params: &SyncParams,
    item: &WireItem,
    echo: &Mutex<EchoGuard>,
    on_remote: &RemoteHandler,
) {
    if item.device == params.device_id {
        return;
    }
    let payload = match item.kind.as_str() {
        "text" => match &item.text {
            Some(text) if !text.trim().is_empty() => ClipboardPayload::Text {
                plain: text.clone(),
            },
            _ => return,
        },
        "image" => match api
            .fetch_image(item.id)
            .and_then(|b| decode_to_png_payload(&b))
        {
            Ok(p) => p,
            Err(err) => {
                tracing::warn!(error = %err, "sync image download failed");
                return;
            }
        },
        _ => return,
    };
    if let Some(fp) = payload_fingerprint(&payload)
        && let Ok(mut g) = echo.lock()
    {
        g.remember(fp);
    }
    on_remote(RemoteClip {
        payload,
        device_name: item.device_name.clone(),
        created_at_ms: item.created_at,
    });
}

fn catch_up(
    api: &Api,
    params: &SyncParams,
    echo: &Mutex<EchoGuard>,
    on_remote: &RemoteHandler,
    last_id: &AtomicI64,
) -> Result<(), SyncError> {
    let since = last_id.load(Ordering::Acquire);
    if since == 0 {
        let newest = api.list_since(0, 1)?;
        last_id.store(newest.last().map_or(-1, |i| i.id), Ordering::Release);
        return Ok(());
    }
    for item in api.list_since(since.max(0), 50)? {
        if item.id > last_id.load(Ordering::Acquire) {
            last_id.store(item.id, Ordering::Release);
            handle_item(api, params, &item, echo, on_remote);
        }
    }
    Ok(())
}

/// Fallback receive path: poll the history over HTTPS. Returns `Ok` after
/// `POLL_MODE_FOR` so the caller retries the WebSocket.
fn run_polling(
    api: &Api,
    params: &SyncParams,
    stop: &AtomicBool,
    status: &StatusCell,
    echo: &Mutex<EchoGuard>,
    on_remote: &RemoteHandler,
    last_id: &AtomicI64,
) -> Result<(), SyncError> {
    let started = Instant::now();
    while !stop.load(Ordering::Acquire) && started.elapsed() < POLL_MODE_FOR {
        catch_up(api, params, echo, on_remote, last_id)?;
        set_status(status, SyncStatus::Connected);
        let until = Instant::now() + POLL_EVERY;
        while Instant::now() < until && !stop.load(Ordering::Acquire) {
            thread::sleep(Duration::from_millis(100));
        }
    }
    Ok(())
}

fn run_connection(
    api: &Api,
    params: &SyncParams,
    stop: &AtomicBool,
    status: &StatusCell,
    echo: &Mutex<EchoGuard>,
    on_remote: &RemoteHandler,
    last_id: &AtomicI64,
) -> Result<(), SyncError> {
    let url = api.ws_url(&params.device_id)?;
    let host = url
        .host_str()
        .ok_or_else(|| SyncError::BadUrl("missing host".to_owned()))?
        .to_owned();
    let port = url.port_or_known_default().unwrap_or(443);
    let (tcp, via) = proxy::connect(&host, port, HTTP_TIMEOUT).map_err(|e| {
        SyncError::Socket(match proxy::proxy_for(&host) {
            Some(p) => format!("{e}（经代理 {}:{}）", p.host, p.port),
            None => e.to_string(),
        })
    })?;
    if let Some(p) = via {
        tracing::info!(proxy = %format!("{}:{}", p.host, p.port), "sync websocket via proxy");
    }
    tcp.set_read_timeout(Some(HTTP_TIMEOUT))
        .map_err(|e| SyncError::Socket(e.to_string()))?;
    let ctl = tcp
        .try_clone()
        .map_err(|e| SyncError::Socket(e.to_string()))?;
    let (mut ws, _) =
        tungstenite::client_tls(url.as_str(), tcp).map_err(|e| SyncError::Socket(e.to_string()))?;
    // Short read timeout after the handshake so the loop can notice `stop` and send pings.
    ctl.set_read_timeout(Some(SOCKET_POLL))
        .map_err(|e| SyncError::Socket(e.to_string()))?;

    // Catch up only after the socket is open so nothing posted in between is missed.
    catch_up(api, params, echo, on_remote, last_id)?;
    set_status(status, SyncStatus::Connected);

    let mut last_ping = Instant::now();
    loop {
        if stop.load(Ordering::Acquire) {
            let _ = ws.close(None);
            return Ok(());
        }
        if last_ping.elapsed() >= PING_EVERY {
            ws.send(Message::text("ping"))
                .map_err(|e| SyncError::Socket(e.to_string()))?;
            last_ping = Instant::now();
        }
        match ws.read() {
            Ok(Message::Text(text)) => {
                let Ok(push) = serde_json::from_str::<WirePush>(text.as_str()) else {
                    continue;
                };
                if push.kind != "item" {
                    continue;
                }
                if let Some(item) = push.item
                    && item.id > last_id.load(Ordering::Acquire)
                {
                    last_id.store(item.id, Ordering::Release);
                    handle_item(api, params, &item, echo, on_remote);
                }
            }
            Ok(Message::Close(_)) => return Err(SyncError::Socket("closed by server".to_owned())),
            Ok(_) => {}
            Err(tungstenite::Error::Io(e))
                if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {}
            Err(e) => return Err(SyncError::Socket(e.to_string())),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn image(width: u32, height: u32) -> ClipboardPayload {
        ClipboardPayload::Image {
            png_bytes: vec![1, 2, 3],
            width,
            height,
        }
    }

    #[test]
    fn written_image_readback_is_recognized_once() {
        let guard = WrittenImageGuard::new();
        assert!(!guard.take_readback(&image(1080, 2400)));
        guard.mark(&image(1080, 2400));
        // A different image copied meanwhile is a real copy.
        assert!(!guard.take_readback(&image(800, 600)));
        // Text never matches.
        assert!(!guard.take_readback(&ClipboardPayload::Text {
            plain: "x".to_owned()
        }));
        // Re-encoded bytes, same size: the write coming back.
        let readback = ClipboardPayload::Image {
            png_bytes: vec![9, 9],
            width: 1080,
            height: 2400,
        };
        assert!(guard.take_readback(&readback));
        // Consumed: copying the same screenshot again later is recorded.
        assert!(!guard.take_readback(&readback));
    }

    #[test]
    fn long_screenshot_sizes_are_kept_apart() {
        let guard = WrittenImageGuard::new();
        guard.mark(&image(1080, 9600));
        assert!(!guard.take_readback(&image(1080, 2400)));
        assert!(guard.take_readback(&image(1080, 9600)));
    }

    #[test]
    fn base_url_adds_scheme_and_rejects_others() {
        assert_eq!(
            base_url("relay.example.dev/").map(|u| u.to_string()).ok(),
            Some("https://relay.example.dev/".to_owned())
        );
        assert!(base_url("ftp://x").is_err());
    }

    #[test]
    fn room_and_ws_urls() -> Result<(), SyncError> {
        let params = SyncParams {
            server_url: "https://relay.example.dev".to_owned(),
            pair_code: "abcd-2345".to_owned(),
            device_id: "dev1".to_owned(),
            device_name: "电脑".to_owned(),
            send_images: true,
        };
        let api = Api::new(&params)?;
        assert_eq!(
            api.url("items")?.as_str(),
            "https://relay.example.dev/api/rooms/ABCD2345/items"
        );
        assert_eq!(
            api.ws_url("dev1")?.as_str(),
            "wss://relay.example.dev/api/rooms/ABCD2345/ws?device=dev1"
        );
        Ok(())
    }

    #[test]
    fn url_encode_handles_cjk() {
        assert_eq!(url_encode("电脑 1"), "%E7%94%B5%E8%84%91%201");
    }

    #[test]
    fn echo_guard_matches_text_regardless_of_kind() {
        let mut g = EchoGuard::default();
        let fp = payload_fingerprint(&ClipboardPayload::Text {
            plain: "hello ".to_owned(),
        });
        if let Some(fp) = fp {
            g.remember(fp);
        }
        let rich = payload_fingerprint(&ClipboardPayload::RichText {
            plain: "hello".to_owned(),
            html: None,
            rtf: None,
        });
        assert!(rich.is_some_and(|f| g.contains(f)));
    }

    #[test]
    fn device_ids_are_hex_and_differ() {
        let a = generate_device_id();
        let b = generate_device_id();
        assert_eq!(a.len(), 16);
        assert!(a.chars().all(|c| c.is_ascii_hexdigit()));
        assert_ne!(a, b);
    }

    #[test]
    fn decode_png_roundtrip() -> Result<(), SyncError> {
        let img = image::RgbaImage::from_pixel(3, 2, image::Rgba([1, 2, 3, 255]));
        let mut png = Vec::new();
        image::DynamicImage::ImageRgba8(img)
            .write_to(&mut Cursor::new(&mut png), image::ImageFormat::Png)
            .map_err(|e| SyncError::Image(e.to_string()))?;
        match decode_to_png_payload(&png)? {
            ClipboardPayload::Image { width, height, .. } => {
                assert_eq!((width, height), (3, 2));
            }
            other => return Err(SyncError::Image(format!("unexpected {other:?}"))),
        }
        Ok(())
    }
}
