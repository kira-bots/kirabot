//! Mandatory in-process HTTP/`CONNECT` SSRF proxy for Kira Tier 2 browser.
//!
//! Direct Rust port of Kira's `SsrfGuard` + `AddressClassifier` (`core/net`):
//! - Rejects local/internal DNS suffixes, single-label names, and octal/hex/integer IP encodings.
//! - Rejects all non-public IPv4 and IPv6 ranges (including IPv4-mapped `::ffff:0:0/96`,
//!   NAT64 `64:ff9b::/96`, and 6to4 `2002::/16`) as well as configured daemon ports.
//! - Resolves DNS **once** and connects directly to the validated pinned `SocketAddr`s for both
//!   plain HTTP forwarding and `CONNECT` tunnels (eliminating DNS rebinding TOCTOU).

use std::collections::HashSet;
use std::future::Future;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::pin::Pin;
use std::sync::Arc;
use std::time::Duration;

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use bytes::Bytes;
use http_body_util::{BodyExt, Empty, Full};
use hyper::body::Incoming;
use hyper::http::{HeaderValue, Method, StatusCode, Uri};
use hyper::server::conn::http1 as server_http1;
use hyper::service::service_fn;
use hyper::{Request, Response};
use hyper_util::rt::TokioIo;
use thiserror::Error;
use tokio::io::{copy_bidirectional, AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::watch;
use tracing::{debug, warn};
use url::Url;

type BoxBody = http_body_util::combinators::BoxBody<Bytes, hyper::Error>;

/// IANA special-purpose IP address classification matching `core/net/IpAddress.kt`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AddressClass {
    Public,
    Loopback,
    Private,
    LinkLocal,
    SharedCgnat,
    Unspecified,
    Multicast,
    Broadcast,
    Documentation,
    Benchmarking,
    UniqueLocal,
    Ipv4Mapped,
    Nat64,
    SixToFour,
    Reserved,
}

impl AddressClass {
    #[inline]
    pub fn is_public(self) -> bool {
        matches!(self, AddressClass::Public)
    }
}

/// Errors returned by [`SsrfGuard`].
#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum SsrfError {
    #[error("unsupported scheme: {0}")]
    UnsupportedScheme(String),
    #[error("blocked host name ({reason}): {host}")]
    BlockedHostName { host: String, reason: String },
    #[error("blocked non-public address ({class:?}) for host: {host}")]
    NonPublicAddress { host: String, class: AddressClass },
    #[error("blocked port {port} for host: {host}")]
    BlockedPort { host: String, port: u16 },
    #[error("DNS resolution failed for {host}: {detail}")]
    ResolutionFailed { host: String, detail: String },
    #[error("invalid target authority: {0}")]
    InvalidAuthority(String),
}

/// Canonicalizes a host name: trims whitespace, removes IPv6 brackets and trailing dots, lowercases.
pub fn canonical_host(raw: &str) -> String {
    raw.trim()
        .trim_start_matches('[')
        .trim_end_matches(']')
        .trim_end_matches('.')
        .to_ascii_lowercase()
}

/// Parses a strict dotted-quad IPv4 or RFC 4291 IPv6 literal.
/// Returns `None` for octal (`0177.0.0.1`), hex (`0x7f.1`), integer (`2130706433`), or shorthand (`127.1`).
pub fn parse_strict_ip(raw: &str) -> Option<IpAddr> {
    if let Some(v4) = parse_strict_v4(raw) {
        return Some(IpAddr::V4(v4));
    }
    parse_strict_v6(raw).map(IpAddr::V6)
}

fn parse_strict_v4(text: &str) -> Option<Ipv4Addr> {
    let parts: Vec<&str> = text.split('.').collect();
    if parts.len() != 4 {
        return None;
    }
    let mut octets = [0u8; 4];
    for (i, part) in parts.iter().enumerate() {
        if part.is_empty() || part.len() > 3 || !part.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        // Reject octal-looking leading zeros such as "0177" or "00".
        if part.len() > 1 && part.starts_with('0') {
            return None;
        }
        let val: u16 = part.parse().ok()?;
        if val > 255 {
            return None;
        }
        octets[i] = val as u8;
    }
    Some(Ipv4Addr::from(octets))
}

fn parse_strict_v6(input: &str) -> Option<Ipv6Addr> {
    let mut text = input.trim();
    if text.starts_with('[') && text.ends_with(']') {
        text = &text[1..text.len() - 1];
    }
    if !text.contains(':') {
        return None;
    }
    // Strip optional zone index (%eth0).
    if let Some((addr_part, _zone)) = text.split_once('%') {
        text = addr_part;
    }
    let double_colon = text.find("::");
    if let Some(pos) = double_colon {
        if text[pos + 2..].contains("::") {
            return None;
        }
    }
    let (head, tail) = match double_colon {
        None => (text, ""),
        Some(pos) => (&text[..pos], &text[pos + 2..]),
    };
    let head_words = parse_v6_words(head)?;
    let tail_words = parse_v6_words(tail)?;
    let total = head_words.len() + tail_words.len();
    if double_colon.is_none() && total != 8 {
        return None;
    }
    if double_colon.is_some() && total > 7 {
        return None;
    }
    let mut words = [0u16; 8];
    for (i, &w) in head_words.iter().enumerate() {
        words[i] = w;
    }
    let tail_start = 8 - tail_words.len();
    for (i, &w) in tail_words.iter().enumerate() {
        words[tail_start + i] = w;
    }
    Some(Ipv6Addr::from(words))
}

fn parse_v6_words(part: &str) -> Option<Vec<u16>> {
    if part.is_empty() {
        return Some(Vec::new());
    }
    let groups: Vec<&str> = part.split(':').collect();
    let mut words = Vec::with_capacity(groups.len() + 1);
    for (i, group) in groups.iter().enumerate() {
        if i + 1 == groups.len() && group.contains('.') {
            let v4 = parse_strict_v4(group)?;
            let o = v4.octets();
            words.push(((o[0] as u16) << 8) | (o[1] as u16));
            words.push(((o[2] as u16) << 8) | (o[3] as u16));
        } else {
            if group.is_empty() || group.len() > 4 || !group.bytes().all(|b| b.is_ascii_hexdigit()) {
                return None;
            }
            words.push(u16::from_str_radix(group, 16).ok()?);
        }
    }
    Some(words)
}

