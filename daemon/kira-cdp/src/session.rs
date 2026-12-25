//! High-level Tier 2 browser session manager & `browser.*` JSON-RPC dispatcher.
//!
//! Coordinates lazy Chrome + Xvfb lifecycle, encrypted profile sealing on idle hibernation,
//! viewport-pruned snapshots, deterministic pre-click HITL + red-box screenshot escalation,
//! and ack-paced human takeover screencasting with total LLM blindness.

use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use base64::engine::general_purpose::STANDARD as BASE64;
use base64::Engine;
use serde_json::{json, Value};
use thiserror::Error;
use tokio::sync::Mutex;
use tracing::{debug, info};

use crate::cdp::{is_scheme_allowed, CdpError, KeyEventParams, MouseEventParams};
use crate::hitl_guard::{
    annotate_red_box_jpeg, classify_action, ActionKind, ActionTarget, AnnotateError, Decision,
    Rect,
};
use crate::launcher::{should_hibernate, LauncherConfig, LauncherError, RunningBrowser};
use crate::profile_vault::{ProfileKey, ProfileVault, VaultError};
use crate::screencast::{
    detect_passkey_hint, PasskeyHint, ScreencastConfig, ScreencastController, ScreencastError,
    ScreencastFrame,
};
use crate::snapshot::{
    parse_cdp_ax_tree, parse_cdp_dom_snapshot, BrowserPageSnapshot, SnapshotCompileOptions,
    SnapshotCompiler, SnapshotError, ViewportMetrics, DEFAULT_SNAPSHOT_ELEMENTS,
};
use crate::ssrf_proxy::{HostResolver, SsrfError, SsrfGuard};

const MOBILE_VIEWPORT: (u32, u32) = (390, 844);
const DESKTOP_VIEWPORT: (u32, u32) = (1280, 800);

