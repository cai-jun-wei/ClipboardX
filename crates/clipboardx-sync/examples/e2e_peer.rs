//! End-to-end check against a running relay (used by `.github/workflows/e2e.yml`).
//!
//! `e2e_peer loopback <server>`: two desktop engines in one process exchange text
//! and an image through the relay, the received items are written to the real
//! system clipboard and read back, and the echo guard is checked.
//!
//! `e2e_peer peer <server> <code>`: acts as the desktop side for the Android
//! instrumented test: waits for `android-hello`, sends a text and an image,
//! then waits for an image and `android-done` from the phone.

use std::io::Cursor;
use std::sync::mpsc::{self, Receiver, RecvTimeoutError};
use std::time::{Duration, Instant};

use clipboardx_model::ClipboardPayload;
use clipboardx_platform::SelfWriteSuppressor;
use clipboardx_platform::clipboard::{read_payload_snapshot, write_clipboard_payload};
use clipboardx_sync::{RemoteClip, SyncEngine, SyncParams, SyncStatus, request_pair_code};

type AnyResult<T> = Result<T, Box<dyn std::error::Error>>;

const DESKTOP_TEXT: &str = "desktop-hello 你好，来自电脑";

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let result = match (args.first().map(String::as_str), args.get(1), args.get(2)) {
        (Some("loopback"), Some(server), _) => loopback(server),
        (Some("peer"), Some(server), Some(code)) => peer(server, code),
        _ => Err("usage: e2e_peer loopback <server> | peer <server> <code>".into()),
    };
    match result {
        Ok(()) => println!("E2E PASS"),
        Err(err) => {
            eprintln!("E2E FAIL: {err}");
            std::process::exit(1);
        }
    }
}

fn start(
    server: &str,
    code: &str,
    id: &str,
    name: &str,
) -> AnyResult<(SyncEngine, Receiver<RemoteClip>)> {
    let (tx, rx) = mpsc::channel();
    let params = SyncParams {
        server_url: server.to_owned(),
        pair_code: code.to_owned(),
        device_id: id.to_owned(),
        device_name: name.to_owned(),
        send_images: true,
    };
    let engine = SyncEngine::start(
        params,
        Box::new(move |clip| {
            let _ = tx.send(clip);
        }),
        Box::new(|| {}),
    )?;
    let deadline = Instant::now() + Duration::from_secs(30);
    while engine.status() != SyncStatus::Connected {
        if Instant::now() > deadline {
            return Err(format!("{name} did not connect: {:?}", engine.status()).into());
        }
        std::thread::sleep(Duration::from_millis(200));
    }
    println!("{name} connected");
    Ok((engine, rx))
}

fn recv(rx: &Receiver<RemoteClip>, secs: u64, what: &str) -> AnyResult<RemoteClip> {
    match rx.recv_timeout(Duration::from_secs(secs)) {
        Ok(clip) => {
            println!(
                "received {} from {}",
                describe(&clip.payload),
                clip.device_name
            );
            Ok(clip)
        }
        Err(RecvTimeoutError::Timeout) => Err(format!("timed out waiting for {what}").into()),
        Err(RecvTimeoutError::Disconnected) => {
            Err(format!("channel closed waiting for {what}").into())
        }
    }
}

fn describe(payload: &ClipboardPayload) -> String {
    match payload {
        ClipboardPayload::Text { plain } => format!("text {plain:?}"),
        ClipboardPayload::Image {
            width,
            height,
            png_bytes,
        } => {
            format!("image {width}x{height} ({} bytes)", png_bytes.len())
        }
        other => format!("{:?}", other.kind()),
    }
}

fn png(width: u32, height: u32) -> AnyResult<ClipboardPayload> {
    let img = image::RgbaImage::from_fn(width, height, |x, y| {
        image::Rgba([
            u8::try_from(x * 7 % 256).unwrap_or(0),
            u8::try_from(y * 11 % 256).unwrap_or(0),
            160,
            255,
        ])
    });
    let mut bytes = Vec::new();
    image::DynamicImage::ImageRgba8(img)
        .write_to(&mut Cursor::new(&mut bytes), image::ImageFormat::Png)?;
    Ok(ClipboardPayload::Image {
        png_bytes: bytes,
        width,
        height,
    })
}