/// Classifies an IP address per IANA special-purpose registries.
/// Anything not provably global unicast is classified as non-public.
pub fn classify_ip(ip: IpAddr) -> AddressClass {
    match ip {
        IpAddr::V4(v4) => classify_v4(v4),
        IpAddr::V6(v6) => classify_v6(v6),
    }
}

fn classify_v4(v4: Ipv4Addr) -> AddressClass {
    let [a, b, c, d] = v4.octets();
    match (a, b, c, d) {
        (0, _, _, _) => AddressClass::Unspecified,
        (10, _, _, _) => AddressClass::Private,
        (100, 64..=127, _, _) => AddressClass::SharedCgnat,
        (127, _, _, _) => AddressClass::Loopback,
        (169, 254, _, _) => AddressClass::LinkLocal,
        (172, 16..=31, _, _) => AddressClass::Private,
        (192, 0, 0, _) => AddressClass::Reserved,
        (192, 0, 2, _) => AddressClass::Documentation,
        (192, 88, 99, _) => AddressClass::Reserved,
        (192, 168, _, _) => AddressClass::Private,
        (198, 18..=19, _, _) => AddressClass::Benchmarking,
        (198, 51, 100, _) => AddressClass::Documentation,
        (203, 0, 113, _) => AddressClass::Documentation,
        (224..=239, _, _, _) => AddressClass::Multicast,
        (255, 255, 255, 255) => AddressClass::Broadcast,
        (240..=255, _, _, _) => AddressClass::Reserved,
        _ => AddressClass::Public,
    }
}

fn classify_v6(v6: Ipv6Addr) -> AddressClass {
    let seg = v6.segments();
    let all_zero = seg.iter().all(|&w| w == 0);
    if all_zero {
        return AddressClass::Unspecified;
    }
    if seg[0..7].iter().all(|&w| w == 0) && seg[7] == 1 {
        return AddressClass::Loopback;
    }
    let first_five_zero = seg[0..5].iter().all(|&w| w == 0);
    // Block all IPv4-mapped (::ffff:0:0/96), deprecated IPv4-compatible (::/96),
    // NAT64 (64:ff9b::/96, 64:ff9b:1::/48), and 6to4 (2002::/16) transition ranges.
    if first_five_zero && seg[5] == 0xffff {
        return AddressClass::Ipv4Mapped;
    }
    if first_five_zero && seg[5] == 0 {
        return AddressClass::Reserved;
    }
    if seg[0] == 0x0064 && seg[1] == 0xff9b && seg[2..6].iter().all(|&w| w == 0) {
        return AddressClass::Nat64;
    }
    if seg[0] == 0x0064 && seg[1] == 0xff9b && seg[2] == 1 {
        return AddressClass::Private;
    }
    if seg[0] == 0x2001 && seg[1] == 0x0db8 {
        return AddressClass::Documentation;
    }
    if seg[0] == 0x2001 && seg[1] < 0x0200 {
        return AddressClass::Reserved;
    }
    if seg[0] == 0x2002 {
        return AddressClass::SixToFour;
    }
    if (seg[0] & 0xfe00) == 0xfc00 {
        return AddressClass::UniqueLocal;
    }
    if (seg[0] & 0xffc0) == 0xfe80 {
        return AddressClass::LinkLocal;
    }
    if (seg[0] & 0xffc0) == 0xfec0 {
        return AddressClass::Private;
    }
    if (seg[0] & 0xff00) == 0xff00 {
        return AddressClass::Multicast;
    }
    if (seg[0] & 0xe000) == 0x2000 {
        return AddressClass::Public;
    }
    AddressClass::Reserved
}

/// Checks if a canonical host name is local-only or an obfuscated numeric IP encoding.
pub fn blocked_host_name(canonical: &str) -> Option<&'static str> {
    if canonical.is_empty()
        || canonical
            .bytes()
            .any(|b| b.is_ascii_whitespace() || b.is_ascii_control())
    {
        return Some("invalid host");
    }
    if canonical == "localhost" || canonical.ends_with(".localhost") {
        return Some("localhost");
    }
    if canonical.ends_with(".local") {
        return Some("mDNS name");
    }
    if canonical.ends_with(".internal")
        || canonical.ends_with(".home.arpa")
        || canonical.ends_with(".lan")
    {
        return Some("local-network name");
    }
    if !canonical.contains('.') {
        return Some("single-label name");
    }
    let labels: Vec<&str> = canonical.split('.').collect();
    if labels.iter().any(|l| l.is_empty()) {
        return Some("malformed host label");
    }
    let tld = *labels.last().unwrap_or(&"");
    if tld.bytes().all(|b| b.is_ascii_digit()) || tld.starts_with("0x") {
        return Some("non-canonical numeric host");
    }
    // Reject multi-label numeric/octal/hex obfuscated hosts such as 0177.0.0.1 or 0x7f.0.0.1.
    if labels.iter().all(|l| is_numeric_obfuscated_label(l)) {
        return Some("non-canonical numeric host");
    }
    None
}

fn is_numeric_obfuscated_label(label: &str) -> bool {
    if label.is_empty() {
        return false;
    }
    if let Some(hex_body) = label.strip_prefix("0x") {
        return !hex_body.is_empty() && hex_body.bytes().all(|b| b.is_ascii_hexdigit());
    }
    label.bytes().all(|b| b.is_ascii_digit())
}

/// Async DNS resolver abstraction so tests can deterministically verify DNS pinning and rebinding defense.
pub trait HostResolver: Send + Sync {
    fn resolve<'a>(
        &'a self,
        host: &'a str,
    ) -> Pin<Box<dyn Future<Output = Result<Vec<IpAddr>, String>> + Send + 'a>>;
}

/// Default system resolver backed by `tokio::net::lookup_host`.
#[derive(Debug, Default)]
pub struct TokioHostResolver;

