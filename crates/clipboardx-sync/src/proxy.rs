//! Opens the raw TCP stream for the WebSocket, through the system proxy when one is set.
//!
//! The HTTP calls go through `reqwest`, which already honours the system proxy. The
//! WebSocket needs its own TCP stream, so without this it would try to reach the relay
//! directly and time out on networks where only the proxy gets out (common in China).
//! Supports HTTP proxies (CONNECT tunnel) and SOCKS5 proxies without auth.

use std::io::{Read, Write};
use std::net::{TcpStream, ToSocketAddrs};
use std::time::Duration;

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum ProxyKind {
    Http,
    Socks5,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Proxy {
    pub kind: ProxyKind,
    pub host: String,
    pub port: u16,
}

/// Parses `http://host:port`, `socks5://host:port`, or a bare `host:port`.
pub(crate) fn parse_proxy(raw: &str) -> Option<Proxy> {
    let raw = raw.trim();
    if raw.is_empty() {
        return None;
    }
    let (kind, rest) = match raw.split_once("://") {
        Some((scheme, rest)) => match scheme.to_ascii_lowercase().as_str() {
            "http" | "https" => (ProxyKind::Http, rest),
            "socks5" | "socks5h" | "socks" => (ProxyKind::Socks5, rest),
            _ => return None,
        },
        None => (ProxyKind::Http, raw),
    };
    // Drop credentials and any path.
    let rest = rest.rsplit_once('@').map_or(rest, |(_, r)| r);
    let rest = rest.split('/').next().unwrap_or(rest);
    let (host, port) = match rest.rsplit_once(':') {
        Some((h, p)) => (h, p.parse().ok()?),
        None => (rest, if kind == ProxyKind::Socks5 { 1080 } else { 80 }),
    };
    let host = host.trim_start_matches('[').trim_end_matches(']');
    if host.is_empty() {
        return None;
    }
    Some(Proxy {
        kind,
        host: host.to_owned(),
        port,
    })
}

/// Picks the HTTPS entry from a Windows `ProxyServer` value, which is either
/// `host:port` or a list like `http=h:1;https=h:2;socks=h:3`.
pub(crate) fn parse_windows_proxy_server(value: &str) -> Option<Proxy> {
    let value = value.trim();
    if !value.contains('=') {
        return parse_proxy(value);
    }
    let mut entries = value.split(';').filter_map(|e| e.split_once('='));
    let pick = |want: &str| {
        value
            .split(';')
            .filter_map(|e| e.split_once('='))
            .find(|(k, _)| k.trim().eq_ignore_ascii_case(want))
            .map(|(_, v)| v.trim().to_owned())
    };
    if let Some(v) = pick("https").or_else(|| pick("http")) {
        return parse_proxy(&v);
    }
    if let Some(v) = pick("socks") {
        return parse_proxy(&format!("socks5://{v}"));
    }
    entries.next().and_then(|(_, v)| parse_proxy(v))
}

fn is_local(host: &str) -> bool {
    host == "localhost" || host.starts_with("127.") || host == "::1" || host.starts_with("10.0.2.")
}

fn env_proxy() -> Option<Proxy> {
    [
        "HTTPS_PROXY",
        "https_proxy",
        "ALL_PROXY",
        "all_proxy",
        "HTTP_PROXY",
        "http_proxy",
    ]
    .iter()
    .find_map(|k| std::env::var(k).ok().and_then(|v| parse_proxy(&v)))
}

/// The Windows system proxy (Settings → Network → Proxy), which is what Clash,
/// v2rayN and similar tools set when "system proxy" is on.
fn system_proxy() -> Option<Proxy> {
    windows_proxy_server().and_then(|v| parse_windows_proxy_server(&v))
}

#[cfg(target_os = "windows")]
fn windows_proxy_server() -> Option<String> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let out = std::process::Command::new("reg")
        .args([
            "query",
            r"HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings",
        ])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .ok()?;
    let text = String::from_utf8_lossy(&out.stdout);
    let value_of = |name: &str| {
        text.lines().find_map(|line| {
            let mut parts = line.split_whitespace();
            (parts.next()? == name).then(|| {
                let _ty = parts.next();
                parts.collect::<Vec<_>>().join(" ")
            })
        })
    };
    let enabled = value_of("ProxyEnable").is_some_and(|v| v.trim() == "0x1");
    if !enabled {
        return None;
    }
    value_of("ProxyServer")
}

#[cfg(not(target_os = "windows"))]
fn windows_proxy_server() -> Option<String> {
    None
}

/// The proxy to use for `host`, if any: environment variables first, then the
/// Windows system proxy setting.
pub(crate) fn proxy_for(host: &str) -> Option<Proxy> {
    if is_local(host) {
        return None;
    }
    env_proxy().or_else(system_proxy)
}

fn io_err(msg: impl Into<String>) -> std::io::Error {
    std::io::Error::other(msg.into())
}