fn clipboard_roundtrip(payload: &ClipboardPayload) -> AnyResult<()> {
    let suppressor = SelfWriteSuppressor::new();
    write_clipboard_payload(payload, &suppressor)?;
    std::thread::sleep(Duration::from_millis(300));
    let read = read_payload_snapshot()?.ok_or("clipboard empty after write")?;
    match (payload, &read) {
        (ClipboardPayload::Text { plain: a }, ClipboardPayload::Text { plain: b }) if a == b => {
            Ok(())
        }
        (
            ClipboardPayload::Image {
                width: w1,
                height: h1,
                ..
            },
            ClipboardPayload::Image {
                width: w2,
                height: h2,
                ..
            },
        ) if w1 == w2 && h1 == h2 => Ok(()),
        _ => Err(format!(
            "clipboard mismatch: wrote {}, read {}",
            describe(payload),
            describe(&read)
        )
        .into()),
    }
}

fn loopback(server: &str) -> AnyResult<()> {
    let code = request_pair_code(server)?;
    println!("pair code {code}");
    let (a, a_rx) = start(server, &code.to_lowercase(), "desktop-a", "电脑A")?;
    let (b, b_rx) = start(server, &code, "desktop-b", "电脑B")?;

    a.push(&ClipboardPayload::Text {
        plain: DESKTOP_TEXT.to_owned(),
    });
    let text = recv(&b_rx, 20, "text")?;
    if text.payload
        != (ClipboardPayload::Text {
            plain: DESKTOP_TEXT.to_owned(),
        })
        || text.device_name != "电脑A"
    {
        return Err(format!("unexpected text item: {}", describe(&text.payload)).into());
    }
    clipboard_roundtrip(&text.payload)?;
    println!("text written to system clipboard and read back");

    a.push(&png(64, 48)?);
    let img = recv(&b_rx, 20, "image")?;
    match &img.payload {
        ClipboardPayload::Image {
            width: 64,
            height: 48,
            ..
        } => {}
        other => return Err(format!("unexpected image item: {}", describe(other)).into()),
    }
    clipboard_roundtrip(&img.payload)?;
    println!("image written to system clipboard and read back");

    // B re-sending what it just received must be swallowed by the echo guard.
    b.push(&text.payload);
    b.push(&ClipboardPayload::Text {
        plain: "reply from B".to_owned(),
    });
    let reply = recv(&a_rx, 20, "reply")?;
    if reply.payload
        != (ClipboardPayload::Text {
            plain: "reply from B".to_owned(),
        })
    {
        return Err(format!("echo guard failed, A got {}", describe(&reply.payload)).into());
    }
    if let Ok(extra) = a_rx.recv_timeout(Duration::from_secs(2)) {
        return Err(format!(
            "A got an unexpected extra item {}",
            describe(&extra.payload)
        )
        .into());
    }
    println!("echo guard ok");
    Ok(())
}

fn peer(server: &str, code: &str) -> AnyResult<()> {
    let (engine, rx) = start(server, code, "desktop-peer", "电脑")?;
    let deadline = Instant::now() + Duration::from_secs(600);
    let mut sent = false;
    let mut got_image = false;
    let mut got_done = false;
    while !(got_image && got_done) {
        let left = deadline.saturating_duration_since(Instant::now()).as_secs();
        if left == 0 {
            return Err(format!("timed out: sent={sent} image={got_image} done={got_done}").into());
        }
        let clip = recv(&rx, left, "android items")?;
        match &clip.payload {
            ClipboardPayload::Text { plain } if plain == "android-hello" && !sent => {
                engine.push(&ClipboardPayload::Text {
                    plain: DESKTOP_TEXT.to_owned(),
                });
                std::thread::sleep(Duration::from_millis(500));
                engine.push(&png(32, 24)?);
                sent = true;
                println!("sent desktop text and image");
            }
            ClipboardPayload::Text { plain } if plain == "android-done" => got_done = true,
            ClipboardPayload::Image {
                width: 40,
                height: 30,
                ..
            } => got_image = true,
            _ => {}
        }
    }
    println!("android text and image received on desktop");
    Ok(())
}