impl HostResolver for TokioHostResolver {
    fn resolve<'a>(
        &'a self,
        host: &'a str,
    ) -> Pin<Box<dyn Future<Output = Result<Vec<IpAddr>, String>> + Send + 'a>> {
        Box::pin(async move {
            let addrs = tokio::net::lookup_host((host, 0))
                .await
                .map_err(|e| e.to_string())?;
            let ips: Vec<IpAddr> = addrs.map(|sa| sa.ip()).collect();
            if ips.is_empty() {
                Err(format!("no DNS records for {host}"))
            } else {
                Ok(ips)
            }
        })
    }
}

/// Validated target with pinned `SocketAddr`s; callers connect ONLY to `pinned_addrs`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PinnedTarget {
    pub host: String,
    pub port: u16,
    pub pinned_addrs: Vec<SocketAddr>,
}

/// Configuration for [`SsrfGuard`].
#[derive(Debug, Clone)]
pub struct SsrfPolicy {
    /// Daemon RPC / CDP / internal ports that are always blocked (even on allowlisted hosts).
    pub blocked_ports: HashSet<u16>,
    /// Optional explicitly user-allowed local hosts (empty by default).
    pub allowed_local_hosts: HashSet<String>,
    /// Optional user-configured outbound proxy (`http://[user:pass@]host:port` or `socks5://[user:pass@]host:port`).
    /// SSRF public-destination checks are ALWAYS enforced BEFORE tunneling via an upstream proxy.
    pub upstream_proxy: Option<String>,
}

impl Default for SsrfPolicy {
    fn default() -> Self {
        let mut blocked_ports = HashSet::new();
        // Port 0, default Chrome CDP TCP port 9222, and default Kira daemon ports.
        blocked_ports.insert(0);
        blocked_ports.insert(9222);
        blocked_ports.insert(7433);
        Self {
            blocked_ports,
            allowed_local_hosts: HashSet::new(),
            upstream_proxy: None,
        }
    }
}

/// Validates an optional user-configured outbound proxy URL (`http://` or `socks5://`).
pub fn validate_upstream_proxy_url(raw: &str) -> Result<Url, String> {
    let trimmed = raw.trim();
    let parsed = Url::parse(trimmed).map_err(|e| format!("invalid proxy URL: {e}"))?;
    match parsed.scheme() {
        "http" | "socks5" | "socks5h" => {}
        other => {
            return Err(format!(
                "unsupported proxy scheme '{other}' (expected http:// or socks5://)"
            ))
        }
    }
    if parsed.host_str().is_none() {
        return Err("proxy URL missing host".into());
    }
    if parsed.port_or_known_default().is_none() {
        return Err("proxy URL missing port".into());
    }
    Ok(parsed)
}

/// Resolves and validates outbound browser destinations, returning pinned socket addresses.
pub struct SsrfGuard {
    resolver: Arc<dyn HostResolver>,
    policy: SsrfPolicy,
}

impl SsrfGuard {
    pub fn new(resolver: Arc<dyn HostResolver>, policy: SsrfPolicy) -> Self {
        Self { resolver, policy }
    }

    pub fn with_system_resolver(policy: SsrfPolicy) -> Self {
        Self::new(Arc::new(TokioHostResolver), policy)
    }

    pub fn policy(&self) -> &SsrfPolicy {
        &self.policy
    }

    pub fn check_url_scheme(raw_url: &str) -> Result<Url, SsrfError> {
        let parsed = Url::parse(raw_url).map_err(|e| SsrfError::InvalidAuthority(e.to_string()))?;
        match parsed.scheme() {
            "http" | "https" => Ok(parsed),
            other => Err(SsrfError::UnsupportedScheme(other.to_string())),
        }
    }

    pub async fn check_url(&self, raw_url: &str) -> Result<PinnedTarget, SsrfError> {
        let parsed = Self::check_url_scheme(raw_url)?;
        let host = parsed
            .host_str()
            .ok_or_else(|| SsrfError::InvalidAuthority(raw_url.to_string()))?;
        let port = parsed
            .port_or_known_default()
            .ok_or_else(|| SsrfError::InvalidAuthority(raw_url.to_string()))?;
        self.check_and_resolve(host, port).await
    }

    /// Validates `raw_host:port`, resolves DNS once if needed, validates every IP is public,
    /// and returns pinned `SocketAddr`s.
    pub async fn check_and_resolve(&self, raw_host: &str, port: u16) -> Result<PinnedTarget, SsrfError> {
        let host = canonical_host(raw_host);
        if port == 0 || self.policy.blocked_ports.contains(&port) {
            return Err(SsrfError::BlockedPort { host, port });
        }

        let user_allowed = self.policy.allowed_local_hosts.contains(&host);
        let literal = parse_strict_ip(&host);
        if literal.is_none() && !user_allowed {
            if let Some(reason) = blocked_host_name(&host) {
                return Err(SsrfError::BlockedHostName {
                    host,
                    reason: reason.to_string(),
                });
            }
        }

        let ips = if let Some(ip) = literal {
            vec![ip]
        } else {
            self.resolver
                .resolve(&host)
                .await
                .map_err(|detail| SsrfError::ResolutionFailed {
                    host: host.clone(),
                    detail,
                })?
        };

        if ips.is_empty() {
            return Err(SsrfError::ResolutionFailed {
                host,
                detail: "empty DNS result".to_string(),
            });
        }

        if !user_allowed {
            for &ip in &ips {
                let class = classify_ip(ip);
                if !class.is_public() {
                    return Err(SsrfError::NonPublicAddress { host, class });
                }
            }
        }

        let mut seen = HashSet::new();
        let mut pinned_addrs = Vec::with_capacity(ips.len());
        for ip in ips {
            if seen.insert(ip) {
                pinned_addrs.push(SocketAddr::new(ip, port));
            }
        }

        Ok(PinnedTarget {
            host,
            port,
            pinned_addrs,
        })
    }
}

/// Running loopback HTTP/`CONNECT` proxy bound strictly to `127.0.0.1:<ephemeral>`.
pub struct SsrfProxyServer {
    local_addr: SocketAddr,
    shutdown_tx: watch::Sender<bool>,
    task: Option<tokio::task::JoinHandle<()>>,
}