#[derive(Debug, Error)]
pub enum BrowserServiceError {
    #[error("invalid RPC parameters: {0}")]
    InvalidParams(String),
    #[error("unknown browser RPC method: {0}")]
    UnknownMethod(String),
    #[error("SSRF check rejected destination: {0}")]
    Ssrf(#[from] SsrfError),
    #[error("launcher error: {0}")]
    Launcher(#[from] LauncherError),
    #[error("vault error: {0}")]
    Vault(#[from] VaultError),
    #[error("CDP error: {0}")]
    Cdp(#[from] CdpError),
    #[error("snapshot error: {0}")]
    Snapshot(#[from] SnapshotError),
    #[error("screencast/takeover policy: {0}")]
    Screencast(#[from] ScreencastError),
    #[error("screenshot annotation failed: {0}")]
    Annotate(#[from] AnnotateError),
}

struct ManagedSession {
    browser: RunningBrowser,
    page_session_id: Option<String>,
    compiler: SnapshotCompiler,
    screencast: Arc<ScreencastController>,
    mobile_viewport: bool,
    viewport_width: u32,
    viewport_height: u32,
    current_url: String,
    current_title: String,
    password_focused: bool,
    last_frame_bytes: usize,
    screencast_listener: Option<tokio::task::JoinHandle<()>>,
}

/// Manages Tier 2 authenticated browser sessions across `(space_id, profile_id)` keys.
pub struct BrowserService {
    vault: Arc<ProfileVault>,
    launcher_config: std::sync::RwLock<LauncherConfig>,
    resolver: Option<Arc<dyn HostResolver>>,
    sessions: Mutex<HashMap<ProfileKey, ManagedSession>>,
}

impl BrowserService {
    pub fn new(
        vault: Arc<ProfileVault>,
        launcher_config: LauncherConfig,
        resolver: Option<Arc<dyn HostResolver>>,
    ) -> Arc<Self> {
        Arc::new(Self {
            vault,
            launcher_config: std::sync::RwLock::new(launcher_config),
            resolver,
            sessions: Mutex::new(HashMap::new()),
        })
    }

    fn current_launcher_config(&self) -> LauncherConfig {
        self.launcher_config
            .read()
            .expect("launcher_config lock poisoned")
            .clone()
    }

    /// Spawns a periodic idle-hibernation task that shuts down idle Chrome instances and
    /// seals their encrypted profiles back to disk (0 MB RAM at rest).
    pub fn spawn_hibernation_loop(self: &Arc<Self>, poll_interval: Duration) -> tokio::task::JoinHandle<()> {
        let svc = Arc::clone(self);
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(poll_interval);
            loop {
                interval.tick().await;
                svc.hibernate_idle_sessions().await;
            }
        })
    }

    pub async fn hibernate_idle_sessions(&self) {
        let threshold = self.current_launcher_config().idle_hibernate_after;
        let to_hibernate: Vec<ProfileKey> = {
            let guard = self.sessions.lock().await;
            let mut keys = Vec::new();
            for (k, s) in guard.iter() {
                let idle = s.browser.idle_duration().await;
                if should_hibernate(idle, threshold, s.screencast.is_takeover_active()) {
                    keys.push(k.clone());
                }
            }
            keys
        };

        for key in to_hibernate {
            if let Some(session) = self.sessions.lock().await.remove(&key) {
                info!(
                    "hibernating idle browser session ({}/{})",
                    key.space_id(),
                    key.profile_id()
                );
                if let Some(h) = session.screencast_listener {
                    h.abort();
                }
                session.screencast.end_takeover();
                let _ = session.browser.hibernate(&self.vault).await;
            }
        }
    }

    /// Gracefully hibernates and seals every active browser session (e.g. before OTA restart/shutdown).
    pub async fn hibernate_all_sessions(&self) {
        let active: Vec<(ProfileKey, ManagedSession)> = {
            let mut guard = self.sessions.lock().await;
            guard.drain().collect()
        };
        for (key, session) in active {
            info!(
                "hibernating browser session for shutdown ({}/{})",
                key.space_id(),
                key.profile_id()
            );
            if let Some(h) = session.screencast_listener {
                h.abort();
            }
            session.screencast.end_takeover();
            if let Err(err) = session.browser.hibernate(&self.vault).await {
                tracing::warn!(
                    space_id = %key.space_id(),
                    profile_id = %key.profile_id(),
                    error = %err,
                    "failed to hibernate browser session during shutdown"
                );
            }
        }
    }

    /// Dispatches a `browser.*` JSON-RPC request from `kira-daemon` / `DaemonBrowserAdapter`.
    /// Automatically detects dead/closed CDP transports and respawns Chrome once before failing.
    pub async fn handle_rpc(
        &self,
        method: &str,
        params: Value,
    ) -> Result<Value, BrowserServiceError> {
        let key = extract_profile_key(&params)?;
        let first = self.dispatch_method(method, key.clone(), params.clone()).await;
        match first {
            Err(err) if can_respawn_method(method) => {
                let is_hard_transport = is_retryable_cdp_transport_error(&err);
                let is_timeout = is_cdp_timeout_error(&err);
                let should_respawn = if is_hard_transport {
                    true
                } else if is_timeout {
                    // Only respawn on Timeout for idempotent navigation/sync methods or when the
                    // Chrome process actually died — never wipe a live SPA tab back to `about:blank`
                    // over a transient slow CDP call.
                    matches!(method, "browser.open" | "browser.sync_session") || {
                        let mut guard = self.sessions.lock().await;
                        guard
                            .get_mut(&key)
                            .map(|s| !s.browser.is_alive())
                            .unwrap_or(true)
                    }
                } else {
                    false
                };
                if !should_respawn {
                    return Err(err);
                }
                tracing::warn!(
                    method = %method,
                    error = %err,
                    "CDP transport closed/dead; tearing down stale Chrome session and respawning once"
                );
                let previous_url = if let Some(dead) = self.sessions.lock().await.remove(&key) {
                    let prev = dead.current_url.clone();
                    if let Some(h) = dead.screencast_listener {
                        h.abort();
                    }
                    dead.screencast.end_takeover();
                    let _ = dead.browser.hibernate(&self.vault).await;
                    prev
                } else {
                    String::new()
                };
                if method == "browser.takeover.start"
                    && (previous_url.starts_with("https://") || previous_url.starts_with("http://"))
                {
                    let _ = self
                        .rpc_open(
                            key.clone(),
                            json!({
                                "spaceId": key.space_id(),
                                "profileId": key.profile_id(),
                                "url": previous_url,
                            }),
                        )
                        .await;
                }
                self.dispatch_method(method, key, params).await
            }
            other => other,
        }
    }

    async fn dispatch_method(
        &self,
        method: &str,
        key: ProfileKey,
        params: Value,
    ) -> Result<Value, BrowserServiceError> {
        match method {
            "browser.open" => self.rpc_open(key, params).await,
            "browser.snapshot" => self.rpc_snapshot(key, params).await,
            "browser.act" => self.rpc_act(key, params).await,
            "browser.screenshot" => self.rpc_screenshot(key, params).await,
            "browser.back" => self.rpc_back(key).await,
            "browser.close" => self.rpc_close(key).await,
            "browser.clear_profile" => self.rpc_clear_profile(key).await,
            "browser.takeover.start" => self.rpc_takeover_start(key, params).await,
            "browser.takeover.stop" => self.rpc_takeover_stop(key).await,
            "browser.takeover.frame" => self.rpc_takeover_frame(key, params).await,
            "browser.takeover.input" => self.rpc_takeover_input(key, params).await,
            "browser.takeover.viewport" => self.rpc_takeover_viewport(key, params).await,
            "browser.sync_session" => self.rpc_sync_session(key, params).await,
            "browser.config" => self.rpc_config(params).await,
            other => Err(BrowserServiceError::UnknownMethod(other.to_string())),
        }
    }

    async fn ensure_session<'a>(
        &self,
        sessions: &'a mut HashMap<ProfileKey, ManagedSession>,
        key: &ProfileKey,
    ) -> Result<&'a mut ManagedSession, BrowserServiceError> {
        // Evict any previously cached session whose Chrome child or CDP pipe died so we respawn cleanly.
        let needs_evict = sessions
            .get_mut(key)
            .map(|s| !s.browser.is_alive())
            .unwrap_or(false);
        if needs_evict {
            if let Some(dead) = sessions.remove(key) {
                if let Some(h) = dead.screencast_listener {
                    h.abort();
                }
                dead.screencast.end_takeover();
                let _ = dead.browser.hibernate(&self.vault).await;
            }
        }
        if !sessions.contains_key(key) {
            let launcher_cfg = self.current_launcher_config();
            let browser = RunningBrowser::launch(
                &self.vault,
                key,
                &launcher_cfg,
                self.resolver.clone(),
            )
            .await?;

            // Discover initial page target and apply browser hardening; clean up cleanly on failure so
            // failed launches never leak orphaned runtime profile directories.
            let init_res: Result<Option<String>, BrowserServiceError> = async {
                let targets = browser.cdp.send("Target.getTargets", json!({})).await?;
                let page_target_id = targets
                    .get("targetInfos")
                    .and_then(Value::as_array)
                    .and_then(|arr| {
                        arr.iter().find(|t| {
                            t.get("type").and_then(Value::as_str) == Some("page")
                        })
                    })
                    .and_then(|t| t.get("targetId"))
                    .and_then(Value::as_str)
                    .map(ToString::to_string);

                let page_session_id = if let Some(tid) = page_target_id {
                    let attach = browser
                        .cdp
                        .send(
                            "Target.attachToTarget",
                            json!({ "targetId": tid, "flatten": true }),
                        )
                        .await?;
                    attach
                        .get("sessionId")
                        .and_then(Value::as_str)
                        .map(ToString::to_string)
                } else {
                    None
                };

                browser
                    .cdp
                    .apply_hardening(page_session_id.clone())
                    .await?;
                let _ = browser
                    .cdp
                    .send_with_session("Page.enable", json!({}), page_session_id.as_deref())
                    .await;
                let _ = browser
                    .cdp
                    .send_with_session("DOM.enable", json!({}), page_session_id.as_deref())
                    .await;
                let _ = browser
                    .cdp
                    .send_with_session("Accessibility.enable", json!({}), page_session_id.as_deref())
                    .await;
                let _ = browser
                    .cdp
                    .send_with_session(
                        "Target.setAutoAttach",
                        json!({
                            "autoAttach": true,
                            "waitForDebuggerOnStart": false,
                            "flatten": true
                        }),
                        page_session_id.as_deref(),
                    )
                    .await;
                Ok(page_session_id)
            }
            .await;

            let page_session_id = match init_res {
                Ok(sid) => sid,
                Err(err) => {
                    let _ = browser.hibernate(&self.vault).await;
                    return Err(err);
                }
            };

            sessions.insert(
                key.clone(),
                ManagedSession {
                    browser,
                    page_session_id,
                    compiler: SnapshotCompiler::new(),
                    screencast: Arc::new(ScreencastController::default()),
                    mobile_viewport: false,
                    viewport_width: DESKTOP_VIEWPORT.0,
                    viewport_height: DESKTOP_VIEWPORT.1,
                    current_url: "about:blank".to_string(),
                    current_title: String::new(),
                    password_focused: false,
                    last_frame_bytes: 0,
                    screencast_listener: None,
                },
            );
        }
        let session = sessions.get_mut(key).expect("session just inserted");
        session.browser.touch_activity().await;
        Ok(session)
    }

    async fn rpc_open(&self, key: ProfileKey, params: Value) -> Result<Value, BrowserServiceError> {
        let url = params
            .get("url")
            .and_then(Value::as_str)
            .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'url'".into()))?;
        if !is_scheme_allowed(url) {
            return Err(BrowserServiceError::Cdp(CdpError::BlockedScheme(url.to_string())));
        }
        if !url.eq_ignore_ascii_case("about:blank") {
            let guard = SsrfGuard::new(
                self.resolver
                    .clone()
                    .unwrap_or_else(|| Arc::new(crate::ssrf_proxy::TokioHostResolver)),
                self.current_launcher_config().ssrf_policy,
            );
            guard.check_url(url).await?;
        }

        let mut sessions = self.sessions.lock().await;
        let session = self.ensure_session(&mut sessions, &key).await?;
        session.screencast.assert_llm_permitted()?;

        session
            .browser
            .cdp
            .page_navigate(url, session.page_session_id.as_deref())
            .await?;
        session.current_url = url.to_string();
        wait_for_navigation_settle(session).await;

        let (snap, passkey_hint) = capture_compiled_snapshot(session, DEFAULT_SNAPSHOT_ELEMENTS).await?;
        Ok(json!({
            "status": "ok",
            "snapshot": snap,
            "passkeyHint": passkey_hint,
        }))
    }

    async fn rpc_snapshot(&self, key: ProfileKey, params: Value) -> Result<Value, BrowserServiceError> {
        let max_elements = params
            .get("maxElements")
            .and_then(Value::as_u64)
            .map(|n| n as usize)
            .unwrap_or(DEFAULT_SNAPSHOT_ELEMENTS);
        let batch = params.get("batch").and_then(Value::as_u64).map(|n| n.max(1) as usize);
        let offset = batch
            .map(|b| (b - 1) * max_elements.clamp(1, 100))
            .unwrap_or_else(|| params.get("offset").and_then(Value::as_u64).unwrap_or(0) as usize);
        let query = params
            .get("query")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(ToString::to_string);
        let selector = params
            .get("selector")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(ToString::to_string);

        let mut sessions = self.sessions.lock().await;
        let session = self.ensure_session(&mut sessions, &key).await?;
        session.screencast.assert_llm_permitted()?;

        let (snap, passkey_hint) = capture_compiled_snapshot_with_options(
            session,
            max_elements,
            offset,
            query,
            selector,
        )
        .await?;
        Ok(json!({
            "status": "ok",
            "snapshot": snap,
            "passkeyHint": passkey_hint,
        }))
    }

    async fn rpc_act(&self, key: ProfileKey, params: Value) -> Result<Value, BrowserServiceError> {
        let action_name = params
            .get("action")
            .and_then(Value::as_str)
            .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'action'".into()))?;
        let approved = params.get("approved").and_then(Value::as_bool).unwrap_or(false);

        let mut sessions = self.sessions.lock().await;
        let session = self.ensure_session(&mut sessions, &key).await?;
        session.screencast.assert_llm_permitted()?;
        let sid = session.page_session_id.as_deref();

        if action_name == "wait" {
            let millis = params
                .get("millis")
                .and_then(Value::as_u64)
                .unwrap_or(500)
                .clamp(100, 5_000);
            tokio::time::sleep(Duration::from_millis(millis)).await;
            let (snap, _) = capture_compiled_snapshot(session, DEFAULT_SNAPSHOT_ELEMENTS).await?;
            return Ok(json!({ "status": "ok", "snapshot": snap }));
        }

        if action_name == "press_key" {
            let key_spec = params
                .get("key")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'key'".into()))?;
            let (_modifiers, main_key) = parse_key_spec(key_spec);
            let target_ref = match (
                params.get("snapshotId").and_then(Value::as_str),
                params
                    .get("ref")
                    .and_then(Value::as_str)
                    .filter(|s| !s.trim().is_empty()),
            ) {
                (Some(snap_id), Some(ref_id)) => {
                    let (u, r) = session.compiler.resolve_ref(snap_id, ref_id)?;
                    Some((u.to_string(), r.clone()))
                }
                _ => None,
            };

            let decision = classify_press_key_action(
                main_key,
                &session.current_url,
                session.password_focused,
                target_ref
                    .as_ref()
                    .map(|(u, r)| (u.as_str(), r)),
            );
            if let Some(early) =
                enforce_hitl_decision(decision, approved, &session.browser.cdp, sid).await?
            {
                return Ok(early);
            }

            if let Some((_, resolved)) = target_ref {
                let bid = resolved.backend_node_id;
                let rect = resolved.rect;
                let _ = session
                    .browser
                    .cdp
                    .dom_scroll_into_view_if_needed(bid, sid)
                    .await;
                let click_rect = query_element_rect(&session.browser.cdp, bid, sid)
                    .await
                    .unwrap_or(rect);
                let (cx, cy) = click_rect.center();
                let _ = dispatch_click(&session.browser.cdp, cx, cy, sid).await;
            }
            dispatch_special_key(&session.browser.cdp, key_spec, sid).await?;
            let (snap, _) = capture_compiled_snapshot(session, DEFAULT_SNAPSHOT_ELEMENTS).await?;
            return Ok(json!({ "status": "ok", "snapshot": snap }));
        }

        if action_name == "focus" {
            let snapshot_id = params
                .get("snapshotId")
                .and_then(Value::as_str)
                .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'snapshotId'".into()))?;
            let ref_id = params
                .get("ref")
                .and_then(Value::as_str)
                .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'ref'".into()))?;
            let (page_url, resolved) = {
                let (u, r) = session.compiler.resolve_ref(snapshot_id, ref_id)?;
                (u.to_string(), r.clone())
            };
            let decision = classify_focus_action(&page_url, &resolved);
            if let Some(early) =
                enforce_hitl_decision(decision, approved, &session.browser.cdp, sid).await?
            {
                return Ok(early);
            }
            let _ = session
                .browser
                .cdp
                .dom_scroll_into_view_if_needed(resolved.backend_node_id, sid)
                .await;
            let click_rect = query_element_rect(&session.browser.cdp, resolved.backend_node_id, sid)
                .await
                .unwrap_or(resolved.rect);
            let (cx, cy) = click_rect.center();
            dispatch_click(&session.browser.cdp, cx, cy, sid).await?;
            let (snap, _) = capture_compiled_snapshot(session, DEFAULT_SNAPSHOT_ELEMENTS).await?;
            return Ok(json!({ "status": "ok", "snapshot": snap }));
        }

        if action_name == "scroll" {
            let direction = params.get("direction").and_then(Value::as_str).unwrap_or("down");
            let pixels = params.get("pixels").and_then(Value::as_f64).unwrap_or(600.0);
            let dy = if direction.eq_ignore_ascii_case("up") {
                -pixels.abs()
            } else {
                pixels.abs()
            };
            session
                .browser
                .cdp
                .input_dispatch_mouse_event(
                    &MouseEventParams {
                        event_type: "mouseWheel".into(),
                        x: (session.viewport_width as f64) / 2.0,
                        y: (session.viewport_height as f64) / 2.0,
                        button: None,
                        click_count: None,
                        delta_x: Some(0.0),
                        delta_y: Some(dy),
                        modifiers: None,
                    },
                    sid,
                )
                .await?;
            let (snap, _) = capture_compiled_snapshot(session, DEFAULT_SNAPSHOT_ELEMENTS).await?;
            return Ok(json!({ "status": "ok", "snapshot": snap }));
        }

        let snapshot_id = params
            .get("snapshotId")
            .and_then(Value::as_str)
            .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'snapshotId'".into()))?;
        let ref_id = params
            .get("ref")
            .and_then(Value::as_str)
            .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'ref'".into()))?;

        let (page_url, resolved) = {
            let (u, r) = session.compiler.resolve_ref(snapshot_id, ref_id)?;
            (u.to_string(), r.clone())
        };

        let kind = match action_name {
            "click" => ActionKind::Click,
            "type" => ActionKind::Type {
                submit: params.get("submit").and_then(Value::as_bool).unwrap_or(false),
            },
            "select" => ActionKind::Select,
            "press_enter" => ActionKind::PressEnter,
            other => {
                return Err(BrowserServiceError::InvalidParams(format!(
                    "unsupported browser action: {other}"
                )));
            }
        };

        let decision = classify_action(&ActionTarget {
            page_url: &page_url,
            action: kind,
            role: &resolved.role,
            tag: &resolved.tag,
            label: &resolved.label,
            input_type: resolved.input_type.as_deref(),
            autocomplete: resolved.autocomplete.as_deref(),
            form_method: resolved.form_method.as_deref(),
            rect: Some(resolved.rect),
        });

        if let Some(early) =
            enforce_hitl_decision(decision, approved, &session.browser.cdp, sid).await?
        {
            return Ok(early);
        }

        // Scroll target into view and dispatch CDP action.
        let _ = session
            .browser
            .cdp
            .dom_scroll_into_view_if_needed(resolved.backend_node_id, sid)
            .await;
        let click_rect = query_element_rect(&session.browser.cdp, resolved.backend_node_id, sid)
            .await
            .unwrap_or(resolved.rect);
        let (cx, cy) = click_rect.center();

        match kind {
            ActionKind::Click => {
                dispatch_click(&session.browser.cdp, cx, cy, sid).await?;
            }
            ActionKind::Type { submit } => {
                let text = params
                    .get("text")
                    .and_then(Value::as_str)
                    .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'text'".into()))?;
                dispatch_click(&session.browser.cdp, cx, cy, sid).await?;
                session.browser.cdp.input_insert_text(text, sid).await?;
                // Allow React/Lexical/Draft.js contenteditable editors to flush composition/selection
                // and reconcile any dropped trailing characters (e.g. long Arabic UTF-8/UTF-16 text).
                tokio::time::sleep(Duration::from_millis(50)).await;
                if let Ok(eval_res) = session
                    .browser
                    .cdp
                    .send_with_session(
                        "Runtime.evaluate",
                        json!({
                            "expression": "(function(){var el=document.activeElement;if(!el)return '';return String(el.value!==undefined?el.value:(el.innerText||el.textContent||''));})()",
                            "returnByValue": true
                        }),
                        sid,
                    )
                    .await
                {
                    let observed = eval_res
                        .get("result")
                        .and_then(|r| r.get("value"))
                        .and_then(Value::as_str)
                        .unwrap_or("")
                        .trim();
                    let expected = text.trim();
                    if !observed.is_empty()
                        && observed.len() < expected.len()
                        && expected.starts_with(observed)
                    {
                        let missing = &expected[observed.len()..];
                        if !missing.is_empty() {
                            let _ = session.browser.cdp.input_insert_text(missing, sid).await;
                            tokio::time::sleep(Duration::from_millis(40)).await;
                        }
                    }
                }
                if submit {
                    dispatch_special_key(&session.browser.cdp, "Enter", sid).await?;
                }
            }
            ActionKind::Select => {
                let value = params
                    .get("value")
                    .and_then(Value::as_str)
                    .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'value'".into()))?;
                dispatch_click(&session.browser.cdp, cx, cy, sid).await?;
                session.browser.cdp.input_insert_text(value, sid).await?;
                dispatch_special_key(&session.browser.cdp, "Enter", sid).await?;
            }
            ActionKind::PressEnter => {
                dispatch_click(&session.browser.cdp, cx, cy, sid).await?;
                dispatch_special_key(&session.browser.cdp, "Enter", sid).await?;
            }
            ActionKind::Scroll => {}
        }

        let (snap, passkey_hint) = capture_compiled_snapshot(session, DEFAULT_SNAPSHOT_ELEMENTS).await?;
        Ok(json!({
            "status": "ok",
            "snapshot": snap,
            "passkeyHint": passkey_hint,
        }))
    }

    async fn rpc_screenshot(&self, key: ProfileKey, params: Value) -> Result<Value, BrowserServiceError> {
        let highlight_ref = params.get("highlightRef").and_then(Value::as_str);
        let mut sessions = self.sessions.lock().await;
        let session = self.ensure_session(&mut sessions, &key).await?;
        session.screencast.assert_llm_permitted()?;
        let sid = session.page_session_id.as_deref();

        let raw_b64 = session
            .browser
            .cdp
            .page_capture_screenshot("jpeg", Some(78), None, sid)
            .await?;
        let final_b64 = if let Some(ref_id) = highlight_ref {
            if let Some(active_id) = session.compiler.active_snapshot_id().map(ToString::to_string) {
                if let Ok((_, elem)) = session.compiler.resolve_ref(&active_id, ref_id) {
                    let raw = BASE64
                        .decode(raw_b64.as_bytes())
                        .map_err(|e| BrowserServiceError::InvalidParams(e.to_string()))?;
                    let annotated = annotate_red_box_jpeg(&raw, elem.rect, 1.0)?;
                    BASE64.encode(annotated)
                } else {
                    raw_b64
                }
            } else {
                raw_b64
            }
        } else {
            raw_b64
        };

        Ok(json!({
            "mimeType": "image/jpeg",
            "base64": final_b64,
            "width": session.viewport_width,
            "height": session.viewport_height,
        }))
    }

    async fn rpc_back(&self, key: ProfileKey) -> Result<Value, BrowserServiceError> {
        let mut sessions = self.sessions.lock().await;
        let session = self.ensure_session(&mut sessions, &key).await?;
        session.screencast.assert_llm_permitted()?;
        let sid = session.page_session_id.as_deref();

        let hist = session
            .browser
            .cdp
            .send_with_session("Page.getNavigationHistory", json!({}), sid)
            .await?;
        if let (Some(idx), Some(entries)) = (
            hist.get("currentIndex").and_then(Value::as_u64),
            hist.get("entries").and_then(Value::as_array),
        ) {
            if idx > 0 {
                if let Some(entry_id) = entries
                    .get((idx - 1) as usize)
                    .and_then(|e| e.get("id"))
                    .and_then(Value::as_i64)
                {
                    let _ = session
                        .browser
                        .cdp
                        .send_with_session(
                            "Page.navigateToHistoryEntry",
                            json!({ "entryId": entry_id }),
                            sid,
                        )
                        .await;
                }
            }
        }

        let (snap, _) = capture_compiled_snapshot(session, DEFAULT_SNAPSHOT_ELEMENTS).await?;
        Ok(json!({ "status": "ok", "snapshot": snap }))
    }

    async fn rpc_close(&self, key: ProfileKey) -> Result<Value, BrowserServiceError> {
        if let Some(session) = self.sessions.lock().await.remove(&key) {
            if let Some(h) = session.screencast_listener {
                h.abort();
            }
            session.screencast.end_takeover();
            session.browser.hibernate(&self.vault).await?;
        }
        Ok(json!({ "closed": true }))
    }

    async fn rpc_clear_profile(&self, key: ProfileKey) -> Result<Value, BrowserServiceError> {
        let active_mounted = if let Some(session) = self.sessions.lock().await.remove(&key) {
            let mounted = session.browser.mounted.clone();
            if let Some(h) = session.screencast_listener {
                h.abort();
            }
            session.screencast.end_takeover();
            let _ = session.browser.hibernate(&self.vault).await;
            Some(mounted)
        } else {
            None
        };
        self.vault.delete_profile(&key, active_mounted.as_ref())?;
        Ok(json!({ "shredded": true }))
    }

    async fn rpc_takeover_start(&self, key: ProfileKey, params: Value) -> Result<Value, BrowserServiceError> {
        let mut sessions = self.sessions.lock().await;
        let session = self.ensure_session(&mut sessions, &key).await?;

        // Cleanly tear down any prior screencast listener / compositor stream BEFORE starting a new
        // takeover so 2nd/3rd/5th+ re-opens never hang on stale Chrome screencast frames.
        if let Some(old) = session.screencast_listener.take() {
            old.abort();
        }
        let sid_owned = session.page_session_id.clone();
        let sid = sid_owned.as_deref();
        let _ = tokio::time::timeout(
            Duration::from_secs(2),
            session.browser.cdp.page_stop_screencast(sid),
        )
        .await;
        session.screencast.end_takeover();
        refresh_page_location(session).await;

        // Default to mobile viewport (390x844 @2x) so phone takeover fills portrait screens cleanly
        // without desktop landscape letterboxing.
        let mobile = params.get("mobile").and_then(Value::as_bool).unwrap_or(true);
        let (vp_w, vp_h) = if mobile { MOBILE_VIEWPORT } else { DESKTOP_VIEWPORT };
        let dsf = if mobile { 2.0 } else { 1.0 };
        let sid = session.page_session_id.as_deref();
        session
            .browser
            .cdp
            .emulation_set_device_metrics_override(vp_w, vp_h, dsf, mobile, sid)
            .await?;
        session.mobile_viewport = mobile;
        session.viewport_width = vp_w;
        session.viewport_height = vp_h;

        let default_max_w = if mobile { 540 } else { 640 };
        let default_max_h = if mobile { 1280 } else { 960 };
        let cfg_override = ScreencastConfig {
            quality: params
                .get("quality")
                .and_then(Value::as_u64)
                .unwrap_or(55)
                .min(u8::MAX as u64) as u8,
            max_width: params
                .get("maxWidth")
                .and_then(Value::as_u64)
                .unwrap_or(default_max_w)
                .min(u32::MAX as u64) as u32,
            max_height: params
                .get("maxHeight")
                .and_then(Value::as_u64)
                .unwrap_or(default_max_h)
                .min(u32::MAX as u64) as u32,
            ..Default::default()
        };

        let cfg = session
            .screencast
            .start_cdp_screencast(
                &session.browser.cdp,
                session.page_session_id.as_deref(),
                Some(cfg_override),
            )
            .await?;

        // Invalidate any stale LLM snapshot while human is entering secrets.
        session.compiler.invalidate();

        let cdp = Arc::clone(&session.browser.cdp);
        let sc = Arc::clone(&session.screencast);
        let page_sid = session.page_session_id.clone();
        let mut rx = cdp.subscribe();
        session.screencast_listener = Some(tokio::spawn(async move {
            loop {
                let evt = match rx.recv().await {
                    Ok(evt) => evt,
                    Err(tokio::sync::broadcast::error::RecvError::Lagged(skipped)) => {
                        debug!(skipped, "screencast CDP event receiver lagged; continuing");
                        continue;
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                };
                if evt.method != "Page.screencastFrame" {
                    continue;
                }
                let Some(frame_sid) = evt.params.get("sessionId").and_then(Value::as_i64) else {
                    continue;
                };
                let data = evt
                    .params
                    .get("data")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_string();
                let meta = evt.params.get("metadata");
                let dev_w = meta
                    .and_then(|m| m.get("deviceWidth"))
                    .and_then(Value::as_u64)
                    .unwrap_or(640) as u32;
                let dev_h = meta
                    .and_then(|m| m.get("deviceHeight"))
                    .and_then(Value::as_u64)
                    .unwrap_or(960) as u32;
                let scale = meta
                    .and_then(|m| m.get("pageScaleFactor"))
                    .and_then(Value::as_f64)
                    .unwrap_or(1.0);
                let now_ms = SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .map(|d| d.as_millis() as u64)
                    .unwrap_or(0);
                let encoded_bytes = (data.len() * 3) / 4;

                let dropped_sid = sc.push_frame(ScreencastFrame {
                    cdp_frame_session_id: frame_sid,
                    jpeg_base64: data,
                    device_width: dev_w,
                    device_height: dev_h,
                    page_scale_factor: scale,
                    received_epoch_ms: now_ms,
                    encoded_bytes,
                });
                if let Some(old_sid) = dropped_sid {
                    let cdp_ack = Arc::clone(&cdp);
                    let sid_ack = page_sid.clone();
                    tokio::spawn(async move {
                        let _ = cdp_ack
                            .page_screencast_frame_ack(old_sid, sid_ack.as_deref())
                            .await;
                    });
                }
            }
        }));

        // Deliver an immediate initial frame (waiting briefly for a compositor frame, or capturing
        // a fast JPEG fallback) so static pages & 2nd+ re-opens render on frame 1 without hanging.
        tokio::time::sleep(Duration::from_millis(90)).await;
        let initial_frame = session.screencast.take_next_frame().ok().flatten();
        let (frame_b64, frame_sid) = if let Some(f) = initial_frame {
            session.last_frame_bytes = f.encoded_bytes;
            (Some(f.jpeg_base64), Some(f.cdp_frame_session_id))
        } else {
            let fallback = tokio::time::timeout(
                Duration::from_secs(3),
                session
                    .browser
                    .cdp
                    .page_capture_screenshot("jpeg", Some(cfg.quality), None, session.page_session_id.as_deref()),
            )
            .await
            .ok()
            .and_then(Result::ok);
            (fallback, None)
        };

        let passkey_hint = detect_passkey_hint(&session.current_url, &session.current_title, "", &[], false);

        Ok(json!({
            "active": true,
            "quality": cfg.quality,
            "maxWidth": cfg.max_width,
            "viewportWidth": session.viewport_width,
            "viewportHeight": session.viewport_height,
            "mobile": session.mobile_viewport,
            "url": session.current_url,
            "title": session.current_title,
            "frameBase64": frame_b64,
            "sessionId": frame_sid,
            "passkeyHint": passkey_hint,
        }))
    }

    async fn rpc_takeover_stop(&self, key: ProfileKey) -> Result<Value, BrowserServiceError> {
        let mut sessions = self.sessions.lock().await;
        if let Some(session) = sessions.get_mut(&key) {
            if let Some(h) = session.screencast_listener.take() {
                h.abort();
            }
            let _ = tokio::time::timeout(
                Duration::from_secs(2),
                session
                    .screencast
                    .stop_cdp_screencast(&session.browser.cdp, session.page_session_id.as_deref()),
            )
            .await;
            // Guarantee takeover state is unconditionally cleared even if stop_cdp_screencast timed out.
            session.screencast.end_takeover();
            session.password_focused = false;
        }
        Ok(json!({ "active": false }))
    }

    async fn rpc_takeover_frame(&self, key: ProfileKey, params: Value) -> Result<Value, BrowserServiceError> {
        let mut sessions = self.sessions.lock().await;
        let session = self.ensure_session(&mut sessions, &key).await?;
        let sid = session.page_session_id.as_deref();

        if let Some(ack_sid) = params.get("ackSessionId").and_then(Value::as_i64) {
            let _ = session.browser.cdp.page_screencast_frame_ack(ack_sid, sid).await;
            session.screencast.record_client_ack(ack_sid, session.last_frame_bytes);
        }

        let frame = session.screencast.take_next_frame()?;
        if let Some(ref f) = frame {
            session.last_frame_bytes = f.encoded_bytes;
        }
        let passkey_hint = detect_passkey_hint(&session.current_url, &session.current_title, "", &[], false);

        Ok(json!({
            "active": session.screencast.is_takeover_active(),
            "frameBase64": frame.as_ref().map(|f| &f.jpeg_base64),
            "sessionId": frame.as_ref().map(|f| f.cdp_frame_session_id),
            "width": session.viewport_width,
            "height": session.viewport_height,
            "url": session.current_url,
            "title": session.current_title,
            "passwordFocused": session.password_focused,
            "passkeyHint": passkey_hint,
        }))
    }

    async fn rpc_takeover_input(&self, key: ProfileKey, params: Value) -> Result<Value, BrowserServiceError> {
        let kind = params
            .get("kind")
            .and_then(Value::as_str)
            .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'kind'".into()))?;

        let mut sessions = self.sessions.lock().await;
        let session = self.ensure_session(&mut sessions, &key).await?;
        if !session.screencast.is_takeover_active() {
            return Err(BrowserServiceError::Screencast(ScreencastError::NotStreaming));
        }
        let sid = session.page_session_id.as_deref();

        match kind {
            "tap" => {
                let x = params.get("x").and_then(Value::as_f64).unwrap_or(0.0);
                let y = params.get("y").and_then(Value::as_f64).unwrap_or(0.0);
                dispatch_click(&session.browser.cdp, x, y, sid).await?;
                // Check DOM node at tapped coordinates for password input focus without reading its value.
                if let Ok(loc) = session
                    .browser
                    .cdp
                    .dom_get_node_for_location(x.round() as i32, y.round() as i32, sid)
                    .await
                {
                    if let Some(bnid) = loc.get("backendNodeId").and_then(Value::as_i64) {
                        session.password_focused =
                            is_backend_node_password(&session.browser.cdp, bnid, sid).await;
                    }
                }
            }
            "scroll" => {
                let x = params
                    .get("x")
                    .and_then(Value::as_f64)
                    .unwrap_or((session.viewport_width as f64) / 2.0);
                let y = params
                    .get("y")
                    .and_then(Value::as_f64)
                    .unwrap_or((session.viewport_height as f64) / 2.0);
                let dx = params.get("deltaX").and_then(Value::as_f64).unwrap_or(0.0);
                let dy = params.get("deltaY").and_then(Value::as_f64).unwrap_or(0.0);
                session
                    .browser
                    .cdp
                    .input_dispatch_mouse_event(
                        &MouseEventParams {
                            event_type: "mouseWheel".into(),
                            x,
                            y,
                            button: None,
                            click_count: None,
                            delta_x: Some(dx),
                            delta_y: Some(dy),
                            modifiers: None,
                        },
                        sid,
                    )
                    .await?;
            }
            "insert_text" => {
                let text = params
                    .get("text")
                    .and_then(Value::as_str)
                    .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'text'".into()))?;
                // Never log text — may contain user passwords or Arabic/RTL personal text.
                session.browser.cdp.input_insert_text(text, sid).await?;
            }
            "key" => {
                let key_name = params
                    .get("key")
                    .and_then(Value::as_str)
                    .ok_or_else(|| BrowserServiceError::InvalidParams("missing 'key'".into()))?;
                dispatch_special_key(&session.browser.cdp, key_name, sid).await?;
            }
            other => {
                return Err(BrowserServiceError::InvalidParams(format!(
                    "unsupported takeover input kind: {other}"
                )));
            }
        }

        Ok(json!({
            "ok": true,
            "passwordFocused": session.password_focused,
        }))
    }

    async fn rpc_takeover_viewport(
        &self,
        key: ProfileKey,
        params: Value,
    ) -> Result<Value, BrowserServiceError> {
        let mobile = params.get("mobile").and_then(Value::as_bool).unwrap_or(true);
        let (width, height) = if mobile { MOBILE_VIEWPORT } else { DESKTOP_VIEWPORT };

        let mut sessions = self.sessions.lock().await;
        let session = self.ensure_session(&mut sessions, &key).await?;
        let sid = session.page_session_id.as_deref();

        session
            .browser
            .cdp
            .emulation_set_device_metrics_override(width, height, if mobile { 2.0 } else { 1.0 }, mobile, sid)
            .await?;
        session.mobile_viewport = mobile;
        session.viewport_width = width;
        session.viewport_height = height;

        // Restart CDP screencast when takeover is active so Chrome immediately emits frames at the
        // new portrait/desktop aspect ratio instead of reusing stale dimensions.
        if session.screencast.is_takeover_active() {
            let _ = session.browser.cdp.page_stop_screencast(sid).await;
            let cfg_override = ScreencastConfig {
                max_width: if mobile { 540 } else { 640 },
                max_height: if mobile { 1280 } else { 960 },
                ..Default::default()
            };
            let _ = session
                .screencast
                .start_cdp_screencast(&session.browser.cdp, sid, Some(cfg_override))
                .await;
        }

        Ok(json!({
            "width": width,
            "height": height,
            "mobile": mobile,
        }))
    }

    /// Injects domain-scoped cookies (including `HttpOnly` auth cookies exported from mobile)
    /// and optional `localStorage` entries into the persistent `kira-cdp` Chrome profile.
    /// Never logs cookie or localStorage values.
    async fn rpc_sync_session(
        &self,
        key: ProfileKey,
        params: Value,
    ) -> Result<Value, BrowserServiceError> {
        let raw_url = params
            .get("url")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let raw_domain = params
            .get("domain")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());

        let target_url = if let Some(u) = raw_url {
            u.to_string()
        } else if let Some(d) = raw_domain {
            format!("https://{}/", d.trim_start_matches('.'))
        } else {
            return Err(BrowserServiceError::InvalidParams(
                "missing 'domain' or 'url' for browser.sync_session".into(),
            ));
        };
        if !is_scheme_allowed(&target_url) || !target_url.to_ascii_lowercase().starts_with("https://") {
            return Err(BrowserServiceError::Cdp(CdpError::BlockedScheme(target_url)));
        }

        let guard = SsrfGuard::new(
            self.resolver
                .clone()
                .unwrap_or_else(|| Arc::new(crate::ssrf_proxy::TokioHostResolver)),
            self.current_launcher_config().ssrf_policy,
        );
        let pinned = guard.check_url(&target_url).await?;
        let target_root = registrable_domain(&pinned.host);

        let raw_cookies = params
            .get("cookies")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let sanitized_cookies = sanitize_cookies_for_cdp(&raw_cookies, &pinned.host, &target_root);

        let local_storage_entries: Vec<(String, String)> = params
            .get("localStorage")
            .and_then(Value::as_object)
            .map(|m| {
                m.iter()
                    .take(64)
                    .filter_map(|(k, v)| {
                        let val = v.as_str()?;
                        if k.len() <= 256 && val.len() <= 16_384 {
                            Some((k.clone(), val.to_string()))
                        } else {
                            None
                        }
                    })
                    .collect()
            })
            .unwrap_or_default();

        let mut sessions = self.sessions.lock().await;
        let session = self.ensure_session(&mut sessions, &key).await?;
        let sid = session.page_session_id.as_deref();

        let _ = session
            .browser
            .cdp
            .send_with_session("Network.enable", json!({}), sid)
            .await;

        let mut cookies_applied = 0usize;
        if !sanitized_cookies.is_empty() {
            // Write directly into the persistent BrowserContext cookie store (`Storage.setCookies`)
            // so cross-domain auth cookies (`.x.com` + `.twitter.com`) are immediately available to
            // all future requests and persist across navigations/hibernation.
            if session
                .browser
                .cdp
                .storage_set_cookies(&sanitized_cookies, sid)
                .await
                .is_ok()
                || session
                    .browser
                    .cdp
                    .network_set_cookies(&sanitized_cookies, sid)
                    .await
                    .is_ok()
            {
                cookies_applied = sanitized_cookies.len();
            } else {
                // Per-cookie fallback so a single rejected cookie never aborts valid auth cookies.
                for single in &sanitized_cookies {
                    let batch = std::slice::from_ref(single);
                    if session.browser.cdp.storage_set_cookies(batch, sid).await.is_ok()
                        || session.browser.cdp.network_set_cookies(batch, sid).await.is_ok()
                    {
                        cookies_applied += 1;
                    }
                }
            }
        }

        // Read back from Chrome's actual cookie jar (`Storage.getCookies` -> `Network.getAllCookies`)
        // to verify persistence and surface safe diagnostics (names/domains/flags ONLY — NEVER values).
        let jar_raw = match session.browser.cdp.storage_get_cookies(sid).await {
            Ok(v) => Ok(v),
            Err(_) => session.browser.cdp.network_get_all_cookies(sid).await,
        };
        let (jar_verified, verified_meta): (bool, Vec<Value>) = match jar_raw
            .ok()
            .and_then(|v| v.get("cookies").and_then(Value::as_array).cloned())
        {
            Some(jar) => (true, extract_safe_cookie_diagnostics(&jar, &target_root)),
            None => (false, Vec::new()),
        };
        let verified_in_cdp_jar = verified_meta.len();
        let has_auth_cookies = jar_verified
            && verified_meta.iter().any(|c| {
                matches!(
                    c.get("name").and_then(Value::as_str).unwrap_or(""),
                    "auth_token" | "ct0" | "twid" | "kdt" | "session" | "sessionid"
                )
            });

        let mut local_storage_applied = 0usize;
        if !local_storage_entries.is_empty() {
            let current_host = url::Url::parse(&session.current_url)
                .ok()
                .and_then(|u| u.host_str().map(|h| h.to_ascii_lowercase()))
                .unwrap_or_default();
            if current_host != pinned.host {
                let origin_url = format!("https://{}/", pinned.host);
                session.browser.cdp.page_navigate(&origin_url, sid).await?;
                session.current_url = origin_url;
                wait_for_navigation_settle(session).await;
            }
            let payload_json = serde_json::to_string(&local_storage_entries).unwrap_or_else(|_| "[]".into());
            let expr = format!(
                "(function(entries){{var n=0;for(var i=0;i<entries.length;i++){{try{{window.localStorage.setItem(entries[i][0],entries[i][1]);n++;}}catch(_e){{}}}}return n;}})({payload_json})"
            );
            if let Ok(res) = session
                .browser
                .cdp
                .send_with_session(
                    "Runtime.evaluate",
                    json!({ "expression": expr, "returnByValue": true }),
                    sid,
                )
                .await
            {
                local_storage_applied = res
                    .get("result")
                    .and_then(|r| r.get("value"))
                    .and_then(Value::as_u64)
                    .unwrap_or(0) as usize;
            }
        }

        info!(
            space_id = %key.space_id(),
            profile_id = %key.profile_id(),
            domain = %pinned.host,
            cookies_applied,
            verified_in_cdp_jar,
            has_auth_cookies,
            local_storage_applied,
            "synced encrypted browser session into persistent kira-cdp profile"
        );

        let synced = cookies_applied > 0
            || local_storage_applied > 0
            || (sanitized_cookies.is_empty() && local_storage_entries.is_empty());

        Ok(json!({
            "synced": synced,
            "domain": pinned.host,
            "cookiesApplied": cookies_applied,
            "jarVerified": jar_verified,
            "verifiedInCdpJar": verified_in_cdp_jar,
            "hasAuthCookies": has_auth_cookies,
            "cookieNamesApplied": verified_meta,
            "localStorageApplied": local_storage_applied,
        }))
    }

    /// Reads or updates runtime browser configuration (such as optional outbound HTTP/SOCKS5 proxy).
    async fn rpc_config(&self, params: Value) -> Result<Value, BrowserServiceError> {
        if let Some(proxy_val) = params.get("upstreamProxy") {
            let next_proxy = match proxy_val {
                Value::Null => None,
                Value::String(s) => {
                    let trimmed = s.trim();
                    if trimmed.is_empty() {
                        None
                    } else {
                        crate::ssrf_proxy::validate_upstream_proxy_url(trimmed)
                            .map_err(BrowserServiceError::InvalidParams)?;
                        Some(trimmed.to_string())
                    }
                }
                _ => {
                    return Err(BrowserServiceError::InvalidParams(
                        "upstreamProxy must be a string or null".into(),
                    ))
                }
            };
            {
                let mut cfg = self
                    .launcher_config
                    .write()
                    .expect("launcher_config lock poisoned");
                cfg.ssrf_policy.upstream_proxy = next_proxy;
            }
            // Hibernate existing browser instances so subsequent navigations pick up the new proxy.
            let old_sessions: Vec<ManagedSession> = {
                let mut map = self.sessions.lock().await;
                map.drain().map(|(_, s)| s).collect()
            };
            for session in old_sessions {
                if let Some(h) = session.screencast_listener {
                    h.abort();
                }
                session.screencast.end_takeover();
                let _ = session.browser.hibernate(&self.vault).await;
            }
        }

        let cfg = self.current_launcher_config();
        let proxy_redacted = cfg.ssrf_policy.upstream_proxy.as_deref().and_then(|raw| {
            url::Url::parse(raw).ok().map(|u| {
                let host = u.host_str().unwrap_or("");
                let port = u.port_or_known_default().unwrap_or(0);
                format!("{}://{}:{}", u.scheme(), host, port)
            })
        });
        Ok(json!({
            "headless": cfg.headless,
            "xvfbAvailable": crate::launcher::discover_xvfb_binary().is_some(),
            "upstreamProxyConfigured": cfg.ssrf_policy.upstream_proxy.is_some(),
            "upstreamProxyRedacted": proxy_redacted,
        }))
    }
}

fn registrable_domain(host: &str) -> String {
    let clean = host.trim().trim_start_matches('.').to_ascii_lowercase();
    let parts: Vec<&str> = clean.split('.').filter(|s| !s.is_empty()).collect();
    if parts.len() <= 2 {
        return clean;
    }
    let last = parts[parts.len() - 1];
    let second_last = parts[parts.len() - 2];
    let multi_part_tld = matches!(
        (second_last, last),
        ("co" | "com" | "org" | "net" | "gov" | "edu" | "ac", "uk" | "au" | "jp" | "nz" | "br" | "eg" | "in" | "za")
    );
    if multi_part_tld && parts.len() >= 3 {
        format!("{}.{}.{}", parts[parts.len() - 3], second_last, last)
    } else {
        format!("{second_last}.{last}")
    }
}

fn related_registrable_domains(target_root: &str) -> Vec<&str> {
    match target_root {
        "x.com" | "twitter.com" => vec!["x.com", "twitter.com"],
        other => vec![other],
    }
}

fn cookie_domain_matches_root(cookie_domain: &str, target_root: &str) -> bool {
    let cd = cookie_domain.trim().trim_start_matches('.').to_ascii_lowercase();
    if cd.is_empty() || target_root.is_empty() {
        return false;
    }
    related_registrable_domains(target_root)
        .into_iter()
        .any(|root| cd == root || cd.ends_with(&format!(".{root}")))
}

/// Converts raw exported mobile cookies into Chrome CDP `Storage.setCookies` / `Network.setCookies`
/// payloads while preserving `HttpOnly`, leading-dot domain scope, RFC 6265bis `__Host-` / `__Secure-`
/// constraints, `SameSite=None => Secure=true`, and Unix-second `expires` normalization.
pub(crate) fn sanitize_cookies_for_cdp(
    raw_cookies: &[Value],
    fallback_host: &str,
    target_root: &str,
) -> Vec<Value> {
    let mut out: Vec<Value> = Vec::with_capacity(raw_cookies.len().min(200));
    for c in raw_cookies.iter() {
        if out.len() >= 200 {
            break;
        }
        let Some(obj) = c.as_object() else { continue };
        let name = obj.get("name").and_then(Value::as_str).unwrap_or("").trim();
        let value = obj.get("value").and_then(Value::as_str).unwrap_or("");
        if name.is_empty() || name.len() > 256 || value.len() > 16_384 {
            continue;
        }
        let cookie_domain = obj
            .get("domain")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(fallback_host);
        if !cookie_domain_matches_root(cookie_domain, target_root) {
            continue;
        }
        let is_host_prefix = name.starts_with("__Host-");
        let is_secure_prefix = name.starts_with("__Secure-");
        let path = if is_host_prefix {
            "/"
        } else {
            obj.get("path")
                .and_then(Value::as_str)
                .filter(|s| s.starts_with('/'))
                .unwrap_or("/")
        };
        let norm_same_site = obj.get("sameSite").and_then(Value::as_str).and_then(|ss| {
            match ss.trim().to_ascii_lowercase().as_str() {
                "strict" => Some("Strict"),
                "lax" => Some("Lax"),
                "none" | "no_restriction" => Some("None"),
                _ => None,
            }
        });
        let mut secure = obj.get("secure").and_then(Value::as_bool).unwrap_or(true);
        if is_host_prefix || is_secure_prefix || norm_same_site == Some("None") {
            secure = true;
        }
        let http_only = obj.get("httpOnly").and_then(Value::as_bool).unwrap_or(false);

        let mut cdp_cookie = json!({
            "name": name,
            "value": value,
            "path": path,
            "secure": secure,
            "httpOnly": http_only,
        });
        if is_host_prefix {
            let clean_host = cookie_domain.trim_start_matches('.');
            cdp_cookie["url"] = json!(format!("https://{clean_host}/"));
        } else {
            // Preserve exact leading dot (e.g. `.x.com`, `.twitter.com`) for domain-wide cookies.
            cdp_cookie["domain"] = json!(cookie_domain);
        }
        if let Some(n) = norm_same_site {
            cdp_cookie["sameSite"] = json!(n);
        }
        if let Some(raw_exp) = obj.get("expires").and_then(Value::as_f64) {
            if raw_exp.is_finite() && raw_exp > 0.0 {
                // Convert accidental Unix milliseconds into Unix seconds required by CDP.
                let exp_secs = if raw_exp > 1_000_000_000_000.0 {
                    raw_exp / 1000.0
                } else {
                    raw_exp
                };
                cdp_cookie["expires"] = json!(exp_secs);
            }
        }
        out.push(cdp_cookie);
    }
    out
}

/// Extracts non-sensitive cookie metadata (name, domain, httpOnly, secure, sameSite ONLY — NEVER values).
pub(crate) fn extract_safe_cookie_diagnostics(cookies: &[Value], target_root: &str) -> Vec<Value> {
    cookies
        .iter()
        .filter_map(|c| {
            let obj = c.as_object()?;
            let name = obj.get("name").and_then(Value::as_str)?.trim();
            if name.is_empty() {
                return None;
            }
            let domain = obj
                .get("domain")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .or_else(|| {
                    obj.get("url")
                        .and_then(Value::as_str)
                        .and_then(|u| url::Url::parse(u).ok())
                        .and_then(|u| u.host_str().map(ToString::to_string))
                        .map(|_| "")
                })
                .unwrap_or(target_root);
            let resolved_domain = if domain.is_empty() {
                obj.get("url")
                    .and_then(Value::as_str)
                    .and_then(|u| url::Url::parse(u).ok())
                    .and_then(|u| u.host_str().map(ToString::to_string))
                    .unwrap_or_else(|| target_root.to_string())
            } else {
                domain.to_string()
            };
            if !cookie_domain_matches_root(&resolved_domain, target_root) {
                return None;
            }
            let mut meta = json!({
                "name": name,
                "domain": resolved_domain,
                "httpOnly": obj.get("httpOnly").and_then(Value::as_bool).unwrap_or(false),
                "secure": obj.get("secure").and_then(Value::as_bool).unwrap_or(false),
            });
            if let Some(ss) = obj.get("sameSite").and_then(Value::as_str) {
                meta["sameSite"] = json!(ss);
            }
            Some(meta)
        })
        .collect()
}

fn is_retryable_cdp_transport_error(err: &BrowserServiceError) -> bool {
    matches!(
        err,
        BrowserServiceError::Cdp(CdpError::Closed | CdpError::Io(_) | CdpError::WebSocket(_))
            | BrowserServiceError::Launcher(LauncherError::Cdp(
                CdpError::Closed | CdpError::Io(_) | CdpError::WebSocket(_)
            ))
    )
}

fn is_cdp_timeout_error(err: &BrowserServiceError) -> bool {
    matches!(
        err,
        BrowserServiceError::Cdp(CdpError::Timeout(_))
            | BrowserServiceError::Launcher(LauncherError::Cdp(CdpError::Timeout(_)))
    )
}

fn can_respawn_method(method: &str) -> bool {
    matches!(
        method,
        "browser.open"
            | "browser.snapshot"
            | "browser.screenshot"
            | "browser.back"
            | "browser.takeover.start"
            | "browser.sync_session"
    )
}

fn extract_profile_key(params: &Value) -> Result<ProfileKey, BrowserServiceError> {
    let space_id = params
        .get("spaceId")
        .and_then(Value::as_str)
        .unwrap_or("default");
    let profile_id = params
        .get("profileId")
        .and_then(Value::as_str)
        .unwrap_or("default");
    Ok(ProfileKey::new(space_id, profile_id)?)
}

async fn wait_for_navigation_settle(session: &ManagedSession) {
    let mut rx = session.browser.cdp.subscribe();
    let sid = session.page_session_id.as_deref();
    let deadline = tokio::time::Instant::now() + Duration::from_millis(2_500);
    loop {
        let now = tokio::time::Instant::now();
        if now >= deadline {
            break;
        }
        match tokio::time::timeout(deadline - now, rx.recv()).await {
            Ok(Ok(evt))
                if (evt.method == "Page.loadEventFired" || evt.method == "Page.domContentEventFired")
                    && (sid.is_none() || evt.session_id.as_deref() == sid) =>
            {
                tokio::time::sleep(Duration::from_millis(120)).await;
                break;
            }
            Ok(Ok(_)) | Ok(Err(tokio::sync::broadcast::error::RecvError::Lagged(_))) => continue,
            _ => break,
        }
    }
    // Brief SPA hydration settle: static pages pass on iteration 0 (0ms overhead), while React/X SPAs
    // get up to 2.5s to mount visible content instead of returning an empty skeleton.
    let spa_deadline = tokio::time::Instant::now() + Duration::from_millis(2_500);
    loop {
        let text_len = session
            .browser
            .cdp
            .send_with_session(
                "Runtime.evaluate",
                json!({
                    "expression": "(document.body && document.body.innerText ? document.body.innerText.trim().length : 0)",
                    "returnByValue": true
                }),
                sid,
            )
            .await
            .ok()
            .and_then(|v| v.get("result")?.get("value")?.as_u64())
            .unwrap_or(0);
        if text_len >= 40 || tokio::time::Instant::now() >= spa_deadline {
            break;
        }
        tokio::time::sleep(Duration::from_millis(250)).await;
    }
}

async fn refresh_page_location(session: &mut ManagedSession) {
    let sid = session.page_session_id.as_deref();
    if let Ok(hist) = session
        .browser
        .cdp
        .send_with_session("Page.getNavigationHistory", json!({}), sid)
        .await
    {
        if let (Some(idx), Some(entries)) = (
            hist.get("currentIndex").and_then(Value::as_u64),
            hist.get("entries").and_then(Value::as_array),
        ) {
            if let Some(entry) = entries.get(idx as usize) {
                if let Some(live_url) = entry.get("url").and_then(Value::as_str).filter(|s| !s.is_empty()) {
                    session.current_url = live_url.to_string();
                }
                if let Some(live_title) = entry.get("title").and_then(Value::as_str) {
                    session.current_title = live_title.to_string();
                }
            }
        }
    }
}

async fn capture_compiled_snapshot(
    session: &mut ManagedSession,
    max_elements: usize,
) -> Result<(BrowserPageSnapshot, Option<PasskeyHint>), BrowserServiceError> {
    capture_compiled_snapshot_with_options(session, max_elements, 0, None, None).await
}

async fn capture_compiled_snapshot_with_options(
    session: &mut ManagedSession,
    max_elements: usize,
    offset: usize,
    query: Option<String>,
    selector: Option<String>,
) -> Result<(BrowserPageSnapshot, Option<PasskeyHint>), BrowserServiceError> {
    refresh_page_location(session).await;
    let sid = session.page_session_id.as_deref();
    let metrics_val = session.browser.cdp.page_get_layout_metrics(sid).await.unwrap_or(Value::Null);
    let viewport = parse_viewport_metrics(&metrics_val, session.viewport_width, session.viewport_height);

    let ax_val = match session
        .browser
        .cdp
        .accessibility_get_full_ax_tree(None, sid)
        .await
    {
        Ok(v) => v,
        Err(CdpError::Timeout(_)) => {
            tracing::warn!("Accessibility.getFullAXTree timed out; retrying with bounded depth=8");
            match session
                .browser
                .cdp
                .accessibility_get_full_ax_tree(Some(8), sid)
                .await
            {
                Ok(v) => v,
                Err(CdpError::Timeout(_)) => Value::Null,
                Err(e) => return Err(e.into()),
            }
        }
        Err(e) => return Err(e.into()),
    };
    let dom_val = match session
        .browser
        .cdp
        .dom_snapshot_capture_snapshot(&[], true, sid)
        .await
    {
        Ok(v) => v,
        Err(CdpError::Timeout(_)) if !ax_val.is_null() => Value::Null,
        Err(e) => return Err(e.into()),
    };

    let mut ax_nodes = parse_cdp_ax_tree(&ax_val);
    let mut dom_meta = parse_cdp_dom_snapshot(&dom_val);

    // Merge OOPIF child iframe AX & DOM trees so cross-process iframes are visible generically.
    if let Ok(targets) = session.browser.cdp.send("Target.getTargets", json!({})).await {
        if let Some(arr) = targets.get("targetInfos").and_then(Value::as_array) {
            for t in arr.iter().take(6) {
                if t.get("type").and_then(Value::as_str) != Some("iframe") {
                    continue;
                }
                let Some(tid) = t.get("targetId").and_then(Value::as_str) else {
                    continue;
                };
                if let Ok(att) = session
                    .browser
                    .cdp
                    .send("Target.attachToTarget", json!({ "targetId": tid, "flatten": true }))
                    .await
                {
                    if let Some(child_sid) = att.get("sessionId").and_then(Value::as_str) {
                        let _ = session
                            .browser
                            .cdp
                            .send_with_session("Accessibility.enable", json!({}), Some(child_sid))
                            .await;
                        if let Ok(child_ax) = session
                            .browser
                            .cdp
                            .accessibility_get_full_ax_tree(None, Some(child_sid))
                            .await
                        {
                            ax_nodes.extend(parse_cdp_ax_tree(&child_ax));
                        }
                        if let Ok(child_dom) = session
                            .browser
                            .cdp
                            .dom_snapshot_capture_snapshot(&[], true, Some(child_sid))
                            .await
                        {
                            dom_meta.extend(parse_cdp_dom_snapshot(&child_dom));
                        }
                        let _ = session
                            .browser
                            .cdp
                            .send("Target.detachFromTarget", json!({ "sessionId": child_sid }))
                            .await;
                    }
                }
            }
        }
    }

    // Optional selector scoping: evaluate DOM.querySelectorAll on the document root without silent fallback.
    let (selector_matched, matched_roots, allowed_backend_ids) = if let Some(sel) = selector.as_deref() {
        let mut matched_ids = std::collections::HashSet::new();
        let mut root_matches = 0usize;
        if let Ok(doc) = session
            .browser
            .cdp
            .send_with_session("DOM.getDocument", json!({ "depth": -1, "pierce": true }), sid)
            .await
        {
            if let Some(root_node_id) = doc
                .get("root")
                .and_then(|r| r.get("nodeId"))
                .and_then(Value::as_i64)
            {
                if let Ok(qres) = session
                    .browser
                    .cdp
                    .send_with_session(
                        "DOM.querySelectorAll",
                        json!({ "nodeId": root_node_id, "selector": sel }),
                        sid,
                    )
                    .await
                {
                    if let Some(node_ids) = qres.get("nodeIds").and_then(Value::as_array) {
                        root_matches = node_ids.len();
                        for nid_val in node_ids.iter().take(40) {
                            let Some(nid) = nid_val.as_i64() else { continue };
                            if let Ok(desc) = session
                                .browser
                                .cdp
                                .send_with_session(
                                    "DOM.describeNode",
                                    json!({ "nodeId": nid, "depth": -1, "pierce": true }),
                                    sid,
                                )
                                .await
                            {
                                collect_backend_node_ids(desc.get("node"), &mut matched_ids);
                            }
                        }
                    }
                }
            }
        }
        (Some(root_matches > 0), Some(root_matches), Some(matched_ids))
    } else {
        (None, None, None)
    };

    // Derive visible text excerpt from static text AX nodes AND open Shadow DOM text
    // (e.g. X Chat's `dm-message-scroller`) without missing custom-element shadow trees.
    let mut visible_text: String = ax_nodes
        .iter()
        .filter(|n| !n.ignored && n.role.eq_ignore_ascii_case("statictext") && !n.name.trim().is_empty())
        .map(|n| n.name.trim())
        .take(80)
        .collect::<Vec<_>>()
        .join(" ");
    if selector_matched != Some(false) {
        if let Ok(shadow_eval) = session
            .browser
            .cdp
            .send_with_session(
                "Runtime.evaluate",
                json!({
                    "expression": "(function(){try{var out=[];function walk(r){if(!r)return;var all=r.querySelectorAll?r.querySelectorAll('*'):[];for(var i=0;i<all.length&&out.join(' ').length<1400;i++){if(all[i].shadowRoot){var t=String(all[i].shadowRoot.textContent||'').replace(/\\s+/g,' ').trim();if(t)out.push(t);walk(all[i].shadowRoot);}}}walk(document);return out.join(' | ').slice(0,1200);}catch(e){return '';}})()",
                    "returnByValue": true
                }),
                sid,
            )
            .await
        {
            if let Some(stxt) = shadow_eval
                .get("result")
                .and_then(|r| r.get("value"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
            {
                if visible_text.is_empty() {
                    visible_text = stxt.to_string();
                } else if !visible_text.contains(stxt) {
                    visible_text = format!("{visible_text} | {stxt}");
                }
            }
        }
    }

    let ax_labels: Vec<&str> = ax_nodes.iter().map(|n| n.name.as_str()).collect();
    let passkey_hint = detect_passkey_hint(
        &session.current_url,
        &session.current_title,
        &visible_text,
        &ax_labels,
        false,
    );

    let compile_opts = SnapshotCompileOptions {
        max_elements,
        offset,
        query,
        selector_matched,
        matched_roots,
        allowed_backend_ids,
    };
    let snap = session.compiler.compile_with_options(
        &session.current_url,
        &session.current_title,
        viewport,
        &ax_nodes,
        &dom_meta,
        &visible_text,
        &compile_opts,
    );
    Ok((snap, passkey_hint))
}

fn collect_backend_node_ids(node: Option<&Value>, out: &mut std::collections::HashSet<i64>) {
    let Some(n) = node else { return };
    if let Some(bid) = n.get("backendNodeId").and_then(Value::as_i64) {
        if bid > 0 {
            out.insert(bid);
        }
    }
    if let Some(children) = n.get("children").and_then(Value::as_array) {
        for c in children {
            collect_backend_node_ids(Some(c), out);
        }
    }
    if let Some(shadows) = n.get("shadowRoots").and_then(Value::as_array) {
        for s in shadows {
            collect_backend_node_ids(Some(s), out);
        }
    }
    if let Some(content_doc) = n.get("contentDocument") {
        collect_backend_node_ids(Some(content_doc), out);
    }
}

fn parse_viewport_metrics(val: &Value, fallback_w: u32, fallback_h: u32) -> ViewportMetrics {
    let visual = val.get("cssVisualViewport").or_else(|| val.get("visualViewport"));
    let content = val.get("cssContentSize").or_else(|| val.get("contentSize"));
    ViewportMetrics {
        width: visual
            .and_then(|v| v.get("clientWidth"))
            .and_then(Value::as_f64)
            .unwrap_or(fallback_w as f64),
        height: visual
            .and_then(|v| v.get("clientHeight"))
            .and_then(Value::as_f64)
            .unwrap_or(fallback_h as f64),
        scroll_x: visual
            .and_then(|v| v.get("pageX"))
            .and_then(Value::as_f64)
            .unwrap_or(0.0),
        scroll_y: visual
            .and_then(|v| v.get("pageY"))
            .and_then(Value::as_f64)
            .unwrap_or(0.0),
        content_height: content
            .and_then(|c| c.get("height"))
            .and_then(Value::as_f64)
            .unwrap_or(fallback_h as f64),
    }
}

async fn query_element_rect(
    cdp: &Arc<crate::cdp::CdpClient>,
    backend_node_id: i64,
    sid: Option<&str>,
) -> Option<Rect> {
    let quads = cdp.dom_get_content_quads(backend_node_id, sid).await.ok()?;
    let q = quads.get("quads")?.as_array()?.first()?.as_array()?;
    if q.len() < 8 {
        return None;
    }
    let xs = [q[0].as_f64()?, q[2].as_f64()?, q[4].as_f64()?, q[6].as_f64()?];
    let ys = [q[1].as_f64()?, q[3].as_f64()?, q[5].as_f64()?, q[7].as_f64()?];
    let min_x = xs.into_iter().fold(f64::INFINITY, f64::min);
    let max_x = xs.into_iter().fold(f64::NEG_INFINITY, f64::max);
    let min_y = ys.into_iter().fold(f64::INFINITY, f64::min);
    let max_y = ys.into_iter().fold(f64::NEG_INFINITY, f64::max);
    Some(Rect {
        x: min_x,
        y: min_y,
        width: (max_x - min_x).max(1.0),
        height: (max_y - min_y).max(1.0),
    })
}

async fn is_backend_node_password(
    cdp: &Arc<crate::cdp::CdpClient>,
    backend_node_id: i64,
    sid: Option<&str>,
) -> bool {
    let Ok(desc) = cdp
        .send_with_session("DOM.describeNode", json!({ "backendNodeId": backend_node_id }), sid)
        .await
    else {
        return false;
    };
    let Some(attrs) = desc
        .get("node")
        .and_then(|n| n.get("attributes"))
        .and_then(Value::as_array)
    else {
        return false;
    };
    let mut i = 0;
    while i + 1 < attrs.len() {
        let name = attrs[i].as_str().unwrap_or("");
        let val = attrs[i + 1].as_str().unwrap_or("");
        if name.eq_ignore_ascii_case("type") && val.eq_ignore_ascii_case("password") {
            return true;
        }
        if name.eq_ignore_ascii_case("autocomplete") && val.to_ascii_lowercase().contains("password") {
            return true;
        }
        i += 2;
    }
    false
}

async fn dispatch_click(
    cdp: &Arc<crate::cdp::CdpClient>,
    x: f64,
    y: f64,
    sid: Option<&str>,
) -> Result<(), CdpError> {
    cdp.input_dispatch_mouse_event(
        &MouseEventParams {
            event_type: "mouseMoved".into(),
            x,
            y,
            button: None,
            click_count: None,
            delta_x: None,
            delta_y: None,
            modifiers: None,
        },
        sid,
    )
    .await?;
    cdp.input_dispatch_mouse_event(
        &MouseEventParams {
            event_type: "mousePressed".into(),
            x,
            y,
            button: Some("left".into()),
            click_count: Some(1),
            delta_x: None,
            delta_y: None,
            modifiers: None,
        },
        sid,
    )
    .await?;
    cdp.input_dispatch_mouse_event(
        &MouseEventParams {
            event_type: "mouseReleased".into(),
            x,
            y,
            button: Some("left".into()),
            click_count: Some(1),
            delta_x: None,
            delta_y: None,
            modifiers: None,
        },
        sid,
    )
    .await?;
    debug!("dispatched click at ({x:.1}, {y:.1})");
    Ok(())
}

async fn enforce_hitl_decision(
    decision: Decision,
    approved: bool,
    cdp: &Arc<crate::cdp::CdpClient>,
    sid: Option<&str>,
) -> Result<Option<Value>, BrowserServiceError> {
    match decision {
        Decision::RequireHumanTakeover { reason, detail } => Ok(Some(json!({
            "status": "require_takeover",
            "reason": reason,
            "detail": detail,
        }))),
        Decision::RequireHitl {
            summary,
            matched_rule,
            target_rect,
        } if !approved => {
            let raw_b64 = cdp
                .page_capture_screenshot("jpeg", Some(75), None, sid)
                .await?;
            let raw_bytes = BASE64
                .decode(raw_b64.as_bytes())
                .map_err(|e| BrowserServiceError::InvalidParams(e.to_string()))?;
            let annotated = if let Some(rect) = target_rect {
                annotate_red_box_jpeg(&raw_bytes, rect, 1.0)?
            } else {
                raw_bytes
            };
            Ok(Some(json!({
                "status": "require_hitl",
                "summary": summary,
                "matchedRule": matched_rule,
                "targetRect": target_rect,
                "annotatedScreenshotBase64": BASE64.encode(annotated),
            })))
        }
        Decision::Allow | Decision::RequireHitl { .. } => Ok(None),
    }
}

pub(crate) fn classify_focus_action(
    page_url: &str,
    resolved: &crate::snapshot::ResolvedElement,
) -> Decision {
    classify_action(&ActionTarget {
        page_url,
        action: ActionKind::Click,
        role: &resolved.role,
        tag: &resolved.tag,
        label: &resolved.label,
        input_type: resolved.input_type.as_deref(),
        autocomplete: resolved.autocomplete.as_deref(),
        form_method: resolved.form_method.as_deref(),
        rect: Some(resolved.rect),
    })
}

pub(crate) fn classify_press_key_action(
    main_key: &str,
    current_url: &str,
    password_focused: bool,
    target_ref: Option<(&str, &crate::snapshot::ResolvedElement)>,
) -> Decision {
    let is_activating_key = main_key.eq_ignore_ascii_case("enter")
        || main_key.eq_ignore_ascii_case("return")
        || main_key.eq_ignore_ascii_case("space")
        || main_key == " ";
    if let Some((page_url, resolved)) = target_ref {
        let action = if is_activating_key {
            ActionKind::PressEnter
        } else {
            ActionKind::Click
        };
        classify_action(&ActionTarget {
            page_url,
            action,
            role: &resolved.role,
            tag: &resolved.tag,
            label: &resolved.label,
            input_type: resolved.input_type.as_deref(),
            autocomplete: resolved.autocomplete.as_deref(),
            form_method: resolved.form_method.as_deref(),
            rect: Some(resolved.rect),
        })
    } else if is_activating_key || password_focused {
        classify_action(&ActionTarget {
            page_url: current_url,
            action: if is_activating_key {
                ActionKind::PressEnter
            } else {
                ActionKind::Click
            },
            role: "",
            tag: "",
            label: "",
            input_type: if password_focused {
                Some("password")
            } else {
                None
            },
            autocomplete: None,
            form_method: None,
            rect: None,
        })
    } else {
        Decision::Allow
    }
}

/// Parses a key chord like `"Control+Shift+Enter"` into a CDP modifier bitmask
/// (`Alt=1`, `Control=2`, `Meta=4`, `Shift=8`) and the primary key token.
pub(crate) fn parse_key_spec(key_spec: &str) -> (i32, &str) {
    let trimmed = key_spec.trim();
    if trimmed == "+" {
        return (0, "+");
    }
    let parts: Vec<&str> = trimmed.split('+').collect();
    if parts.len() <= 1 {
        return (0, trimmed);
    }
    let (mod_parts, main_key) = if parts.last().is_some_and(|p| p.is_empty()) && parts.len() >= 2 {
        (&parts[..parts.len() - 2], "+")
    } else {
        (&parts[..parts.len() - 1], parts[parts.len() - 1].trim())
    };
    let mut modifiers = 0i32;
    for m in mod_parts {
        match m.trim().to_ascii_lowercase().as_str() {
            "alt" | "option" => modifiers |= 1,
            "control" | "ctrl" => modifiers |= 2,
            "meta" | "cmd" | "command" | "super" => modifiers |= 4,
            "shift" => modifiers |= 8,
            _ => {}
        }
    }
    (modifiers, main_key)
}

async fn dispatch_special_key(
    cdp: &Arc<crate::cdp::CdpClient>,
    key_spec: &str,
    sid: Option<&str>,
) -> Result<(), CdpError> {
    let (modifiers_bits, main_key) = parse_key_spec(key_spec);
    let has_shortcut_mod = (modifiers_bits & (1 | 2 | 4)) != 0;
    let modifiers = if modifiers_bits != 0 {
        Some(modifiers_bits)
    } else {
        None
    };
    let (key, code, vk, text): (String, String, i32, Option<String>) = match main_key {
        "Enter" | "Return" => (
            "Enter".into(),
            "Enter".into(),
            13,
            if has_shortcut_mod { None } else { Some("\r".to_string()) },
        ),
        "Backspace" => ("Backspace".into(), "Backspace".into(), 8, None),
        "Tab" => ("Tab".into(), "Tab".into(), 9, None),
        "Escape" | "Esc" => ("Escape".into(), "Escape".into(), 27, None),
        "Delete" => ("Delete".into(), "Delete".into(), 46, None),
        "Space" | " " => (
            " ".into(),
            "Space".into(),
            32,
            if has_shortcut_mod { None } else { Some(" ".to_string()) },
        ),
        "ArrowLeft" => ("ArrowLeft".into(), "ArrowLeft".into(), 37, None),
        "ArrowUp" => ("ArrowUp".into(), "ArrowUp".into(), 38, None),
        "ArrowRight" => ("ArrowRight".into(), "ArrowRight".into(), 39, None),
        "ArrowDown" => ("ArrowDown".into(), "ArrowDown".into(), 40, None),
        "Home" => ("Home".into(), "Home".into(), 36, None),
        "End" => ("End".into(), "End".into(), 35, None),
        "PageUp" => ("PageUp".into(), "PageUp".into(), 33, None),
        "PageDown" => ("PageDown".into(), "PageDown".into(), 34, None),
        other if other.len() == 1 => {
            let ch = other.chars().next().unwrap();
            let upper = ch.to_ascii_uppercase();
            let code = if upper.is_ascii_alphabetic() {
                format!("Key{upper}")
            } else if ch.is_ascii_digit() {
                format!("Digit{ch}")
            } else {
                other.to_string()
            };
            let vk = if ch.is_ascii_alphanumeric() {
                upper as i32
            } else {
                0
            };
            let text = if has_shortcut_mod {
                None
            } else {
                Some(other.to_string())
            };
            (other.to_string(), code, vk, text)
        }
        other => (other.to_string(), other.to_string(), 0, None),
    };
    cdp.input_dispatch_key_event(
        &KeyEventParams {
            event_type: "keyDown".into(),
            key: Some(key.clone()),
            code: Some(code.clone()),
            text,
            windows_virtual_key_code: Some(vk),
            modifiers,
        },
        sid,
    )
    .await?;
    cdp.input_dispatch_key_event(
        &KeyEventParams {
            event_type: "keyUp".into(),
            key: Some(key),
            code: Some(code),
            text: None,
            windows_virtual_key_code: Some(vk),
            modifiers,
        },
        sid,
    )
    .await?;
    Ok(())
}

#[cfg(test)]
mod live_tests {
    use super::*;

    #[tokio::test]
    #[ignore = "requires local headless Chrome binary and outbound internet access"]
    async fn live_chrome_cdp_opens_x_and_extracts_snapshot() {
        let base = std::path::PathBuf::from("/dev/shm/kira-cdp-live-verify");
        let _ = std::fs::remove_dir_all(&base);
        std::fs::create_dir_all(&base).expect("create live verify dir");
        let vault_dir = base.join("vault");
        let runtime_dir = base.join("runtime");
        let key = crate::profile_vault::VaultMasterKey::from_bytes([0x42u8; 32]);
        let vault = Arc::new(
            ProfileVault::new(
                vault_dir,
                runtime_dir,
                key,
                crate::profile_vault::VaultBackend::EncryptedTarTmpfs,
            )
            .expect("vault"),
        );
        let svc = BrowserService::new(vault, LauncherConfig::default(), None);

        // 1. Open https://example.com first to verify clean cold launch & snapshot compilation.
        let opened_ex = svc
            .handle_rpc(
                "browser.open",
                json!({
                    "spaceId": "live-test",
                    "profileId": "smoke",
                    "url": "https://example.com",
                    "maxElements": 30
                }),
            )
            .await
            .expect("browser.open example.com must succeed without CDP transport closed");
        assert_eq!(opened_ex["status"], "ok");
        assert!(opened_ex["snapshot"]["url"].as_str().unwrap_or("").contains("example.com"));
        println!(
            "[LIVE CDP example.com] title={:?} elements={} text={:?}",
            opened_ex["snapshot"]["title"],
            opened_ex["snapshot"]["elements"].as_array().map(|a| a.len()).unwrap_or(0),
            opened_ex["snapshot"]["visibleTextExcerpt"]
                .as_str()
                .unwrap_or("")
                .chars()
                .take(140)
                .collect::<String>(),
        );

        // 2. Navigate to https://x.com/l1911l1 on the same persistent session and verify live X snapshot + unmatched selector behavior.
        let opened_x = svc
            .handle_rpc(
                "browser.open",
                json!({
                    "spaceId": "live-test",
                    "profileId": "smoke",
                    "url": "https://x.com/l1911l1",
                    "maxElements": 40
                }),
            )
            .await
            .expect("browser.open x.com/l1911l1 must succeed without CDP transport closed");
        assert_eq!(opened_x["status"], "ok");
        println!(
            "[LIVE CDP x.com/l1911l1] url={:?} title={:?} elements={} text={:?}",
            opened_x["snapshot"]["url"],
            opened_x["snapshot"]["title"],
            opened_x["snapshot"]["elements"].as_array().map(|a| a.len()).unwrap_or(0),
            opened_x["snapshot"]["visibleTextExcerpt"]
                .as_str()
                .unwrap_or("")
                .chars()
                .take(180)
                .collect::<String>(),
        );

        // 3. Explicit nonexistent CSS selector MUST report selectorMatched=false and 0 elements.
        let unmatched = svc
            .handle_rpc(
                "browser.snapshot",
                json!({
                    "spaceId": "live-test",
                    "profileId": "smoke",
                    "selector": "#does-not-exist-kira-check-99999",
                    "maxElements": 20
                }),
            )
            .await
            .expect("unmatched selector snapshot");
        assert_eq!(unmatched["snapshot"]["selectorMatched"], json!(false));
        assert_eq!(unmatched["snapshot"]["elements"].as_array().map(|a| a.len()), Some(0));

        // 4. 5 consecutive Take Control -> Frame -> Hand Back cycles on real Chrome without hanging
        //    and with immediate frame delivery on every single open.
        for cycle in 1..=5 {
            let takeover = svc
                .handle_rpc(
                    "browser.takeover.start",
                    json!({ "spaceId": "live-test", "profileId": "smoke" }),
                )
                .await
                .unwrap_or_else(|e| panic!("takeover start cycle {cycle} failed: {e}"));
            assert_eq!(takeover["active"], json!(true), "cycle {cycle}");
            assert_eq!(takeover["mobile"], json!(true), "cycle {cycle}");
            assert_eq!(takeover["viewportWidth"], json!(390), "cycle {cycle}");
            assert_eq!(takeover["viewportHeight"], json!(844), "cycle {cycle}");
            assert!(
                takeover["frameBase64"]
                    .as_str()
                    .map(|s| !s.is_empty())
                    .unwrap_or(false),
                "cycle {cycle} must deliver an immediate initial JPEG frame"
            );
            let _frame = svc
                .handle_rpc(
                    "browser.takeover.frame",
                    json!({ "spaceId": "live-test", "profileId": "smoke" }),
                )
                .await
                .unwrap_or_else(|e| panic!("takeover frame cycle {cycle} failed: {e}"));
            let stopped = svc
                .handle_rpc(
                    "browser.takeover.stop",
                    json!({ "spaceId": "live-test", "profileId": "smoke" }),
                )
                .await
                .unwrap_or_else(|e| panic!("takeover stop cycle {cycle} failed: {e}"));
            assert_eq!(stopped["active"], json!(false), "cycle {cycle}");
        }

        // 5. Real Chrome CDP Storage.setCookies + Storage.getCookies read-back for HttpOnly .x.com/.twitter.com cookies
        //    (synthetic dummy values only; never log or leak values in response).
        let sync_res = svc
            .handle_rpc(
                "browser.sync_session",
                json!({
                    "spaceId": "live-test",
                    "profileId": "smoke",
                    "url": "https://x.com/notifications",
                    "domain": "x.com",
                    "cookies": [
                        {
                            "name": "auth_token",
                            "value": "dummy_test_val_1",
                            "domain": ".x.com",
                            "path": "/",
                            "secure": true,
                            "httpOnly": true,
                            "sameSite": "None",
                            "expires": 1_893_456_000.0
                        },
                        {
                            "name": "ct0",
                            "value": "dummy_test_val_2",
                            "domain": ".x.com",
                            "path": "/",
                            "secure": true,
                            "httpOnly": false,
                            "sameSite": "Lax",
                            "expires": 1_893_456_000.0
                        },
                        {
                            "name": "twid",
                            "value": "dummy_test_val_3",
                            "domain": ".twitter.com",
                            "path": "/",
                            "secure": true,
                            "httpOnly": false,
                            "sameSite": "None",
                            "expires": 1_893_456_000.0
                        }
                    ]
                }),
            )
            .await
            .expect("browser.sync_session on real Chrome");
        let sync_str = sync_res.to_string();
        assert_eq!(sync_res["synced"], json!(true));
        assert_eq!(sync_res["hasAuthCookies"], json!(true));
        assert!(sync_res["verifiedInCdpJar"].as_u64().unwrap_or(0) >= 3, "sync_res={sync_res}");
        assert!(!sync_str.contains("dummy_test_val_"), "sync response must NEVER contain cookie values");
        let names: Vec<&str> = sync_res["cookieNamesApplied"]
            .as_array()
            .unwrap()
            .iter()
            .filter_map(|c| c["name"].as_str())
            .collect();
        assert!(names.contains(&"auth_token"), "missing auth_token in CDP jar: {names:?}");
        assert!(names.contains(&"ct0"), "missing ct0 in CDP jar: {names:?}");
        assert!(names.contains(&"twid"), "missing twid in CDP jar: {names:?}");

        // 6. Clean close & seal — verify archive size stays slim (transient Chrome bloat excluded).
        let _ = svc
            .handle_rpc(
                "browser.close",
                json!({ "spaceId": "live-test", "profileId": "smoke" }),
            )
            .await
            .expect("close session");
        let archive_path = base.join("vault/archives/live-test/smoke.kira-profile.enc");
        let archive_bytes = std::fs::metadata(&archive_path).map(|m| m.len()).unwrap_or(0);
        println!("[LIVE CDP] sealed encrypted profile archive size = {archive_bytes} bytes");
        assert!(archive_bytes > 0 && archive_bytes < 25 * 1024 * 1024, "archive unexpectedly bloated: {archive_bytes} bytes");
        let _ = std::fs::remove_dir_all(&base);
    }

    #[test]
    fn registrable_domain_and_cookie_scope_filter_cross_site_cookies() {
        assert_eq!(registrable_domain("www.x.com"), "x.com");
        assert_eq!(registrable_domain("api.mobile.x.com"), "x.com");
        assert_eq!(registrable_domain("news.bbc.co.uk"), "bbc.co.uk");
        assert!(cookie_domain_matches_root(".x.com", "x.com"));
        assert!(cookie_domain_matches_root("x.com", "x.com"));
        assert!(cookie_domain_matches_root("api.x.com", "x.com"));
        // X <-> Twitter auth cookie cross-domain coverage
        assert!(cookie_domain_matches_root(".twitter.com", "x.com"));
        assert!(cookie_domain_matches_root("twitter.com", "x.com"));
        assert!(cookie_domain_matches_root(".x.com", "twitter.com"));
        assert!(!cookie_domain_matches_root("evilx.com", "x.com"));
        assert!(!cookie_domain_matches_root("google.com", "x.com"));
    }

    #[test]
    fn sanitize_cookies_preserves_httponly_x_twitter_attrs_normalizes_ms_and_never_exposes_values_in_diagnostics() {
        let raw = vec![
            json!({
                "name": "auth_token",
                "value": "SUPER_SECRET_AUTH_TOKEN_VALUE",
                "domain": ".x.com",
                "path": "/",
                "secure": false,
                "httpOnly": true,
                "sameSite": "none",
                "expires": 1_893_456_000_000.0
            }),
            json!({
                "name": "ct0",
                "value": "SUPER_SECRET_CT0",
                "domain": ".x.com",
                "path": "/",
                "secure": true,
                "httpOnly": false,
                "sameSite": "Lax",
                "expires": 1_893_456_000.0
            }),
            json!({
                "name": "twid",
                "value": "SUPER_SECRET_TWID",
                "domain": ".twitter.com",
                "path": "/",
                "secure": true,
                "httpOnly": false,
                "sameSite": "None",
                "expires": 0.0
            }),
            json!({
                "name": "__Host-csrf",
                "value": "SECRET_HOST_COOKIE",
                "domain": "x.com",
                "path": "/sub",
                "secure": false,
                "httpOnly": true
            }),
            json!({
                "name": "unrelated",
                "value": "DROP_ME",
                "domain": ".google.com",
                "path": "/"
            }),
        ];

        let sanitized = sanitize_cookies_for_cdp(&raw, "x.com", "x.com");
        assert_eq!(sanitized.len(), 4, "google.com must be dropped while .x.com and .twitter.com pass");

        let auth = &sanitized[0];
        assert_eq!(auth["name"], json!("auth_token"));
        assert_eq!(auth["domain"], json!(".x.com"));
        assert_eq!(auth["httpOnly"], json!(true));
        assert_eq!(auth["secure"], json!(true), "SameSite=None must force secure=true");
        assert_eq!(auth["sameSite"], json!("None"));
        assert_eq!(auth["expires"], json!(1_893_456_000.0), "ms expires must normalize to Unix seconds");

        let twid = &sanitized[2];
        assert_eq!(twid["domain"], json!(".twitter.com"));
        assert!(twid.get("expires").is_none(), "session cookie (expires=0) must omit expires");

        let host_c = &sanitized[3];
        assert!(host_c.get("domain").is_none(), "__Host- cookie must omit domain");
        assert_eq!(host_c["url"], json!("https://x.com/"));
        assert_eq!(host_c["path"], json!("/"));
        assert_eq!(host_c["secure"], json!(true));

        let diag = extract_safe_cookie_diagnostics(&sanitized, "x.com");
        let diag_str = serde_json::to_string(&diag).unwrap();
        assert_eq!(diag.len(), 4);
        assert!(!diag_str.contains("SUPER_SECRET"), "cookie values must NEVER appear in diagnostics");
        assert!(!diag_str.contains("SECRET_HOST_COOKIE"));
        assert!(diag_str.contains("auth_token"));
        assert!(diag_str.contains("twid"));
    }

    #[test]
    fn focus_and_press_key_route_through_hitl_and_takeover_classifiers() {
        use crate::hitl_guard::TakeoverReason;
        use crate::snapshot::ResolvedElement;

        let rect = Rect {
            x: 10.0,
            y: 20.0,
            width: 100.0,
            height: 36.0,
        };
        let password_el = ResolvedElement {
            ref_id: "e1".into(),
            backend_node_id: 101,
            role: "textbox".into(),
            tag: "input".into(),
            label: "Password".into(),
            input_type: Some("password".into()),
            autocomplete: Some("current-password".into()),
            form_method: Some("POST".into()),
            rect,
            sensitive: true,
            disabled: false,
        };
        assert!(matches!(
            classify_focus_action("https://example.com/login", &password_el),
            Decision::RequireHumanTakeover {
                reason: TakeoverReason::PasswordInput,
                ..
            }
        ));

        let delete_btn = ResolvedElement {
            ref_id: "e2".into(),
            backend_node_id: 102,
            role: "button".into(),
            tag: "button".into(),
            label: "Delete Account".into(),
            input_type: None,
            autocomplete: None,
            form_method: None,
            rect,
            sensitive: false,
            disabled: false,
        };
        assert!(matches!(
            classify_focus_action("https://example.com/settings", &delete_btn),
            Decision::RequireHitl { .. }
        ));

        let post_input = ResolvedElement {
            ref_id: "e3".into(),
            backend_node_id: 103,
            role: "textbox".into(),
            tag: "input".into(),
            label: "Comment".into(),
            input_type: Some("text".into()),
            autocomplete: None,
            form_method: Some("POST".into()),
            rect,
            sensitive: false,
            disabled: false,
        };
        assert!(matches!(
            classify_press_key_action(
                "Enter",
                "https://example.com/post",
                false,
                Some(("https://example.com/post", &post_input)),
            ),
            Decision::RequireHitl { .. }
        ));
        assert!(matches!(
            classify_press_key_action(
                "Space",
                "https://example.com/post",
                false,
                Some(("https://example.com/post", &post_input)),
            ),
            Decision::RequireHitl { .. }
        ));
        // Blind Enter on a sensitive page without ref still escalates to HITL
        assert!(matches!(
            classify_press_key_action("Enter", "https://shop.example.com/checkout", false, None),
            Decision::RequireHitl { .. }
        ));
        // Blind key while password field is focused escalates to takeover
        assert!(matches!(
            classify_press_key_action("Tab", "https://example.com/login", true, None),
            Decision::RequireHumanTakeover {
                reason: TakeoverReason::PasswordInput,
                ..
            }
        ));
        // Non-activating key on benign non-sensitive page without ref is allowed
        assert_eq!(
            classify_press_key_action("Escape", "https://docs.example.com/guide", false, None),
            Decision::Allow
        );
    }

    #[test]
    fn parse_key_spec_maps_cdp_modifiers_and_primary_key() {
        assert_eq!(parse_key_spec("Enter"), (0, "Enter"));
        assert_eq!(parse_key_spec("Control+a"), (2, "a"));
        assert_eq!(parse_key_spec("Ctrl+Shift+Enter"), (2 | 8, "Enter"));
        assert_eq!(parse_key_spec("Alt+Meta+ArrowLeft"), (1 | 4, "ArrowLeft"));
        assert_eq!(parse_key_spec("Command+v"), (4, "v"));
        assert_eq!(parse_key_spec("+"), (0, "+"));
        assert_eq!(parse_key_spec("Control++"), (2, "+"));
    }
}