fn connect_addr(host: &str, port: u16, timeout: Duration) -> std::io::Result<TcpStream> {
    let mut last = io_err(format!("cannot resolve {host}"));
    for addr in (host, port).to_socket_addrs()? {
        match TcpStream::connect_timeout(&addr, timeout) {
            Ok(s) => return Ok(s),
            Err(e) => last = e,
        }
    }
    Err(last)
}

fn http_connect(stream: &mut TcpStream, host: &str, port: u16) -> std::io::Result<()> {
    let req = format!(
        "CONNECT {host}:{port} HTTP/1.1\r\nHost: {host}:{port}\r\nProxy-Connection: keep-alive\r\n\r\n"
    );
    stream.write_all(req.as_bytes())?;
    let mut head = Vec::new();
    let mut byte = [0u8; 1];
    while !head.ends_with(b"\r\n\r\n") {
        if stream.read(&mut byte)? == 0 {
            return Err(io_err("proxy closed the connection"));
        }
        head.push(byte[0]);
        if head.len() > 8192 {
            return Err(io_err("proxy response too long"));
        }
    }
    let status_line = String::from_utf8_lossy(&head);
    let code = status_line.split_whitespace().nth(1).unwrap_or("");
    if code == "200" {
        Ok(())
    } else {
        Err(io_err(format!(
            "proxy refused CONNECT: {}",
            status_line.lines().next().unwrap_or("")
        )))
    }
}

fn socks5_connect(stream: &mut TcpStream, host: &str, port: u16) -> std::io::Result<()> {
    stream.write_all(&[5, 1, 0])?;
    let mut reply = [0u8; 2];
    stream.read_exact(&mut reply)?;
    if reply != [5, 0] {
        return Err(io_err("SOCKS5 proxy requires authentication"));
    }
    let name = host.as_bytes();
    let len = u8::try_from(name.len()).map_err(|_| io_err("host name too long"))?;
    let mut req = vec![5, 1, 0, 3, len];
    req.extend_from_slice(name);
    req.extend_from_slice(&port.to_be_bytes());
    stream.write_all(&req)?;
    let mut head = [0u8; 4];
    stream.read_exact(&mut head)?;
    if head[1] != 0 {
        return Err(io_err(format!("SOCKS5 connect failed (code {})", head[1])));
    }
    let skip = match head[3] {
        1 => 4,
        4 => 16,
        3 => {
            let mut l = [0u8; 1];
            stream.read_exact(&mut l)?;
            usize::from(l[0])
        }
        _ => return Err(io_err("SOCKS5 bad reply")),
    };
    let mut rest = vec![0u8; skip + 2];
    stream.read_exact(&mut rest)?;
    Ok(())
}

/// Connects to `host:port`, tunnelling through the proxy when one applies.
/// Returns the stream and the proxy used, for status messages.
pub(crate) fn connect(
    host: &str,
    port: u16,
    timeout: Duration,
) -> std::io::Result<(TcpStream, Option<Proxy>)> {
    let Some(proxy) = proxy_for(host) else {
        return connect_addr(host, port, timeout).map(|s| (s, None));
    };
    let mut stream = connect_addr(&proxy.host, proxy.port, timeout)?;
    stream.set_read_timeout(Some(timeout))?;
    stream.set_write_timeout(Some(timeout))?;
    match proxy.kind {
        ProxyKind::Http => http_connect(&mut stream, host, port)?,
        ProxyKind::Socks5 => socks5_connect(&mut stream, host, port)?,
    }
    Ok((stream, Some(proxy)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_common_proxy_forms() {
        assert_eq!(
            parse_proxy("http://127.0.0.1:7890"),
            Some(Proxy {
                kind: ProxyKind::Http,
                host: "127.0.0.1".into(),
                port: 7890
            })
        );
        assert_eq!(
            parse_proxy("socks5://user:pw@proxy.lan:1080/"),
            Some(Proxy {
                kind: ProxyKind::Socks5,
                host: "proxy.lan".into(),
                port: 1080
            })
        );
        assert_eq!(parse_proxy("127.0.0.1:10809").map(|p| p.port), Some(10809));
        assert_eq!(parse_proxy(""), None);
        assert_eq!(parse_proxy("ftp://x:1"), None);
    }

    #[test]
    fn parses_windows_proxy_server_lists() {
        assert_eq!(
            parse_windows_proxy_server("127.0.0.1:7890").map(|p| p.port),
            Some(7890)
        );
        let p = parse_windows_proxy_server("http=127.0.0.1:1;https=127.0.0.1:2;socks=127.0.0.1:3");
        assert_eq!(p.map(|p| p.port), Some(2));
        let s = parse_windows_proxy_server("socks=127.0.0.1:1080");
        assert_eq!(s.map(|p| p.kind), Some(ProxyKind::Socks5));
    }

    #[test]
    fn local_hosts_skip_proxy() {
        assert!(is_local("127.0.0.1"));
        assert!(is_local("localhost"));
        assert!(!is_local("relay.example.workers.dev"));
    }
}