impl SsrfProxyServer {
    /// Starts the proxy on `127.0.0.1:0` and automatically adds its own bound port to `blocked_ports`.
    pub async fn start(resolver: Arc<dyn HostResolver>, mut policy: SsrfPolicy) -> std::io::Result<Self> {
        let listener = TcpListener::bind(("127.0.0.1", 0)).await?;
        let local_addr = listener.local_addr()?;
        policy.blocked_ports.insert(local_addr.port());

        let guard = Arc::new(SsrfGuard::new(resolver, policy));
        let (shutdown_tx, mut shutdown_rx) = watch::channel(false);

        let task = tokio::spawn(async move {
            loop {
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() {
                            break;
                        }
                    }
                    accept_res = listener.accept() => {
                        let (stream, _peer) = match accept_res {
                            Ok(pair) => pair,
                            Err(err) => {
                                warn!("ssrf proxy accept error: {err}");
                                continue;
                            }
                        };
                        let guard = Arc::clone(&guard);
                        tokio::spawn(async move {
                            let io = TokioIo::new(stream);
                            let svc = service_fn(move |req| {
                                let guard = Arc::clone(&guard);
                                async move { Ok::<_, std::convert::Infallible>(handle_proxy_request(req, guard).await) }
                            });
                            if let Err(err) = server_http1::Builder::new()
                                .preserve_header_case(true)
                                .title_case_headers(true)
                                .serve_connection(io, svc)
                                .with_upgrades()
                                .await
                            {
                                debug!("ssrf proxy connection closed: {err}");
                            }
                        });
                    }
                }
            }
        });

        Ok(Self {
            local_addr,
            shutdown_tx,
            task: Some(task),
        })
    }

    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    pub fn proxy_url(&self) -> String {
        format!("http://{}", self.local_addr)
    }

    pub async fn shutdown(mut self) {
        let _ = self.shutdown_tx.send(true);
        if let Some(task) = self.task.take() {
            let _ = task.await;
        }
    }
}

impl Drop for SsrfProxyServer {
    fn drop(&mut self) {
        let _ = self.shutdown_tx.send(true);
        if let Some(task) = self.task.take() {
            task.abort();
        }
    }
}

fn empty_body() -> BoxBody {
    Empty::<Bytes>::new()
        .map_err(|never| match never {})
        .boxed()
}

fn full_body(msg: impl Into<Bytes>) -> BoxBody {
    Full::new(msg.into())
        .map_err(|never| match never {})
        .boxed()
}

fn forbidden_response(err: &SsrfError) -> Response<BoxBody> {
    let mut resp = Response::new(full_body(format!("Blocked by Kira SSRF guard: {err}")));
    *resp.status_mut() = StatusCode::FORBIDDEN;
    resp.headers_mut()
        .insert("x-kira-ssrf-blocked", HeaderValue::from_static("1"));
    resp
}

fn bad_gateway_response(detail: impl Into<String>) -> Response<BoxBody> {
    let mut resp = Response::new(full_body(detail.into()));
    *resp.status_mut() = StatusCode::BAD_GATEWAY;
    resp
}

async fn handle_proxy_request(
    req: Request<Incoming>,
    guard: Arc<SsrfGuard>,
) -> Response<BoxBody> {
    if req.method() == Method::CONNECT {
        return handle_connect(req, guard).await;
    }
    handle_plain_http(req, guard).await
}

fn parse_connect_authority(uri: &Uri) -> Result<(String, u16), SsrfError> {
    let authority = uri
        .authority()
        .ok_or_else(|| SsrfError::InvalidAuthority(uri.to_string()))?;
    let host = authority.host().to_string();
    let port = authority.port_u16().unwrap_or(443);
    Ok((host, port))
}

async fn handle_connect(req: Request<Incoming>, guard: Arc<SsrfGuard>) -> Response<BoxBody> {
    let (host, port) = match parse_connect_authority(req.uri()) {
        Ok(hp) => hp,
        Err(err) => return forbidden_response(&err),
    };

    let pinned = match guard.check_and_resolve(&host, port).await {
        Ok(p) => p,
        Err(err) => {
            debug!("SSRF CONNECT blocked for {host}:{port}: {err}");
            return forbidden_response(&err);
        }
    };

    // Connect either through the explicitly configured outbound proxy (after SSRF validation!)
    // or directly to validated pinned SocketAddr(s) — zero second DNS lookup.
    let upstream = match connect_target(&pinned, guard.policy().upstream_proxy.as_deref()).await {
        Ok(s) => s,
        Err(err) => return bad_gateway_response(format!("upstream connect failed: {err}")),
    };

    tokio::spawn(async move {
        match hyper::upgrade::on(req).await {
            Ok(upgraded) => {
                let mut client_io = TokioIo::new(upgraded);
                let mut upstream_io = upstream;
                let _ = copy_bidirectional(&mut client_io, &mut upstream_io).await;
            }
            Err(err) => {
                debug!("CONNECT upgrade error: {err}");
            }
        }
    });

    Response::new(empty_body())
}

