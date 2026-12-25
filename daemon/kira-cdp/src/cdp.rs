//! Pure-Rust asynchronous Chrome DevTools Protocol (CDP) client.
//!
//! Primary transport is `--remote-debugging-pipe` (`\0`-framed JSON over Unix `fd 3`/`fd 4` pipes
//! with ZERO TCP port exposure). An optional plain WebSocket transport (`tokio-tungstenite`, no
//! OpenSSL) is also provided for mock and integration tests.

use std::collections::HashMap;
use std::os::fd::OwnedFd;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use nix::fcntl::{fcntl, FcntlArg, OFlag};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use thiserror::Error;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::unix::pipe::{Receiver as PipeReceiver, Sender as PipeSender};
use tokio::sync::{broadcast, mpsc, oneshot, Mutex};
use tokio::task::JoinHandle;
use tokio_tungstenite::tungstenite::Message;
use tracing::{debug, warn};

const MAX_CDP_MESSAGE_BYTES: usize = 32 * 1024 * 1024;
const DEFAULT_COMMAND_TIMEOUT: Duration = Duration::from_secs(30);

#[derive(Debug, Error)]
pub enum CdpError {
    #[error("CDP transport I/O error: {0}")]
    Io(#[from] std::io::Error),
    #[error("CDP JSON error: {0}")]
    Json(#[from] serde_json::Error),
    #[error("CDP WebSocket error: {0}")]
    WebSocket(String),
    #[error("CDP protocol error {code}: {message}")]
    Protocol { code: i64, message: String },
    #[error("CDP command timed out: {0}")]
    Timeout(String),
    #[error("CDP transport closed")]
    Closed,
    #[error("blocked URL scheme: {0}")]
    BlockedScheme(String),
}

/// Incoming asynchronous CDP event notification.
#[derive(Debug, Clone)]
pub struct CdpEvent {
    pub method: String,
    pub params: Value,
    pub session_id: Option<String>,
}

/// Returns `true` only for safe navigation/fetch schemes (`http:`, `https:`, `about:blank`).
/// Explicitly rejects `file://`, `chrome://`, `javascript:`, `devtools://`, `view-source:`,
/// `chrome-extension://`, `chrome-untrusted://`, `ftp://`, `gopher://`, and `data:` top-level.
pub fn is_scheme_allowed(raw_url: &str) -> bool {
    let trimmed = raw_url.trim();
    if trimmed.eq_ignore_ascii_case("about:blank") {
        return true;
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower.starts_with("http://") || lower.starts_with("https://") {
        return true;
    }
    false
}

/// Sub-resource scheme check for `Fetch.requestPaused`: allows `http:`, `https:`, `blob:`, `data:`
/// (for inline images/fonts) while strictly blocking `file:`, `chrome:`, `chrome-extension:`,
/// `chrome-untrusted:`, `devtools:`, `javascript:`, `view-source:`, `ftp:`, `gopher:`.
pub fn is_fetch_request_scheme_allowed(raw_url: &str) -> bool {
    let lower = raw_url.trim().to_ascii_lowercase();
    for forbidden in [
        "file:",
        "chrome:",
        "chrome-extension:",
        "chrome-untrusted:",
        "devtools:",
        "javascript:",
        "view-source:",
        "ftp:",
        "gopher:",
        "filesystem:",
    ] {
        if lower.starts_with(forbidden) {
            return false;
        }
    }
    if lower.starts_with("data:image/svg") {
        return false;
    }
    lower.starts_with("http://")
        || lower.starts_with("https://")
        || lower.starts_with("about:blank")
        || lower.starts_with("blob:http://")
        || lower.starts_with("blob:https://")
        || lower.starts_with("data:image/")
        || lower.starts_with("data:font/")
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MouseEventParams {
    pub event_type: String,
    pub x: f64,
    pub y: f64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub button: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub click_count: Option<i32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub delta_x: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub delta_y: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub modifiers: Option<i32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TouchPoint {
    pub x: f64,
    pub y: f64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub radius_x: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub radius_y: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub force: Option<f64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub id: Option<i32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct KeyEventParams {
    pub event_type: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub key: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub code: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub text: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub windows_virtual_key_code: Option<i32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub modifiers: Option<i32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CookieParam {
    pub name: String,
    pub value: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub domain: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub path: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub secure: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub http_only: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub same_site: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub expires: Option<f64>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ViewportClip {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
    pub scale: f64,
}

type PendingMap = Arc<Mutex<HashMap<u64, oneshot::Sender<Result<Value, CdpError>>>>>;
type FetchEventSlot = Arc<std::sync::Mutex<Option<mpsc::UnboundedSender<CdpEvent>>>>;

/// Multiplexed async CDP client usable over Unix `--remote-debugging-pipe` or WebSocket.
pub struct CdpClient {
    next_id: AtomicU64,
    closed: Arc<AtomicBool>,
    outbound_tx: mpsc::Sender<String>,
    pending: PendingMap,
    events_tx: broadcast::Sender<CdpEvent>,
    fetch_tx: FetchEventSlot,
    command_timeout: Duration,
    tasks: Mutex<Vec<JoinHandle<()>>>,
}

impl CdpClient {
    /// Returns `true` once the underlying pipe/WebSocket reader or writer has terminated.
    pub fn is_closed(&self) -> bool {
        self.closed.load(Ordering::Acquire) || self.outbound_tx.is_closed()
    }

    /// Connects a CDP client over `\0`-framed Unix pipes (`write_fd` -> Chrome fd 3, `read_fd` <- Chrome fd 4).
    pub fn from_pipe_fds(write_fd: OwnedFd, read_fd: OwnedFd) -> Result<Arc<Self>, CdpError> {
        set_nonblocking(&write_fd)?;
        set_nonblocking(&read_fd)?;
        let mut pipe_tx = PipeSender::from_owned_fd(write_fd)?;
        let mut pipe_rx = PipeReceiver::from_owned_fd(read_fd)?;

        let (outbound_tx, mut outbound_rx) = mpsc::channel::<String>(256);
        let pending: PendingMap = Arc::new(Mutex::new(HashMap::new()));
        let (events_tx, _) = broadcast::channel::<CdpEvent>(512);
        let fetch_tx: FetchEventSlot = Arc::new(std::sync::Mutex::new(None));
        let closed = Arc::new(AtomicBool::new(false));

        let pending_reader = Arc::clone(&pending);
        let events_reader = events_tx.clone();
        let fetch_reader = Arc::clone(&fetch_tx);
        let closed_writer = Arc::clone(&closed);
        let closed_reader = Arc::clone(&closed);

        let writer_task = tokio::spawn(async move {
            while let Some(msg) = outbound_rx.recv().await {
                let mut bytes = msg.into_bytes();
                bytes.push(0u8); // Chrome pipe framing delimiter
                if let Err(err) = pipe_tx.write_all(&bytes).await {
                    debug!("CDP pipe writer exited: {err}");
                    break;
                }
                if let Err(err) = pipe_tx.flush().await {
                    debug!("CDP pipe flush exited: {err}");
                    break;
                }
            }
            closed_writer.store(true, Ordering::Release);
        });

        let reader_task = tokio::spawn(async move {
            let mut buf = Vec::with_capacity(64 * 1024);
            let mut scan_offset = 0usize;
            let mut chunk = [0u8; 16 * 1024];
            loop {
                match pipe_rx.read(&mut chunk).await {
                    Ok(0) => break,
                    Ok(n) => {
                        buf.extend_from_slice(&chunk[..n]);
                        if buf.len() > MAX_CDP_MESSAGE_BYTES {
                            warn!("CDP pipe frame exceeded max size; dropping connection");
                            break;
                        }
                        while let Some(rel_nul) = buf[scan_offset..].iter().position(|&b| b == 0) {
                            let nul_pos = scan_offset + rel_nul;
                            let frame: Vec<u8> = buf.drain(..=nul_pos).collect();
                            scan_offset = 0;
                            let payload = &frame[..frame.len() - 1];
                            if !payload.is_empty() {
                                if let Ok(text) = std::str::from_utf8(payload) {
                                    dispatch_incoming(
                                        text,
                                        &pending_reader,
                                        &events_reader,
                                        &fetch_reader,
                                    )
                                    .await;
                                }
                            }
                        }
                        scan_offset = buf.len();
                    }
                    Err(err) => {
                        debug!("CDP pipe reader exited: {err}");
                        break;
                    }
                }
            }
            closed_reader.store(true, Ordering::Release);
            fail_all_pending(&pending_reader).await;
        });

        Ok(Arc::new(Self {
            next_id: AtomicU64::new(1),
            closed,
            outbound_tx,
            pending,
            events_tx,
            fetch_tx,
            command_timeout: DEFAULT_COMMAND_TIMEOUT,
            tasks: Mutex::new(vec![writer_task, reader_task]),
        }))
    }

    /// Connects a CDP client over plain WebSocket (`ws://...`) — intended for unit & mock tests.
    pub async fn connect_ws(ws_url: &str) -> Result<Arc<Self>, CdpError> {
        let (ws_stream, _) = tokio_tungstenite::connect_async(ws_url)
            .await
            .map_err(|e| CdpError::WebSocket(e.to_string()))?;
        let (mut ws_sink, mut ws_rx) = ws_stream.split();

        let (outbound_tx, mut outbound_rx) = mpsc::channel::<String>(256);
        let pending: PendingMap = Arc::new(Mutex::new(HashMap::new()));
        let (events_tx, _) = broadcast::channel::<CdpEvent>(512);
        let fetch_tx: FetchEventSlot = Arc::new(std::sync::Mutex::new(None));
        let closed = Arc::new(AtomicBool::new(false));

        let pending_reader = Arc::clone(&pending);
        let events_reader = events_tx.clone();
        let fetch_reader = Arc::clone(&fetch_tx);
        let closed_writer = Arc::clone(&closed);
        let closed_reader = Arc::clone(&closed);

        let writer_task = tokio::spawn(async move {
            while let Some(msg) = outbound_rx.recv().await {
                if ws_sink.send(Message::Text(msg.into())).await.is_err() {
                    break;
                }
            }
            closed_writer.store(true, Ordering::Release);
        });

        let reader_task = tokio::spawn(async move {
            while let Some(item) = ws_rx.next().await {
                match item {
                    Ok(Message::Text(text)) => {
                        dispatch_incoming(
                            text.as_str(),
                            &pending_reader,
                            &events_reader,
                            &fetch_reader,
                        )
                        .await;
                    }
                    Ok(Message::Close(_)) | Err(_) => break,
                    _ => {}
                }
            }
            closed_reader.store(true, Ordering::Release);
            fail_all_pending(&pending_reader).await;
        });

        Ok(Arc::new(Self {
            next_id: AtomicU64::new(1),
            closed,
            outbound_tx,
            pending,
            events_tx,
            fetch_tx,
            command_timeout: DEFAULT_COMMAND_TIMEOUT,
            tasks: Mutex::new(vec![writer_task, reader_task]),
        }))
    }

    /// Subscribe to asynchronous CDP events (`Page.screencastFrame`, `Fetch.requestPaused`, etc.).
    pub fn subscribe(&self) -> broadcast::Receiver<CdpEvent> {
        self.events_tx.subscribe()
    }

    /// Sends a raw CDP command and awaits its JSON result.
    pub async fn send(&self, method: &str, params: Value) -> Result<Value, CdpError> {
        self.send_with_session(method, params, None).await
    }

    /// Sends a CDP command targeting an optional flattened target `sessionId` with the default timeout.
    pub async fn send_with_session(
        &self,
        method: &str,
        params: Value,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session_timeout(method, params, session_id, self.command_timeout)
            .await
    }

    /// Sends a CDP command targeting an optional flattened target `sessionId` with an explicit timeout.
    pub async fn send_with_session_timeout(
        &self,
        method: &str,
        params: Value,
        session_id: Option<&str>,
        timeout: Duration,
    ) -> Result<Value, CdpError> {
        let id = self.next_id.fetch_add(1, Ordering::SeqCst);
        let mut payload = json!({
            "id": id,
            "method": method,
            "params": params,
        });
        if let Some(sid) = session_id {
            payload["sessionId"] = Value::String(sid.to_string());
        }
        let encoded = serde_json::to_string(&payload)?;

        let (tx, rx) = oneshot::channel();
        {
            let mut map = self.pending.lock().await;
            map.insert(id, tx);
        }

        if self.outbound_tx.send(encoded).await.is_err() {
            let mut map = self.pending.lock().await;
            map.remove(&id);
            return Err(CdpError::Closed);
        }

        match tokio::time::timeout(timeout, rx).await {
            Ok(Ok(res)) => res,
            Ok(Err(_)) => Err(CdpError::Closed),
            Err(_) => {
                let mut map = self.pending.lock().await;
                map.remove(&id);
                Err(CdpError::Timeout(method.to_string()))
            }
        }
    }

    // ---- Typed CDP domain methods ----

    pub async fn target_set_auto_attach(
        &self,
        auto_attach: bool,
        wait_for_debugger_on_start: bool,
        flatten: bool,
    ) -> Result<Value, CdpError> {
        self.send(
            "Target.setAutoAttach",
            json!({
                "autoAttach": auto_attach,
                "waitForDebuggerOnStart": wait_for_debugger_on_start,
                "flatten": flatten,
            }),
        )
        .await
    }

    pub async fn page_navigate(&self, url: &str, session_id: Option<&str>) -> Result<Value, CdpError> {
        if !is_scheme_allowed(url) {
            return Err(CdpError::BlockedScheme(url.to_string()));
        }
        self.send_with_session("Page.navigate", json!({ "url": url }), session_id)
            .await
    }

    pub async fn page_get_layout_metrics(&self, session_id: Option<&str>) -> Result<Value, CdpError> {
        self.send_with_session("Page.getLayoutMetrics", json!({}), session_id)
            .await
    }

    pub async fn accessibility_get_full_ax_tree(
        &self,
        depth: Option<i32>,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        let params = match depth {
            Some(d) => json!({ "depth": d }),
            None => json!({}),
        };
        self.send_with_session("Accessibility.getFullAXTree", params, session_id)
            .await
    }

    pub async fn dom_snapshot_capture_snapshot(
        &self,
        computed_styles: &[&str],
        include_dom_rects: bool,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session(
            "DOMSnapshot.captureSnapshot",
            json!({
                "computedStyles": computed_styles,
                "includeDOMRects": include_dom_rects,
            }),
            session_id,
        )
        .await
    }

    pub async fn dom_scroll_into_view_if_needed(
        &self,
        backend_node_id: i64,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session(
            "DOM.scrollIntoViewIfNeeded",
            json!({ "backendNodeId": backend_node_id }),
            session_id,
        )
        .await
    }

    pub async fn dom_get_content_quads(
        &self,
        backend_node_id: i64,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session(
            "DOM.getContentQuads",
            json!({ "backendNodeId": backend_node_id }),
            session_id,
        )
        .await
    }

    pub async fn dom_get_node_for_location(
        &self,
        x: i32,
        y: i32,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session(
            "DOM.getNodeForLocation",
            json!({
                "x": x,
                "y": y,
                "includeUserAgentShadowDOM": false,
            }),
            session_id,
        )
        .await
    }

    pub async fn input_dispatch_mouse_event(
        &self,
        params: &MouseEventParams,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        let mut obj = json!({
            "type": params.event_type,
            "x": params.x,
            "y": params.y,
        });
        if let Some(ref b) = params.button {
            obj["button"] = Value::String(b.clone());
        }
        if let Some(cc) = params.click_count {
            obj["clickCount"] = json!(cc);
        }
        if let Some(dx) = params.delta_x {
            obj["deltaX"] = json!(dx);
        }
        if let Some(dy) = params.delta_y {
            obj["deltaY"] = json!(dy);
        }
        if let Some(m) = params.modifiers {
            obj["modifiers"] = json!(m);
        }
        self.send_with_session("Input.dispatchMouseEvent", obj, session_id)
            .await
    }

    pub async fn input_dispatch_touch_event(
        &self,
        event_type: &str,
        touch_points: &[TouchPoint],
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session(
            "Input.dispatchTouchEvent",
            json!({
                "type": event_type,
                "touchPoints": touch_points,
            }),
            session_id,
        )
        .await
    }

    pub async fn input_dispatch_key_event(
        &self,
        params: &KeyEventParams,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        let mut obj = json!({ "type": params.event_type });
        if let Some(ref k) = params.key {
            obj["key"] = Value::String(k.clone());
        }
        if let Some(ref c) = params.code {
            obj["code"] = Value::String(c.clone());
        }
        if let Some(ref t) = params.text {
            obj["text"] = Value::String(t.clone());
        }
        if let Some(vk) = params.windows_virtual_key_code {
            obj["windowsVirtualKeyCode"] = json!(vk);
        }
        if let Some(m) = params.modifiers {
            obj["modifiers"] = json!(m);
        }
        self.send_with_session("Input.dispatchKeyEvent", obj, session_id)
            .await
    }

    pub async fn input_insert_text(&self, text: &str, session_id: Option<&str>) -> Result<Value, CdpError> {
        self.send_with_session("Input.insertText", json!({ "text": text }), session_id)
            .await
    }

    pub async fn page_capture_screenshot(
        &self,
        format: &str,
        quality: Option<u8>,
        clip: Option<&ViewportClip>,
        session_id: Option<&str>,
    ) -> Result<String, CdpError> {
        let mut params = json!({ "format": format });
        if let Some(q) = quality {
            params["quality"] = json!(q);
        }
        if let Some(c) = clip {
            params["clip"] = serde_json::to_value(c)?;
        }
        let res = self
            .send_with_session("Page.captureScreenshot", params, session_id)
            .await?;
        res.get("data")
            .and_then(Value::as_str)
            .map(ToString::to_string)
            .ok_or_else(|| CdpError::Protocol {
                code: -1,
                message: "Page.captureScreenshot missing base64 data".into(),
            })
    }

    pub async fn page_start_screencast(
        &self,
        format: &str,
        quality: u8,
        max_width: u32,
        max_height: u32,
        every_nth_frame: u32,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session_timeout(
            "Page.startScreencast",
            json!({
                "format": format,
                "quality": quality,
                "maxWidth": max_width,
                "maxHeight": max_height,
                "everyNthFrame": every_nth_frame,
            }),
            session_id,
            Duration::from_secs(8),
        )
        .await
    }

    pub async fn page_stop_screencast(&self, session_id: Option<&str>) -> Result<Value, CdpError> {
        self.send_with_session_timeout(
            "Page.stopScreencast",
            json!({}),
            session_id,
            Duration::from_secs(3),
        )
        .await
    }

    pub async fn page_screencast_frame_ack(
        &self,
        frame_session_id: i64,
        cdp_session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session_timeout(
            "Page.screencastFrameAck",
            json!({ "sessionId": frame_session_id }),
            cdp_session_id,
            Duration::from_secs(3),
        )
        .await
    }

    pub async fn emulation_set_device_metrics_override(
        &self,
        width: u32,
        height: u32,
        device_scale_factor: f64,
        mobile: bool,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session_timeout(
            "Emulation.setDeviceMetricsOverride",
            json!({
                "width": width,
                "height": height,
                "deviceScaleFactor": device_scale_factor,
                "mobile": mobile,
            }),
            session_id,
            Duration::from_secs(8),
        )
        .await
    }

    pub async fn network_set_cookie(
        &self,
        cookie: &CookieParam,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        let params = serde_json::to_value(cookie)?;
        self.send_with_session("Network.setCookie", params, session_id)
            .await
    }

    pub async fn network_set_cookies(
        &self,
        cookies: &[Value],
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session("Network.setCookies", json!({ "cookies": cookies }), session_id)
            .await
    }

    pub async fn storage_set_cookies(
        &self,
        cookies: &[Value],
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session("Storage.setCookies", json!({ "cookies": cookies }), session_id)
            .await
    }

    pub async fn storage_get_cookies(&self, session_id: Option<&str>) -> Result<Value, CdpError> {
        self.send_with_session("Storage.getCookies", json!({}), session_id)
            .await
    }

    pub async fn network_get_all_cookies(&self, session_id: Option<&str>) -> Result<Value, CdpError> {
        self.send_with_session("Network.getAllCookies", json!({}), session_id)
            .await
    }

    pub async fn browser_set_download_behavior_deny(&self) -> Result<Value, CdpError> {
        self.send(
            "Browser.setDownloadBehavior",
            json!({
                "behavior": "deny",
                "eventsEnabled": false,
            }),
        )
        .await
    }

    pub async fn page_set_intercept_file_chooser_dialog(
        &self,
        enabled: bool,
        session_id: Option<&str>,
    ) -> Result<Value, CdpError> {
        self.send_with_session(
            "Page.setInterceptFileChooserDialog",
            json!({ "enabled": enabled }),
            session_id,
        )
        .await
    }

    /// Enables `Fetch.enable` and spawns a background scheme-guard task backed by a dedicated
    /// lossless unbounded channel so `Fetch.requestPaused` events are never dropped on broadcast lag.
    pub async fn fetch_enable_scheme_guard(
        self: &Arc<Self>,
        session_id: Option<String>,
    ) -> Result<(), CdpError> {
        let (tx, mut rx) = mpsc::unbounded_channel::<CdpEvent>();
        {
            let mut slot = self.fetch_tx.lock().unwrap_or_else(|e| e.into_inner());
            *slot = Some(tx);
        }

        if let Err(err) = self
            .send_with_session(
                "Fetch.enable",
                json!({
                    "patterns": [{ "urlPattern": "*", "requestStage": "Request" }]
                }),
                session_id.as_deref(),
            )
            .await
        {
            let mut slot = self.fetch_tx.lock().unwrap_or_else(|e| e.into_inner());
            *slot = None;
            return Err(err);
        }

        let client = Arc::clone(self);
        let guard_task = tokio::spawn(async move {
            while let Some(evt) = rx.recv().await {
                let Some(request_id) = evt
                    .params
                    .get("requestId")
                    .and_then(Value::as_str)
                    .map(ToString::to_string)
                else {
                    continue;
                };
                let url = evt
                    .params
                    .get("request")
                    .and_then(|r| r.get("url"))
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string();
                let sid = evt.session_id.or_else(|| session_id.clone());
                let client_clone = Arc::clone(&client);
                tokio::spawn(async move {
                    if is_fetch_request_scheme_allowed(&url) {
                        let _ = client_clone
                            .send_with_session(
                                "Fetch.continueRequest",
                                json!({ "requestId": request_id }),
                                sid.as_deref(),
                            )
                            .await;
                    } else {
                        warn!("Fetch scheme guard blocked request: {url}");
                        let _ = client_clone
                            .send_with_session(
                                "Fetch.failRequest",
                                json!({ "requestId": request_id, "errorReason": "BlockedByClient" }),
                                sid.as_deref(),
                            )
                            .await;
                    }
                });
            }
        });
        self.tasks.lock().await.push(guard_task);
        Ok(())
    }

    /// Applies baseline browser security hardening: deny downloads, intercept file choosers,
    /// enable auto-attach, and activate the `Fetch.enable` scheme guard.
    pub async fn apply_hardening(self: &Arc<Self>, session_id: Option<String>) -> Result<(), CdpError> {
        self.target_set_auto_attach(true, false, true).await?;
        self.browser_set_download_behavior_deny().await?;
        self.page_set_intercept_file_chooser_dialog(true, session_id.as_deref())
            .await?;
        self.fetch_enable_scheme_guard(session_id).await?;
        Ok(())
    }

    pub async fn shutdown(&self) {
        {
            let mut slot = self.fetch_tx.lock().unwrap_or_else(|e| e.into_inner());
            *slot = None;
        }
        let mut tasks = self.tasks.lock().await;
        for handle in tasks.drain(..) {
            handle.abort();
        }
    }
}

fn set_nonblocking(fd: &OwnedFd) -> Result<(), CdpError> {
    use std::os::fd::AsRawFd;
    let raw = fd.as_raw_fd();
    let current = fcntl(raw, FcntlArg::F_GETFL)
        .map_err(|e| CdpError::Io(std::io::Error::from_raw_os_error(e as i32)))?;
    let flags = OFlag::from_bits_truncate(current) | OFlag::O_NONBLOCK;
    fcntl(raw, FcntlArg::F_SETFL(flags))
        .map_err(|e| CdpError::Io(std::io::Error::from_raw_os_error(e as i32)))?;
    Ok(())
}

async fn dispatch_incoming(
    text: &str,
    pending: &PendingMap,
    events: &broadcast::Sender<CdpEvent>,
    fetch_tx: &FetchEventSlot,
) {
    let Ok(val) = serde_json::from_str::<Value>(text) else {
        return;
    };
    if let Some(id) = val.get("id").and_then(Value::as_u64) {
        let tx = {
            let mut map = pending.lock().await;
            map.remove(&id)
        };
        if let Some(tx) = tx {
            if let Some(err) = val.get("error") {
                let code = err.get("code").and_then(Value::as_i64).unwrap_or(-1);
                let message = err
                    .get("message")
                    .and_then(Value::as_str)
                    .unwrap_or("unknown CDP error")
                    .to_string();
                let _ = tx.send(Err(CdpError::Protocol { code, message }));
            } else {
                let result = val.get("result").cloned().unwrap_or(Value::Null);
                let _ = tx.send(Ok(result));
            }
        }
    } else if let Some(method) = val.get("method").and_then(Value::as_str) {
        let params = val.get("params").cloned().unwrap_or(Value::Null);
        let session_id = val
            .get("sessionId")
            .and_then(Value::as_str)
            .map(ToString::to_string);
        let evt = CdpEvent {
            method: method.to_string(),
            params,
            session_id,
        };
        if method == "Fetch.requestPaused" {
            let sender = fetch_tx
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .clone();
            if let Some(tx) = sender {
                let _ = tx.send(evt.clone());
            }
        }
        let _ = events.send(evt);
    }
}

async fn fail_all_pending(pending: &PendingMap) {
    let mut map = pending.lock().await;
    for (_, tx) in map.drain() {
        let _ = tx.send(Err(CdpError::Closed));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use nix::unistd::pipe;
    use tokio::net::TcpListener;
    use tokio_tungstenite::accept_async;

    #[test]
    fn scheme_guard_blocks_dangerous_schemes() {
        assert!(is_scheme_allowed("https://example.com/login"));
        assert!(is_scheme_allowed("http://example.com"));
        assert!(is_scheme_allowed("about:blank"));
        for bad in [
            "file:///etc/passwd",
            "chrome://settings",
            "chrome-extension://abc/page.html",
            "javascript:alert(1)",
            "devtools://devtools/bundled/inspector.html",
            "view-source:https://example.com",
            "ftp://example.com/file",
        ] {
            assert!(!is_scheme_allowed(bad), "should block {bad}");
            assert!(!is_fetch_request_scheme_allowed(bad), "fetch should block {bad}");
        }
        // SVG data URLs can execute embedded script and must be blocked, while raster images remain allowed.
        assert!(!is_fetch_request_scheme_allowed(
            "data:image/svg+xml,<svg onload=alert(1)>"
        ));
        assert!(!is_fetch_request_scheme_allowed(
            "DATA:IMAGE/SVG+XML;base64,PHN2Zz4="
        ));
        assert!(is_fetch_request_scheme_allowed(
            "data:image/png;base64,iVBORw0KGgo="
        ));
    }

    #[tokio::test]
    async fn pipe_transport_roundtrips_nul_framed_cdp_commands_and_events() {
        // Simulate Chrome's fd 3 (child reads) & fd 4 (child writes) using real OS pipes.
        let (chrome_in_rd, parent_out_wr) = pipe().unwrap();
        let (parent_in_rd, chrome_out_wr) = pipe().unwrap();

        let client = CdpClient::from_pipe_fds(parent_out_wr, parent_in_rd).unwrap();

        set_nonblocking(&chrome_in_rd).unwrap();
        set_nonblocking(&chrome_out_wr).unwrap();
        let mut fake_chrome_rx = PipeReceiver::from_owned_fd(chrome_in_rd).unwrap();
        let mut fake_chrome_tx = PipeSender::from_owned_fd(chrome_out_wr).unwrap();

        let mock_chrome = tokio::spawn(async move {
            let mut buf = Vec::new();
            let mut tmp = [0u8; 4096];
            for _ in 0..2 {
                let nul = loop {
                    if let Some(pos) = buf.iter().position(|&b| b == 0) {
                        break pos;
                    }
                    let n = fake_chrome_rx.read(&mut tmp).await.unwrap();
                    buf.extend_from_slice(&tmp[..n]);
                };
                let frame: Vec<u8> = buf.drain(..=nul).collect();
                let req: Value = serde_json::from_slice(&frame[..frame.len() - 1]).unwrap();
                let id = req["id"].as_u64().unwrap();
                let resp = json!({
                    "id": id,
                    "result": { "echoMethod": req["method"] }
                });
                let mut out = serde_json::to_vec(&resp).unwrap();
                out.push(0);
                fake_chrome_tx.write_all(&out).await.unwrap();
            }
            // Also emit an async CDP event
            let evt = json!({ "method": "Page.loadEventFired", "params": { "timestamp": 123.4 } });
            let mut out = serde_json::to_vec(&evt).unwrap();
            out.push(0);
            fake_chrome_tx.write_all(&out).await.unwrap();
        });

        let mut events = client.subscribe();
        let r1 = client.browser_set_download_behavior_deny().await.unwrap();
        assert_eq!(r1["echoMethod"], "Browser.setDownloadBehavior");

        let r2 = client.input_insert_text("مرحبا", None).await.unwrap();
        assert_eq!(r2["echoMethod"], "Input.insertText");

        // Blocked scheme fails before hitting wire
        assert!(matches!(
            client.page_navigate("file:///etc/passwd", None).await,
            Err(CdpError::BlockedScheme(_))
        ));

        let evt = tokio::time::timeout(Duration::from_secs(2), events.recv())
            .await
            .unwrap()
            .unwrap();
        assert_eq!(evt.method, "Page.loadEventFired");

        mock_chrome.await.unwrap();
        client.shutdown().await;
    }

    #[tokio::test]
    async fn ws_transport_and_fetch_scheme_guard_fail_file_urls() {
        let listener = TcpListener::bind(("127.0.0.1", 0)).await.unwrap();
        let addr = listener.local_addr().unwrap();

        let server = tokio::spawn(async move {
            let (stream, _) = listener.accept().await.unwrap();
            let mut ws = accept_async(stream).await.unwrap();
            // Receive Fetch.enable
            if let Some(Ok(Message::Text(txt))) = ws.next().await {
                let req: Value = serde_json::from_str(txt.as_str()).unwrap();
                let id = req["id"].as_u64().unwrap();
                ws.send(Message::Text(json!({"id": id, "result": {}}).to_string().into()))
                    .await
                    .unwrap();
            }
            // Emit paused request for file:///etc/passwd
            let paused = json!({
                "method": "Fetch.requestPaused",
                "params": {
                    "requestId": "req-1",
                    "request": { "url": "file:///etc/passwd" }
                }
            });
            ws.send(Message::Text(paused.to_string().into())).await.unwrap();

            // Expect Fetch.failRequest with BlockedByClient
            let next_msg = ws.next().await.unwrap().unwrap();
            let fail_cmd: Value = serde_json::from_str(next_msg.to_text().unwrap()).unwrap();
            assert_eq!(fail_cmd["method"], "Fetch.failRequest");
            assert_eq!(fail_cmd["params"]["requestId"], "req-1");
            assert_eq!(fail_cmd["params"]["errorReason"], "BlockedByClient");
        });

        let client = CdpClient::connect_ws(&format!("ws://{addr}")).await.unwrap();
        client.fetch_enable_scheme_guard(None).await.unwrap();
        server.await.unwrap();
        client.shutdown().await;
    }
}