async fn handle_plain_http(mut req: Request<Incoming>, guard: Arc<SsrfGuard>) -> Response<BoxBody> {
    if let Some(scheme) = req.uri().scheme_str() {
        if !scheme.eq_ignore_ascii_case("http") {
            return forbidden_response(&SsrfError::UnsupportedScheme(scheme.to_string()));
        }
    }

    let (host, port) = if let Some(auth) = req.uri().authority() {
        (auth.host().to_string(), auth.port_u16().unwrap_or(80))
    } else if let Some(host_hdr) = req.headers().get(hyper::header::HOST) {
        let host_str = match host_hdr.to_str() {
            Ok(s) => s,
            Err(_) => return forbidden_response(&SsrfError::InvalidAuthority("invalid Host header".into())),
        };
        match parse_host_port(host_str, 80) {
            Ok(hp) => hp,
            Err(err) => return forbidden_response(&err),
        }
    } else {
        return forbidden_response(&SsrfError::InvalidAuthority("missing authority".into()));
    };

    let pinned = match guard.check_and_resolve(&host, port).await {
        Ok(p) => p,
        Err(err) => {
            debug!("SSRF HTTP blocked for {host}:{port}: {err}");
            return forbidden_response(&err);
        }
    };

    let upstream = match connect_target(&pinned, guard.policy().upstream_proxy.as_deref()).await {
        Ok(s) => s,
        Err(err) => return bad_gateway_response(format!("upstream connect failed: {err}")),
    };

    // Rewrite absolute-form proxy URI to origin-form path + query.
    let path_and_query = req
        .uri()
        .path_and_query()
        .map(|pq| pq.as_str())
        .unwrap_or("/");
    if let Ok(origin_uri) = path_and_query.parse::<Uri>() {
        *req.uri_mut() = origin_uri;
    }

    // Strip proxy-specific hop-by-hop headers.
    req.headers_mut().remove("proxy-connection");
    req.headers_mut().remove("proxy-authorization");

    if !req.headers().contains_key(hyper::header::HOST) {
        let host_val = if port == 80 {
            pinned.host.clone()
        } else {
            format!("{}:{}", pinned.host, port)
        };
        if let Ok(hv) = HeaderValue::from_str(&host_val) {
            req.headers_mut().insert(hyper::header::HOST, hv);
        }
    }

    let io = TokioIo::new(upstream);
    let (mut sender, conn) = match hyper::client::conn::http1::Builder::new()
        .preserve_header_case(true)
        .title_case_headers(true)
        .handshake(io)
        .await
    {
        Ok(pair) => pair,
        Err(err) => return bad_gateway_response(format!("upstream handshake failed: {err}")),
    };

    tokio::spawn(async move {
        let _ = conn.await;
    });

    match sender.send_request(req).await {
        Ok(resp) => resp.map(|b| b.boxed()),
        Err(err) => bad_gateway_response(format!("upstream request failed: {err}")),
    }
}

fn parse_host_port(raw: &str, default_port: u16) -> Result<(String, u16), SsrfError> {
    let trimmed = raw.trim();
    if trimmed.starts_with('[') {
        let end = trimmed
            .find(']')
            .ok_or_else(|| SsrfError::InvalidAuthority(raw.to_string()))?;
        let host = &trimmed[1..end];
        let rest = &trimmed[end + 1..];
        let port = if let Some(p) = rest.strip_prefix(':') {
            p.parse::<u16>()
                .map_err(|_| SsrfError::InvalidAuthority(raw.to_string()))?
        } else if rest.is_empty() {
            default_port
        } else {
            return Err(SsrfError::InvalidAuthority(raw.to_string()));
        };
        Ok((host.to_string(), port))
    } else if let Some((h, p)) = trimmed.rsplit_once(':') {
        let port = p
            .parse::<u16>()
            .map_err(|_| SsrfError::InvalidAuthority(raw.to_string()))?;
        Ok((h.to_string(), port))
    } else {
        Ok((trimmed.to_string(), default_port))
    }
}

const UPSTREAM_CONNECT_TIMEOUT: Duration = Duration::from_secs(15);
const UPSTREAM_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(15);

fn percent_decode_bytes(input: &str) -> Vec<u8> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hi = (bytes[i + 1] as char).to_digit(16);
            let lo = (bytes[i + 2] as char).to_digit(16);
            if let (Some(h), Some(l)) = (hi, lo) {
                out.push(((h << 4) | l) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    out
}

fn format_pinned_authority(addr: SocketAddr) -> String {
    match addr.ip() {
        IpAddr::V4(v4) => format!("{v4}:{}", addr.port()),
        IpAddr::V6(v6) => format!("[{v6}]:{}", addr.port()),
    }
}

async fn connect_target(
    pinned: &PinnedTarget,
    upstream_proxy: Option<&str>,
) -> std::io::Result<TcpStream> {
    if let Some(raw_proxy) = upstream_proxy.map(str::trim).filter(|s| !s.is_empty()) {
        let mut last_err = None;
        for &addr in &pinned.pinned_addrs {
            match connect_via_upstream_proxy(raw_proxy, addr).await {
                Ok(stream) => return Ok(stream),
                Err(err) => last_err = Some(err),
            }
        }
        return Err(last_err.unwrap_or_else(|| {
            std::io::Error::new(std::io::ErrorKind::AddrNotAvailable, "no pinned addresses")
        }));
    }
    connect_pinned(&pinned.pinned_addrs).await
}

async fn connect_via_upstream_proxy(
    raw_proxy: &str,
    target_addr: SocketAddr,
) -> std::io::Result<TcpStream> {
    let parsed = validate_upstream_proxy_url(raw_proxy)
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidInput, e))?;
    let proxy_host = parsed.host_str().unwrap_or_default().to_string();
    let proxy_port = parsed.port_or_known_default().unwrap_or(8080);
    let mut stream = tokio::time::timeout(
        UPSTREAM_CONNECT_TIMEOUT,
        TcpStream::connect((proxy_host.as_str(), proxy_port)),
    )
    .await
    .map_err(|_| std::io::Error::new(std::io::ErrorKind::TimedOut, "upstream proxy connect timed out"))??;

    let handshake = async {
        match parsed.scheme() {
            "http" => {
                let target_authority = format_pinned_authority(target_addr);
                let mut req = format!(
                    "CONNECT {target_authority} HTTP/1.1\r\nHost: {target_authority}\r\nProxy-Connection: Keep-Alive\r\n"
                );
                if !parsed.username().is_empty() || parsed.password().is_some() {
                    let mut creds = percent_decode_bytes(parsed.username());
                    creds.push(b':');
                    creds.extend_from_slice(&percent_decode_bytes(parsed.password().unwrap_or("")));
                    let encoded = BASE64.encode(&creds);
                    req.push_str(&format!("Proxy-Authorization: Basic {encoded}\r\n"));
                }
                req.push_str("\r\n");
                stream.write_all(req.as_bytes()).await?;

                let mut buf = Vec::with_capacity(512);
                let mut byte = [0u8; 1];
                while buf.len() < 8192 {
                    let n = stream.read(&mut byte).await?;
                    if n == 0 {
                        return Err(std::io::Error::new(
                            std::io::ErrorKind::UnexpectedEof,
                            "upstream HTTP proxy closed during CONNECT",
                        ));
                    }
                    buf.push(byte[0]);
                    if buf.ends_with(b"\r\n\r\n") {
                        break;
                    }
                }
                if !buf.ends_with(b"\r\n\r\n") {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::InvalidData,
                        "upstream HTTP proxy CONNECT header exceeded limit",
                    ));
                }
                let status_line = String::from_utf8_lossy(&buf)
                    .lines()
                    .next()
                    .unwrap_or("")
                    .trim()
                    .to_string();
                let mut parts = status_line.split_whitespace();
                let proto = parts.next().unwrap_or("");
                let code = parts.next().unwrap_or("");
                if !proto.starts_with("HTTP/") || code != "200" {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::PermissionDenied,
                        format!("upstream HTTP proxy CONNECT rejected: {status_line}"),
                    ));
                }
                Ok(stream)
            }
            "socks5" | "socks5h" => {
                let has_auth = !parsed.username().is_empty() || parsed.password().is_some();
                if has_auth {
                    stream.write_all(&[0x05, 0x02, 0x00, 0x02]).await?;
                } else {
                    stream.write_all(&[0x05, 0x01, 0x00]).await?;
                }
                let mut greet = [0u8; 2];
                stream.read_exact(&mut greet).await?;
                if greet[0] != 0x05 {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::InvalidData,
                        "invalid SOCKS5 server greeting",
                    ));
                }
                match greet[1] {
                    0x00 => {}
                    0x02 if has_auth => {
                        let user = percent_decode_bytes(parsed.username());
                        let pass = percent_decode_bytes(parsed.password().unwrap_or(""));
                        if user.len() > 255 || pass.len() > 255 {
                            return Err(std::io::Error::new(
                                std::io::ErrorKind::InvalidInput,
                                "SOCKS5 credentials exceed 255 bytes",
                            ));
                        }
                        let mut auth_msg = Vec::with_capacity(3 + user.len() + pass.len());
                        auth_msg.push(0x01);
                        auth_msg.push(user.len() as u8);
                        auth_msg.extend_from_slice(&user);
                        auth_msg.push(pass.len() as u8);
                        auth_msg.extend_from_slice(&pass);
                        stream.write_all(&auth_msg).await?;
                        let mut auth_resp = [0u8; 2];
                        stream.read_exact(&mut auth_resp).await?;
                        if auth_resp[1] != 0x00 {
                            return Err(std::io::Error::new(
                                std::io::ErrorKind::PermissionDenied,
                                "SOCKS5 authentication failed",
                            ));
                        }
                    }
                    other => {
                        return Err(std::io::Error::new(
                            std::io::ErrorKind::PermissionDenied,
                            format!("unsupported SOCKS5 auth method: 0x{other:02x}"),
                        ));
                    }
                }
                // Send validated pinned IP directly (ATYP 0x01 IPv4 / 0x04 IPv6) so the upstream
                // proxy cannot perform a second DNS lookup susceptible to DNS rebinding.
                let mut req = Vec::with_capacity(22);
                match target_addr.ip() {
                    IpAddr::V4(v4) => {
                        req.extend_from_slice(&[0x05, 0x01, 0x00, 0x01]);
                        req.extend_from_slice(&v4.octets());
                    }
                    IpAddr::V6(v6) => {
                        req.extend_from_slice(&[0x05, 0x01, 0x00, 0x04]);
                        req.extend_from_slice(&v6.octets());
                    }
                }
                req.extend_from_slice(&target_addr.port().to_be_bytes());
                stream.write_all(&req).await?;

                let mut head = [0u8; 4];
                stream.read_exact(&mut head).await?;
                if head[0] != 0x05 || head[1] != 0x00 {
                    return Err(std::io::Error::new(
                        std::io::ErrorKind::ConnectionRefused,
                        format!("SOCKS5 CONNECT failed with reply code 0x{:02x}", head[1]),
                    ));
                }
                match head[3] {
                    0x01 => {
                        let mut skip = [0u8; 6];
                        stream.read_exact(&mut skip).await?;
                    }
                    0x03 => {
                        let mut len = [0u8; 1];
                        stream.read_exact(&mut len).await?;
                        let mut skip = vec![0u8; len[0] as usize + 2];
                        stream.read_exact(&mut skip).await?;
                    }
                    0x04 => {
                        let mut skip = [0u8; 18];
                        stream.read_exact(&mut skip).await?;
                    }
                    _ => {}
                }
                Ok(stream)
            }
            other => Err(std::io::Error::new(
                std::io::ErrorKind::InvalidInput,
                format!("unsupported upstream proxy scheme: {other}"),
            )),
        }
    };

    tokio::time::timeout(UPSTREAM_HANDSHAKE_TIMEOUT, handshake)
        .await
        .map_err(|_| {
            std::io::Error::new(
                std::io::ErrorKind::TimedOut,
                "upstream proxy handshake timed out",
            )
        })?
}

async fn connect_pinned(addrs: &[SocketAddr]) -> std::io::Result<TcpStream> {
    let mut last_err = None;
    for &addr in addrs {
        match tokio::time::timeout(UPSTREAM_CONNECT_TIMEOUT, TcpStream::connect(addr)).await {
            Ok(Ok(stream)) => return Ok(stream),
            Ok(Err(err)) => last_err = Some(err),
            Err(_) => {
                last_err = Some(std::io::Error::new(
                    std::io::ErrorKind::TimedOut,
                    "upstream connect timed out",
                ))
            }
        }
    }
    Err(last_err.unwrap_or_else(|| std::io::Error::new(std::io::ErrorKind::AddrNotAvailable, "no pinned addresses")))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    struct MapResolver {
        entries: HashMap<String, Vec<IpAddr>>,
        lookups: AtomicUsize,
    }

    impl MapResolver {
        fn new(entries: Vec<(&str, Vec<&str>)>) -> Self {
            let map = entries
                .into_iter()
                .map(|(k, ips)| {
                    (
                        k.to_string(),
                        ips.into_iter()
                            .map(|ip| parse_strict_ip(ip).expect("valid test ip"))
                            .collect(),
                    )
                })
                .collect();
            Self {
                entries: map,
                lookups: AtomicUsize::new(0),
            }
        }
    }

    impl HostResolver for MapResolver {
        fn resolve<'a>(
            &'a self,
            host: &'a str,
        ) -> Pin<Box<dyn Future<Output = Result<Vec<IpAddr>, String>> + Send + 'a>> {
            Box::pin(async move {
                self.lookups.fetch_add(1, Ordering::SeqCst);
                self.entries
                    .get(host)
                    .cloned()
                    .ok_or_else(|| format!("NXDOMAIN {host}"))
            })
        }
    }

    #[tokio::test]
    async fn blocks_all_non_public_ipv4_ipv6_and_obfuscated_hosts() {
        let resolver = Arc::new(MapResolver::new(vec![
            ("public.example.com", vec!["93.184.215.14"]),
            (
                "dual.example.com",
                vec!["93.184.215.14", "2606:2800:21f:cb07:6820:80da:af6b:8b2c"],
            ),
            ("poisoned.example.com", vec!["93.184.215.14", "10.0.0.5"]),
            ("metadata.example.com", vec!["169.254.169.254"]),
            ("v6loop.example.com", vec!["::1"]),
        ]));
        let guard = SsrfGuard::new(resolver, SsrfPolicy::default());

        // Non-public IPv4 literals
        for ip in [
            "0.0.0.0",
            "10.0.0.1",
            "100.64.0.1",
            "127.0.0.1",
            "169.254.169.254",
            "172.16.0.1",
            "192.168.1.1",
            "224.0.0.1",
            "240.0.0.1",
            "255.255.255.255",
        ] {
            let err = guard.check_and_resolve(ip, 443).await.unwrap_err();
            assert!(
                matches!(err, SsrfError::NonPublicAddress { .. }),
                "expected NonPublicAddress for {ip}, got {err:?}"
            );
        }

        // Non-public IPv6 literals including mapped/NAT64/6to4
        for ip in [
            "::",
            "::1",
            "fc00::1",
            "fd12:3456::1",
            "fe80::1",
            "::ffff:127.0.0.1",
            "::ffff:8.8.8.8",
            "64:ff9b::10.0.0.1",
            "64:ff9b::8.8.8.8",
            "2002:7f00:0001::1",
            "2001:db8::1",
            "ff02::1",
        ] {
            let err = guard.check_and_resolve(ip, 443).await.unwrap_err();
            assert!(
                matches!(err, SsrfError::NonPublicAddress { .. }),
                "expected NonPublicAddress for {ip}, got {err:?}"
            );
        }

        // Local suffixes, single-label, and octal/hex/integer obfuscated hosts
        for host in [
            "localhost",
            "api.localhost",
            "printer.local",
            "metadata.google.internal",
            "nas.home.arpa",
            "router.lan",
            "intranet",
            "2130706433",
            "0177.0.0.1",
            "0x7f.0.0.1",
            "0x7f.1",
            "127.1",
            "0x7f000001",
        ] {
            let err = guard.check_and_resolve(host, 443).await.unwrap_err();
            assert!(
                matches!(err, SsrfError::BlockedHostName { .. }),
                "expected BlockedHostName for {host}, got {err:?}"
            );
        }

        // Poisoned / internal DNS answers
        for host in ["poisoned.example.com", "metadata.example.com", "v6loop.example.com"] {
            let err = guard.check_and_resolve(host, 443).await.unwrap_err();
            assert!(
                matches!(err, SsrfError::NonPublicAddress { .. }),
                "expected NonPublicAddress for {host}, got {err:?}"
            );
        }

        // Daemon ports always blocked even for public hosts
        assert!(matches!(
            guard.check_and_resolve("public.example.com", 7433).await,
            Err(SsrfError::BlockedPort { port: 7433, .. })
        ));
        assert!(matches!(
            guard.check_and_resolve("public.example.com", 9222).await,
            Err(SsrfError::BlockedPort { port: 9222, .. })
        ));

        // Valid public host returns pinned SocketAddrs
        let pinned = guard.check_and_resolve("Dual.Example.Com.", 443).await.unwrap();
        assert_eq!(pinned.host, "dual.example.com");
        assert_eq!(pinned.port, 443);
        assert_eq!(pinned.pinned_addrs.len(), 2);
        assert_eq!(
            pinned.pinned_addrs[0],
            SocketAddr::new(IpAddr::V4(Ipv4Addr::new(93, 184, 215, 14)), 443)
        );
    }

    #[tokio::test]
    async fn live_proxy_rejects_ssrf_with_403_and_pins_single_dns_lookup() {
        // Start a tiny mock upstream server on loopback, allowlisting only a synthetic test host
        // whose resolver switches answers on a second call to prove single-lookup pinning!
        let upstream = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let upstream_port = upstream.local_addr().unwrap().port();
        tokio::spawn(async move {
            if let Ok((mut s, _)) = upstream.accept().await {
                let mut buf = [0u8; 256];
                let _ = s.read(&mut buf).await;
                let _ = s
                    .write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\npong")
                    .await;
            }
        });

        struct RebindAttemptResolver {
            calls: AtomicUsize,
        }
        impl HostResolver for RebindAttemptResolver {
            fn resolve<'a>(
                &'a self,
                host: &'a str,
            ) -> Pin<Box<dyn Future<Output = Result<Vec<IpAddr>, String>> + Send + 'a>> {
                Box::pin(async move {
                    let n = self.calls.fetch_add(1, Ordering::SeqCst);
                    if host == "pinned-ok.test" && n == 0 {
                        Ok(vec![IpAddr::V4(Ipv4Addr::new(127, 0, 0, 1))])
                    } else {
                        Ok(vec![IpAddr::V4(Ipv4Addr::new(169, 254, 169, 254))])
                    }
                })
            }
        }

        let resolver = Arc::new(RebindAttemptResolver {
            calls: AtomicUsize::new(0),
        });
        let mut policy = SsrfPolicy::default();
        policy
            .allowed_local_hosts
            .insert("pinned-ok.test".to_string());

        let proxy = SsrfProxyServer::start(resolver.clone(), policy)
            .await
            .unwrap();
        let proxy_addr = proxy.local_addr();

        // 1. CONNECT to 169.254.169.254:80 must be rejected with 403
        {
            let mut client = TcpStream::connect(proxy_addr).await.unwrap();
            client
                .write_all(b"CONNECT 169.254.169.254:80 HTTP/1.1\r\nHost: 169.254.169.254:80\r\n\r\n")
                .await
                .unwrap();
            let mut resp = vec![0u8; 512];
            let n = client.read(&mut resp).await.unwrap();
            let text = String::from_utf8_lossy(&resp[..n]);
            assert!(text.starts_with("HTTP/1.1 403"), "unexpected: {text}");
            assert!(text.to_ascii_lowercase().contains("x-kira-ssrf-blocked: 1"));
        }

        // 2. Plain HTTP to 127.0.0.1 must be rejected with 403
        {
            let mut client = TcpStream::connect(proxy_addr).await.unwrap();
            client
                .write_all(b"GET http://127.0.0.1:80/ HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                .await
                .unwrap();
            let mut resp = vec![0u8; 512];
            let n = client.read(&mut resp).await.unwrap();
            let text = String::from_utf8_lossy(&resp[..n]);
            assert!(text.starts_with("HTTP/1.1 403"), "unexpected: {text}");
        }

        // 3. Plain HTTP to pinned-ok.test hits upstream on first & ONLY DNS resolution
        {
            let mut client = TcpStream::connect(proxy_addr).await.unwrap();
            let req = format!(
                "GET http://pinned-ok.test:{upstream_port}/ping HTTP/1.1\r\nHost: pinned-ok.test:{upstream_port}\r\nConnection: close\r\n\r\n"
            );
            client.write_all(req.as_bytes()).await.unwrap();
            let mut resp = Vec::new();
            client.read_to_end(&mut resp).await.unwrap();
            let text = String::from_utf8_lossy(&resp);
            assert!(text.contains("200 OK") && text.ends_with("pong"), "unexpected: {text}");
            assert_eq!(resolver.calls.load(Ordering::SeqCst), 1, "DNS must be resolved exactly once");
        }

        // 4. Proxy's own bound port is automatically blocked against recursive SSRF loops
        {
            let mut client = TcpStream::connect(proxy_addr).await.unwrap();
            let req = format!(
                "CONNECT pinned-ok.test:{} HTTP/1.1\r\nHost: pinned-ok.test:{}\r\n\r\n",
                proxy_addr.port(),
                proxy_addr.port()
            );
            client.write_all(req.as_bytes()).await.unwrap();
            let mut resp = vec![0u8; 512];
            let n = client.read(&mut resp).await.unwrap();
            let text = String::from_utf8_lossy(&resp[..n]);
            assert!(text.starts_with("HTTP/1.1 403"), "proxy self-loop must be 403, got: {text}");
        }

        proxy.shutdown().await;
    }

    #[tokio::test]
    async fn live_proxy_connect_tunnel_pins_single_dns_lookup() {
        let echo = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let echo_port = echo.local_addr().unwrap().port();
        tokio::spawn(async move {
            if let Ok((mut s, _)) = echo.accept().await {
                let mut buf = [0u8; 64];
                if let Ok(n) = s.read(&mut buf).await {
                    let _ = s.write_all(&buf[..n]).await;
                }
            }
        });

        struct OneShotResolver {
            calls: AtomicUsize,
        }
        impl HostResolver for OneShotResolver {
            fn resolve<'a>(
                &'a self,
                _host: &'a str,
            ) -> Pin<Box<dyn Future<Output = Result<Vec<IpAddr>, String>> + Send + 'a>> {
                Box::pin(async move {
                    let n = self.calls.fetch_add(1, Ordering::SeqCst);
                    if n == 0 {
                        Ok(vec![IpAddr::V4(Ipv4Addr::new(127, 0, 0, 1))])
                    } else {
                        Err("unexpected second DNS lookup".into())
                    }
                })
            }
        }

        let resolver = Arc::new(OneShotResolver {
            calls: AtomicUsize::new(0),
        });
        let mut policy = SsrfPolicy::default();
        policy.allowed_local_hosts.insert("tunnel.test".to_string());

        let proxy = SsrfProxyServer::start(resolver.clone(), policy)
            .await
            .unwrap();
        let mut client = TcpStream::connect(proxy.local_addr()).await.unwrap();
        let connect_req = format!(
            "CONNECT tunnel.test:{echo_port} HTTP/1.1\r\nHost: tunnel.test:{echo_port}\r\n\r\n"
        );
        client.write_all(connect_req.as_bytes()).await.unwrap();
        let mut hdr = vec![0u8; 128];
        let n = client.read(&mut hdr).await.unwrap();
        let hdr_text = String::from_utf8_lossy(&hdr[..n]);
        assert!(hdr_text.starts_with("HTTP/1.1 200"), "expected 200 CONNECT, got {hdr_text}");

        client.write_all(b"hello-pinned").await.unwrap();
        let mut echoed = [0u8; 12];
        client.read_exact(&mut echoed).await.unwrap();
        assert_eq!(&echoed, b"hello-pinned");
        assert_eq!(resolver.calls.load(Ordering::SeqCst), 1);

        proxy.shutdown().await;
    }

    #[test]
    fn validates_optional_upstream_proxy_urls() {
        assert!(validate_upstream_proxy_url("http://proxy.example.com:8080").is_ok());
        assert!(validate_upstream_proxy_url("http://user:pass@proxy.example.com:8080").is_ok());
        assert!(validate_upstream_proxy_url("socks5://127.0.0.1:1080").is_ok());
        assert!(validate_upstream_proxy_url("socks5h://user:pass@proxy.example.com:1080").is_ok());
        assert!(validate_upstream_proxy_url("ftp://proxy.example.com:21").is_err());
        assert!(validate_upstream_proxy_url("not-a-url").is_err());
    }
}
