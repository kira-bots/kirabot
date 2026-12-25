//! Hybrid VPS Daemon Turn Execution Engine (`turn.start` / `turn.poll` / `turn.cancel` / `turn.bridge_result`).
//!
//! Executes agent turns (LLM streaming, multi-step tool loops, daemon browser/CDP, hosted MCP,
//! workspace shell execution, and phone-local tool bridging) directly on `kira-daemon` so turns
//! survive phone lock, backgrounding, signal loss, or app termination — then emit exactly ONE
//! closed-app `kira-push-v1` notification and persist cursor-based delta sync rows cleanly.

use crate::browser_hook::DaemonBrowserHandler;
use crate::crypto::{now_unix_millis, DaemonVault};
use crate::db::{ChatSyncEventRow, DaemonDb, DaemonTurnRow};
use crate::mcp_supervisor::McpSupervisor;
use crate::scheduler::{DaemonPushEvent, RoutineScheduler};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::{oneshot, watch, Mutex, RwLock};
use tokio::task::JoinHandle;
use tracing::info;

pub const LLM_PROVIDER_GRANT_SCOPE: &str = "llm_provider";
const MAX_DELTAS_PER_TURN: usize = 512;
const PHONE_BRIDGE_TIMEOUT_SECS: u64 = 25;
const MAX_TURN_WALL_CLOCK_MS: i64 = 15 * 60 * 1000;
const HARD_MAX_TURN_STEPS: usize = 120;
const DEFAULT_MAX_TURN_STEPS: usize = 64;
const TERMINAL_TURN_TTL_MS: i64 = 5 * 60 * 1000;
const MAX_CACHED_TURNS: usize = 256;
const MAX_SSE_LINE_BUFFER_BYTES: usize = 4 * 1024 * 1024;
const MAX_ANTHROPIC_RESPONSE_BYTES: usize = 8 * 1024 * 1024;
const MAX_ERROR_BODY_BYTES: usize = 64 * 1024;
const MAX_EXEC_STDOUT_BYTES: u64 = 64 * 1024;
const MAX_EXEC_STDERR_BYTES: u64 = 32 * 1024;
const DAEMON_EXEC_ENV_ALLOWLIST: &[&str] = &[
    "PATH", "HOME", "LANG", "LC_ALL", "TERM", "TMPDIR", "USER", "TZ",
];

async fn read_response_text_bounded(
    mut resp: reqwest::Response,
    max_bytes: usize,
    truncate_on_limit: bool,
) -> Result<String, String> {
    let mut buf = Vec::new();
    while let Some(chunk) = resp
        .chunk()
        .await
        .map_err(|e| format!("response stream read failed: {e}"))?
    {
        let remaining = max_bytes.saturating_sub(buf.len());
        if chunk.len() > remaining {
            if truncate_on_limit {
                buf.extend_from_slice(&chunk[..remaining]);
                break;
            } else {
                return Err(format!("response exceeded {max_bytes} byte limit"));
            }
        }
        buf.extend_from_slice(&chunk);
    }
    Ok(String::from_utf8_lossy(&buf).into_owned())
}

/// Bounded byte-level SSE line splitter that decodes UTF-8 only on complete `\n`-delimited lines,
/// preventing multi-byte UTF-8 characters (Arabic/CJK/emoji) split across HTTP chunk boundaries
/// from being corrupted into U+FFFD replacement characters.
struct SseLineBuffer {
    buf: Vec<u8>,
    max_bytes: usize,
}

impl SseLineBuffer {
    fn new(max_bytes: usize) -> Self {
        Self {
            buf: Vec::with_capacity(4096),
            max_bytes,
        }
    }

    fn push_chunk(&mut self, chunk: &[u8]) -> Result<Vec<String>, String> {
        if self.buf.len().saturating_add(chunk.len()) > self.max_bytes {
            return Err(format!(
                "SSE line buffer exceeded {} byte limit",
                self.max_bytes
            ));
        }
        self.buf.extend_from_slice(chunk);
        let mut lines = Vec::new();
        let mut start = 0usize;
        while let Some(rel_nl) = self.buf[start..].iter().position(|&b| b == b'\n') {
            let nl = start + rel_nl;
            let line = String::from_utf8_lossy(&self.buf[start..nl])
                .trim()
                .to_string();
            lines.push(line);
            start = nl + 1;
        }
        if start > 0 {
            self.buf.drain(..start);
        }
        Ok(lines)
    }

    fn flush_remaining(&mut self) -> Option<String> {
        if self.buf.is_empty() {
            return None;
        }
        let line = String::from_utf8_lossy(&self.buf).trim().to_string();
        self.buf.clear();
        if line.is_empty() {
            None
        } else {
            Some(line)
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TurnStartRequest {
    pub turn_id: String,
    pub space_id: String,
    pub chat_id: String,
    #[serde(default)]
    pub trigger_msg_id: Option<String>,
    pub assistant_msg_id: String,
    #[serde(default)]
    pub chat_title: Option<String>,
    /// `"gemini"` | `"openai_chat_compat"` | `"openai_responses"` | `"anthropic_messages"`
    pub dialect: String,
    pub base_url: String,
    pub model_id: String,
    #[serde(default)]
    pub provider_label: Option<String>,
    /// Lookup key (`providerOrServer`) in `DaemonVault` under scope `llm_provider`.
    pub provider_key: String,
    #[serde(default)]
    pub system_prompt: String,
    #[serde(default)]
    pub messages: Vec<TurnInputMessage>,
    #[serde(default)]
    pub tools: Vec<TurnToolSpec>,
    #[serde(default = "default_max_steps")]
    pub max_steps: usize,
    #[serde(default)]
    pub thinking_effort: Option<String>,
    #[serde(default)]
    pub ephemeral: bool,
    /// `"every_turn"` | `"longer_than_n"` | `"approvals_errors_only"`
    #[serde(default = "default_notify_policy")]
    pub notify_policy: String,
    #[serde(default = "default_notify_threshold_secs")]
    pub notify_threshold_secs: i64,
    #[serde(default = "default_true")]
    pub phone_connected: bool,
}

fn default_max_steps() -> usize {
    DEFAULT_MAX_TURN_STEPS
}
fn default_notify_policy() -> String {
    "every_turn".to_string()
}
fn default_notify_threshold_secs() -> i64 {
    15
}
fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TurnInputMessage {
    pub role: String, // "user" | "assistant"
    pub text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TurnToolSpec {
    pub name: String,
    pub description: String,
    #[serde(default)]
    pub input_schema: Value,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TurnDeltaItem {
    pub seq: u64,
    /// `"text"` | `"thinking"` | `"tool_start"` | `"tool_end"` | `"phone_tool_request"` | `"completed"` | `"failed"`
    pub kind: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub text: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tool_name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub call_id: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub args_json: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub ok: Option<bool>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub summary: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub duration_ms: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub browser_url: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub browser_title: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub browser_closed: Option<bool>,
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct TurnUsageDto {
    pub input_tokens: u64,
    pub output_tokens: u64,
    pub cached_tokens: u64,
    #[serde(default)]
    pub reasoning_tokens: u64,
}

#[derive(Debug, Clone)]
pub struct PhoneBridgeResult {
    pub result_json: String,
    pub is_error: bool,
}

struct ActivePollerGuard(Arc<AtomicUsize>);

impl ActivePollerGuard {
    fn enter(counter: Arc<AtomicUsize>) -> Self {
        counter.fetch_add(1, Ordering::AcqRel);
        Self(counter)
    }
}

impl Drop for ActivePollerGuard {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::AcqRel);
    }
}

struct LiveTurnState {
    status: String,
    model_id: String,
    reply_text: String,
    thinking_text: String,
    error_text: Option<String>,
    paused_reason: Option<String>,
    can_continue: bool,
    usage: TurnUsageDto,
    steps: u32,
    started_at: i64,
    finished_at: Option<i64>,
    last_phone_poll_at: i64,
    active_pollers: Arc<AtomicUsize>,
    next_delta_seq: u64,
    deltas: Vec<TurnDeltaItem>,
    tool_events: Vec<Value>,
    pending_bridge: HashMap<String, oneshot::Sender<PhoneBridgeResult>>,
    seq_tx: watch::Sender<u64>,
    handle: Option<JoinHandle<()>>,
}

impl LiveTurnState {
    fn push_delta(&mut self, mut item: TurnDeltaItem) {
        self.next_delta_seq += 1;
        item.seq = self.next_delta_seq;
        self.deltas.push(item);
        if self.deltas.len() > MAX_DELTAS_PER_TURN {
            let excess = self.deltas.len() - MAX_DELTAS_PER_TURN;
            self.deltas.drain(0..excess);
        }
        let _ = self.seq_tx.send(self.next_delta_seq);
    }
}

pub struct TurnRunner {
    db: DaemonDb,
    vault: Arc<DaemonVault>,
    mcp: Arc<McpSupervisor>,
    scheduler: Arc<RoutineScheduler>,
    browser: Arc<dyn DaemonBrowserHandler>,
    http: reqwest::Client,
    turns: Arc<RwLock<HashMap<String, Arc<Mutex<LiveTurnState>>>>>,
}

impl TurnRunner {
    pub fn new(
        db: DaemonDb,
        vault: Arc<DaemonVault>,
        mcp: Arc<McpSupervisor>,
        scheduler: Arc<RoutineScheduler>,
        browser: Arc<dyn DaemonBrowserHandler>,
    ) -> Arc<Self> {
        let http = reqwest::Client::builder()
            .timeout(Duration::from_secs(180))
            .connect_timeout(Duration::from_secs(15))
            .redirect(reqwest::redirect::Policy::none())
            .user_agent("kira-daemon-turn-runner/0.2")
            .build()
            .unwrap_or_else(|_| reqwest::Client::new());
        Arc::new(Self {
            db,
            vault,
            mcp,
            scheduler,
            browser,
            http,
            turns: Arc::new(RwLock::new(HashMap::new())),
        })
    }

    /// Marks any orphaned `status = 'running'` rows left over from a prior crash/restart as `'failed'`.
    pub async fn fail_orphaned_running_turns(&self) -> Result<usize, crate::db::DbError> {
        self.db.fail_orphaned_running_turns().await
    }

    /// Evicts terminal turns past TTL (or oldest terminal turns above `MAX_CACHED_TURNS`);
    /// evicted completed turns remain readable via SQLite fallback in `poll_turn`.
    async fn evict_stale_turns(&self, now_ms: i64) {
        let snapshot: Vec<(String, Arc<Mutex<LiveTurnState>>)> = {
            let map = self.turns.read().await;
            map.iter().map(|(k, v)| (k.clone(), Arc::clone(v))).collect()
        };
        let mut to_remove = Vec::new();
        let mut terminal_ages: Vec<(String, i64)> = Vec::new();
        for (id, arc) in snapshot {
            let st = arc.lock().await;
            if st.status != "running" {
                let fin = st.finished_at.unwrap_or(st.started_at);
                if now_ms.saturating_sub(fin) >= TERMINAL_TURN_TTL_MS {
                    to_remove.push(id);
                } else {
                    terminal_ages.push((id, fin));
                }
            }
        }
        let mut map = self.turns.write().await;
        for id in to_remove {
            map.remove(&id);
        }
        if map.len() > MAX_CACHED_TURNS {
            terminal_ages.sort_by_key(|(_, fin)| *fin);
            let excess = map.len() - MAX_CACHED_TURNS;
            for (id, _) in terminal_ages.into_iter().take(excess) {
                map.remove(&id);
            }
        }
    }

    pub async fn start_turn(
        self: &Arc<Self>,
        req: TurnStartRequest,
    ) -> Result<Value, (axum::http::StatusCode, &'static str, String)> {
        if req.turn_id.trim().is_empty() || req.chat_id.trim().is_empty() || req.model_id.trim().is_empty() {
            return Err((
                axum::http::StatusCode::BAD_REQUEST,
                "invalid_request",
                "turnId, chatId, and modelId are required".into(),
            ));
        }

        let now = now_unix_millis();
        self.evict_stale_turns(now).await;

        // Validate base_url (HTTPS + SSRF check unless explicitly localhost/Ollama or test harness)
        // and retain the DNS-pinned `(host, SocketAddr)` for a per-turn pinned HTTP client.
        let allow_localhost = req.provider_key.trim().is_empty()
            || req.provider_key.trim().eq_ignore_ascii_case("local_none")
            || cfg!(test);
        let url_to_check = if req.dialect.trim().eq_ignore_ascii_case("gemini") {
            normalize_gemini_base_url(&req.base_url)
        } else {
            req.base_url.clone()
        };
        let (_parsed_base, pinned_host) =
            crate::scheduler::resolve_and_validate_llm_base_url(&url_to_check, allow_localhost)
                .await
                .map_err(|msg| (axum::http::StatusCode::BAD_REQUEST, "invalid_base_url", msg))?;
        let turn_http = if let Some((host, addr)) = pinned_host {
            reqwest::Client::builder()
                .timeout(Duration::from_secs(180))
                .connect_timeout(Duration::from_secs(15))
                .redirect(reqwest::redirect::Policy::none())
                .user_agent("kira-daemon-turn-runner/0.2")
                .resolve(&host, addr)
                .build()
                .map_err(|e| {
                    (
                        axum::http::StatusCode::INTERNAL_SERVER_ERROR,
                        "http_client_error",
                        format!("failed to build pinned LLM HTTP client: {e}"),
                    )
                })?
        } else {
            self.http.clone()
        };

        // Resolve encrypted LLM API key from DaemonVault (local-none allowed for Ollama/local endpoints).
        let api_key = self.resolve_provider_api_key(&req.provider_key).await?;

        let turn_id = req.turn_id.clone();

        let (seq_tx, _seq_rx) = watch::channel(0u64);
        let state_arc = Arc::new(Mutex::new(LiveTurnState {
            status: "running".to_string(),
            model_id: req.model_id.clone(),
            reply_text: String::new(),
            thinking_text: String::new(),
            error_text: None,
            paused_reason: None,
            can_continue: false,
            usage: TurnUsageDto::default(),
            steps: 1,
            started_at: now,
            finished_at: None,
            last_phone_poll_at: if req.phone_connected { now } else { 0 },
            active_pollers: Arc::new(AtomicUsize::new(0)),
            next_delta_seq: 0,
            deltas: Vec::new(),
            tool_events: Vec::new(),
            pending_bridge: HashMap::new(),
            seq_tx,
            handle: None,
        }));

        // Atomically reject duplicate running turn_id AND hold the brand-new turn's lock until its
        // JoinHandle is installed so concurrent `cancel_turn` can never observe `handle: None`.
        let mut new_state_guard = state_arc.lock().await;
        {
            let mut map = self.turns.write().await;
            if let Some(existing) = map.get(&turn_id) {
                if existing.lock().await.status == "running" {
                    return Err((
                        axum::http::StatusCode::CONFLICT,
                        "turn_already_running",
                        format!("turnId '{}' is already running", req.turn_id),
                    ));
                }
            }
            map.insert(turn_id.clone(), Arc::clone(&state_arc));
        }

        // Persist initial turn row + user trigger message if non-ephemeral.
        let initial_row = DaemonTurnRow {
            turn_id: turn_id.clone(),
            space_id: req.space_id.clone(),
            chat_id: req.chat_id.clone(),
            trigger_msg_id: req.trigger_msg_id.clone(),
            assistant_msg_id: req.assistant_msg_id.clone(),
            status: "running".to_string(),
            model_id: req.model_id.clone(),
            dialect: req.dialect.clone(),
            started_at: now,
            finished_at: None,
            reply_text: String::new(),
            thinking_text: String::new(),
            tool_events_json: "[]".to_string(),
            error_text: None,
            ephemeral: req.ephemeral,
            notify_policy: req.notify_policy.clone(),
            notify_threshold_secs: req.notify_threshold_secs,
            usage_json: "{}".to_string(),
            steps: 1,
            paused_reason: None,
            can_continue: false,
        };
        let _ = self.db.upsert_daemon_turn(initial_row).await;

        let runner = Arc::clone(self);
        let state_for_task = Arc::clone(&state_arc);
        let req_for_task = req.clone();
        let handle = tokio::spawn(async move {
            runner
                .execute_turn_task(req_for_task, api_key, turn_http, state_for_task)
                .await;
        });

        new_state_guard.handle = Some(handle);
        drop(new_state_guard);
        info!(
            turn_id = %turn_id,
            chat_id = %req.chat_id,
            model = %req.model_id,
            dialect = %req.dialect,
            ephemeral = req.ephemeral,
            "started VPS daemon turn execution"
        );
        Ok(json!({
            "turnId": turn_id,
            "status": "running",
            "startedAt": now,
        }))
    }

    pub async fn poll_turn(
        &self,
        turn_id: &str,
        after_delta_seq: u64,
        wait_ms: u64,
    ) -> Result<Value, (axum::http::StatusCode, &'static str, String)> {
        let maybe_live = self.turns.read().await.get(turn_id).cloned();
        if let Some(live_arc) = maybe_live {
            let active_pollers = {
                let st = live_arc.lock().await;
                Arc::clone(&st.active_pollers)
            };
            let _poller_guard = ActivePollerGuard::enter(active_pollers);
            let clamped_wait = wait_ms.min(15_000);
            if clamped_wait > 0 {
                let maybe_rx = {
                    let mut st = live_arc.lock().await;
                    st.last_phone_poll_at = now_unix_millis();
                    if st.status == "running" && st.next_delta_seq <= after_delta_seq {
                        Some(st.seq_tx.subscribe())
                    } else {
                        None
                    }
                };
                if let Some(mut rx) = maybe_rx {
                    let _ = tokio::time::timeout(
                        Duration::from_millis(clamped_wait),
                        rx.wait_for(|&seq| seq > after_delta_seq),
                    )
                    .await;
                }
                // Coalesce subsequent pure text/thinking deltas up to 420ms so continuous streaming stays
                // comfortably below the Cloudflare Relay 120 req/min limit (while client revealJob smooths
                // character reveal at 32ms), waking immediately in 0ms if any tool, phone bridge, or
                // terminal completion delta arrives during the window.
                let coalesce_rx = {
                    let st = live_arc.lock().await;
                    let pure_text = st.status == "running"
                        && after_delta_seq > 0
                        && st.next_delta_seq > after_delta_seq
                        && st.deltas.iter().filter(|d| d.seq > after_delta_seq).all(|d| {
                            d.kind == "text" || d.kind == "thinking"
                        });
                    if pure_text {
                        Some(st.seq_tx.subscribe())
                    } else {
                        None
                    }
                };
                if let Some(mut rx) = coalesce_rx {
                    let deadline = tokio::time::Instant::now() + Duration::from_millis(420);
                    loop {
                        let now_inst = tokio::time::Instant::now();
                        if now_inst >= deadline {
                            break;
                        }
                        let rem = deadline - now_inst;
                        if tokio::time::timeout(rem, rx.changed()).await.is_err() {
                            break;
                        }
                        let urgent = {
                            let st = live_arc.lock().await;
                            st.status != "running"
                                || st.deltas.iter().filter(|d| d.seq > after_delta_seq).any(|d| {
                                    d.kind != "text" && d.kind != "thinking"
                                })
                        };
                        if urgent {
                            break;
                        }
                    }
                }
            }

            let mut st = live_arc.lock().await;
            st.last_phone_poll_at = now_unix_millis();
            let deltas: Vec<TurnDeltaItem> = st
                .deltas
                .iter()
                .filter(|d| d.seq > after_delta_seq)
                .cloned()
                .collect();
            let finished = st.status != "running";
            let elapsed_ms = (st.finished_at.unwrap_or_else(now_unix_millis) - st.started_at).max(0);
            return Ok(json!({
                "turnId": turn_id,
                "status": st.status,
                "finished": finished,
                "modelId": st.model_id,
                "steps": st.steps,
                "lastDeltaSeq": st.next_delta_seq,
                "deltas": deltas,
                "replyText": st.reply_text,
                "thinkingText": st.thinking_text,
                "usage": st.usage,
                "error": st.error_text,
                "pausedReason": st.paused_reason,
                "canContinue": st.can_continue,
                "elapsedMs": elapsed_ms,
                "toolEvents": st.tool_events,
            }));
        }

        // Fall back to SQLite for turns completed before a daemon restart or evicted from memory.
        match self.db.get_daemon_turn(turn_id.to_string()).await {
            Ok(Some(row)) => {
                let elapsed_ms = (row.finished_at.unwrap_or_else(now_unix_millis) - row.started_at).max(0);
                let tool_events: Value =
                    serde_json::from_str(&row.tool_events_json).unwrap_or_else(|_| json!([]));
                let usage: TurnUsageDto =
                    serde_json::from_str(&row.usage_json).unwrap_or_default();
                Ok(json!({
                    "turnId": row.turn_id,
                    "status": row.status,
                    "finished": row.status != "running",
                    "modelId": row.model_id,
                    "steps": row.steps.max(1),
                    "lastDeltaSeq": 0,
                    "deltas": [],
                    "replyText": row.reply_text,
                    "thinkingText": row.thinking_text,
                    "usage": usage,
                    "error": row.error_text,
                    "pausedReason": row.paused_reason,
                    "canContinue": row.can_continue,
                    "elapsedMs": elapsed_ms,
                    "toolEvents": tool_events,
                }))
            }
            Ok(None) => Err((
                axum::http::StatusCode::NOT_FOUND,
                "not_found",
                format!("unknown turnId '{turn_id}'"),
            )),
            Err(e) => Err((
                axum::http::StatusCode::INTERNAL_SERVER_ERROR,
                "db_error",
                e.to_string(),
            )),
        }
    }

    pub async fn cancel_turn(&self, turn_id: &str) -> Result<Value, (axum::http::StatusCode, &'static str, String)> {
        let maybe_live = self.turns.read().await.get(turn_id).cloned();
        if let Some(live_arc) = maybe_live {
            let persist_snapshot = {
                let mut st = live_arc.lock().await;
                if let Some(handle) = st.handle.take() {
                    handle.abort();
                }
                if st.status == "running" {
                    let cancelled_at = now_unix_millis();
                    st.status = "cancelled".to_string();
                    st.finished_at = Some(cancelled_at);
                    st.pending_bridge.clear();
                    st.push_delta(TurnDeltaItem {
                        seq: 0,
                        kind: "failed".to_string(),
                        text: Some("cancelled".to_string()),
                        tool_name: None,
                        call_id: None,
                        args_json: None,
                        ok: Some(false),
                        summary: None,
                        duration_ms: None,
                        browser_url: None,
                        browser_title: None,
                        browser_closed: None,
                    });
                    Some((
                        cancelled_at,
                        st.reply_text.clone(),
                        st.thinking_text.clone(),
                        serde_json::to_string(&st.tool_events).unwrap_or_else(|_| "[]".to_string()),
                        serde_json::to_string(&st.usage).unwrap_or_else(|_| "{}".to_string()),
                        st.steps.max(1) as i64,
                    ))
                } else {
                    None
                }
            };
            if let Some((cancelled_at, reply_text, thinking_text, tool_events_json, usage_json, steps)) = persist_snapshot {
                if let Ok(Some(mut row)) = self.db.get_daemon_turn(turn_id.to_string()).await {
                    row.status = "cancelled".to_string();
                    row.finished_at = Some(cancelled_at);
                    row.reply_text = reply_text;
                    row.thinking_text = thinking_text;
                    row.tool_events_json = tool_events_json;
                    row.usage_json = usage_json;
                    row.steps = steps;
                    row.error_text = Some("cancelled".to_string());
                    let _ = self.db.upsert_daemon_turn(row).await;
                }
            }
            return Ok(json!({ "turnId": turn_id, "cancelled": true }));
        }
        Ok(json!({ "turnId": turn_id, "cancelled": false }))
    }

    pub async fn submit_bridge_result(
        &self,
        turn_id: &str,
        call_id: &str,
        result_json: String,
        is_error: bool,
    ) -> Result<Value, (axum::http::StatusCode, &'static str, String)> {
        let maybe_live = self.turns.read().await.get(turn_id).cloned();
        let Some(live_arc) = maybe_live else {
            return Err((
                axum::http::StatusCode::NOT_FOUND,
                "not_found",
                format!("no active turn '{turn_id}'"),
            ));
        };
        let tx = live_arc.lock().await.pending_bridge.remove(call_id);
        let delivered = if let Some(sender) = tx {
            sender
                .send(PhoneBridgeResult {
                    result_json,
                    is_error,
                })
                .is_ok()
        } else {
            false
        };
        Ok(json!({ "delivered": delivered }))
    }

    async fn resolve_provider_api_key(
        &self,
        provider_key: &str,
    ) -> Result<String, (axum::http::StatusCode, &'static str, String)> {
        let clean = provider_key.trim();
        if clean.is_empty() || clean.eq_ignore_ascii_case("local_none") {
            return Ok(String::new());
        }
        let now = now_unix_millis();
        let grant = self
            .db
            .find_active_vault_grant(LLM_PROVIDER_GRANT_SCOPE.to_string(), clean.to_string(), now)
            .await
            .map_err(|e| (axum::http::StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
        let Some(row) = grant else {
            return Err((
                axum::http::StatusCode::PRECONDITION_REQUIRED,
                "provider_auth_missing",
                format!("No provisioned API key for '{clean}' in daemon vault; provision via turn.provision_auth first."),
            ));
        };
        let plain = self
            .vault
            .open_grant(&row.grant_id, &row.scope, &row.sealed())
            .map_err(|e| (axum::http::StatusCode::LOCKED, "vault_error", e.to_string()))?;
        String::from_utf8(plain.to_vec()).map_err(|_| {
            (
                axum::http::StatusCode::INTERNAL_SERVER_ERROR,
                "vault_error",
                "provisioned provider key is not valid UTF-8".into(),
            )
        })
    }

    async fn execute_turn_task(
        self: Arc<Self>,
        req: TurnStartRequest,
        api_key: String,
        turn_http: reqwest::Client,
        live: Arc<Mutex<LiveTurnState>>,
    ) {
        if live.lock().await.status == "cancelled" {
            return;
        }
        let max_steps = req.max_steps.clamp(1, HARD_MAX_TURN_STEPS);
        let turn_started_ms = now_unix_millis();
        let mut history: Vec<Value> = req
            .messages
            .iter()
            .map(|m| json!({ "role": m.role, "text": m.text }))
            .collect();

        let mut final_reply = String::new();
        let mut final_thinking = String::new();
        let mut final_error: Option<String> = None;
        let mut paused_reason: Option<String> = None;
        let mut completed_normally = false;

        // Progress-aware loop guard: supports long autonomous runs (50-100+ steps) while making forward
        // progress, intervening only when the exact same (tool, args) fails repeatedly or repeats unchanged.
        let mut consecutive_error_counts: HashMap<String, usize> = HashMap::new();
        let mut last_identical_sig: Option<(String, usize)> = None;
        let mut loop_steered = false;
        let mut executed_tool_names: Vec<String> = Vec::new();

        for step in 0..max_steps {
            if step > 0 && now_unix_millis().saturating_sub(turn_started_ms) >= MAX_TURN_WALL_CLOCK_MS {
                paused_reason = Some("wall_clock_limit".to_string());
                break;
            }
            let step_res = self
                .call_llm_step(&turn_http, &req, &api_key, &history, &live, false)
                .await;

            match step_res {
                Err(err_msg) => {
                    final_error = Some(err_msg);
                    break;
                }
                Ok(out) => {
                    if !out.thinking.is_empty() {
                        if !final_thinking.is_empty() {
                            final_thinking.push('\n');
                        }
                        final_thinking.push_str(&out.thinking);
                    }
                    {
                        let mut st = live.lock().await;
                        st.steps = (step + 1) as u32;
                        st.usage.input_tokens += out.usage.input_tokens;
                        st.usage.output_tokens += out.usage.output_tokens;
                        st.usage.cached_tokens += out.usage.cached_tokens;
                        st.usage.reasoning_tokens += out.usage.reasoning_tokens;
                    }

                    if out.tool_calls.is_empty() {
                        final_reply = out.text;
                        completed_normally = true;
                        break;
                    }

                    let mut tool_results_for_step = Vec::new();
                    let mut step_loop_signatures = Vec::new();
                    let mut hit_repeated_error = false;
                    for tc in out.tool_calls {
                        let tool_started = now_unix_millis();
                        executed_tool_names.push(tc.name.clone());
                        {
                            let mut st = live.lock().await;
                            st.push_delta(TurnDeltaItem {
                                seq: 0,
                                kind: "tool_start".to_string(),
                                text: None,
                                tool_name: Some(tc.name.clone()),
                                call_id: Some(tc.call_id.clone()),
                                args_json: Some(tc.args.to_string()),
                                ok: None,
                                summary: None,
                                duration_ms: None,
                                browser_url: None,
                                browser_title: None,
                                browser_closed: None,
                            });
                        }

                        let (res_json, is_err, browser_meta) = self
                            .execute_tool(&req, &tc.call_id, &tc.name, &tc.args, &live)
                            .await;
                        let duration_ms = (now_unix_millis() - tool_started).max(0) as u64;
                        let summary_preview: String = res_json.chars().take(240).collect();

                        let call_sig = format!("{}:{}", tc.name, tc.args);
                        if is_err {
                            let count = consecutive_error_counts.entry(call_sig.clone()).or_insert(0);
                            *count += 1;
                            if *count >= 3 {
                                hit_repeated_error = true;
                            }
                        } else {
                            consecutive_error_counts.remove(&call_sig);
                        }
                        step_loop_signatures.push(format!("{call_sig}=>{is_err}:{}", res_json.len()));

                        {
                            let mut st = live.lock().await;
                            st.tool_events.push(json!({
                                "step": step + 1,
                                "tool": tc.name,
                                "callId": tc.call_id,
                                "ok": !is_err,
                                "durationMs": duration_ms,
                                "argsPreview": tc.args.to_string().chars().take(120).collect::<String>(),
                                "summary": summary_preview,
                            }));
                            st.push_delta(TurnDeltaItem {
                                seq: 0,
                                kind: "tool_end".to_string(),
                                text: None,
                                tool_name: Some(tc.name.clone()),
                                call_id: Some(tc.call_id.clone()),
                                args_json: None,
                                ok: Some(!is_err),
                                summary: Some(summary_preview),
                                duration_ms: Some(duration_ms),
                                browser_url: browser_meta.as_ref().and_then(|m| m.url.clone()),
                                browser_title: browser_meta.as_ref().and_then(|m| m.title.clone()),
                                browser_closed: browser_meta.as_ref().and_then(|m| m.closed),
                            });
                        }

                        tool_results_for_step.push((tc, res_json, is_err));
                    }

                    if !out.text.trim().is_empty() {
                        history.push(json!({ "role": "assistant", "text": out.text }));
                    }
                    let mut tool_summary_block = String::new();
                    for (tc, res_json, is_err) in tool_results_for_step {
                        let status_tag = if is_err { "ERROR" } else { "OK" };
                        let clipped: String = res_json.chars().take(12_000).collect();
                        tool_summary_block.push_str(&format!(
                            "[Tool Result: {} ({})]\n{}\n\n",
                            tc.name, status_tag, clipped
                        ));
                    }

                    let joined_sig = step_loop_signatures.join("|");
                    let identical_streak = match &mut last_identical_sig {
                        Some((prev, streak)) if *prev == joined_sig => {
                            *streak += 1;
                            *streak
                        }
                        _ => {
                            last_identical_sig = Some((joined_sig, 1));
                            1
                        }
                    };

                    if hit_repeated_error || identical_streak >= 4 {
                        if !loop_steered {
                            loop_steered = true;
                            tool_summary_block.push_str(
                                "\n[System Notice: You repeated the same failing or unchanged tool call several times. Switch strategy, inspect what is blocking progress, or summarize your findings directly for the user.]\n",
                            );
                        } else if identical_streak >= 6 || consecutive_error_counts.values().any(|&c| c >= 5) {
                            history.push(json!({ "role": "user", "text": tool_summary_block.trim() }));
                            paused_reason = Some("loop_guard".to_string());
                            break;
                        }
                    }

                    history.push(json!({ "role": "user", "text": tool_summary_block.trim() }));
                }
            }
        }

        // Never silently finish with a blank reply when step ceiling, wall-clock limit, or loop guard pauses the turn.
        if final_error.is_none() && !completed_normally {
            let reason = paused_reason
                .clone()
                .unwrap_or_else(|| "step_limit_reached".to_string());
            paused_reason = Some(reason.clone());
            let reason_human = match reason.as_str() {
                "wall_clock_limit" => "reached the 15-minute run safety timer",
                "loop_guard" => "paused because the same tool call kept failing or returning identical results without progress",
                _ => "reached the step budget for this turn",
            };
            let wrapup_cue = format!(
                "## Turn Paused ({reason})\nYou {reason_human} after executing {} tool calls across this turn. Do NOT call any tools. Clearly summarize: (1) what you already completed, (2) what remains, and (3) let the user know they can tap Continue to resume from here.",
                executed_tool_names.len()
            );
            history.push(json!({ "role": "user", "text": wrapup_cue }));
            match self
                .call_llm_step(&turn_http, &req, &api_key, &history, &live, true)
                .await
            {
                Ok(wrap) => {
                    if !wrap.thinking.is_empty() {
                        if !final_thinking.is_empty() {
                            final_thinking.push('\n');
                        }
                        final_thinking.push_str(&wrap.thinking);
                    }
                    {
                        let mut st = live.lock().await;
                        st.usage.input_tokens += wrap.usage.input_tokens;
                        st.usage.output_tokens += wrap.usage.output_tokens;
                        st.usage.cached_tokens += wrap.usage.cached_tokens;
                        st.usage.reasoning_tokens += wrap.usage.reasoning_tokens;
                    }
                    if !wrap.text.trim().is_empty() {
                        final_reply = wrap.text;
                    }
                }
                Err(err) => {
                    tracing::warn!(turn_id = %req.turn_id, error = %err, "final tool-less wrap-up synthesis failed; using deterministic summary");
                }
            }
            if final_reply.trim().is_empty() {
                let mut unique_tools = Vec::new();
                for name in &executed_tool_names {
                    if !unique_tools.contains(name) {
                        unique_tools.push(name.clone());
                    }
                    if unique_tools.len() >= 6 {
                        break;
                    }
                }
                let tools_note = if unique_tools.is_empty() {
                    String::new()
                } else {
                    format!(" ({})", unique_tools.join(", "))
                };
                final_reply = format!(
                    "Paused after {} tool calls{tools_note} because this run {reason_human}. Tap **Continue** to pick up right where I left off.",
                    executed_tool_names.len()
                );
            }
        }

        let finished_at = now_unix_millis();
        let failed = final_error.is_some();
        let can_continue = !failed && paused_reason.is_some();
        let status = if failed { "failed" } else { "completed" }.to_string();

        let (started_at, last_phone_poll_at, active_pollers_count, tool_events_json, usage_json, final_steps) = {
            let mut st = live.lock().await;
            if st.status == "cancelled" {
                return;
            }
            if st.usage.input_tokens == 0
                && st.usage.output_tokens == 0
                && (!final_reply.is_empty() || !final_thinking.is_empty())
            {
                let input_chars: usize = req.system_prompt.len()
                    + history
                        .iter()
                        .map(|m| m["text"].as_str().map(str::len).unwrap_or(0))
                        .sum::<usize>();
                st.usage.input_tokens = ((input_chars / 4) as u64).max(16);
                st.usage.output_tokens = (((final_reply.len() + final_thinking.len()) / 4) as u64).max(1);
            }
            (
                st.started_at,
                st.last_phone_poll_at,
                st.active_pollers.load(Ordering::Acquire),
                serde_json::to_string(&st.tool_events).unwrap_or_else(|_| "[]".to_string()),
                serde_json::to_string(&st.usage).unwrap_or_else(|_| "{}".to_string()),
                st.steps.max(1) as i64,
            )
        };

        let elapsed_secs = ((finished_at - started_at).max(0)) / 1000;

        // Persist finished turn row and chat sync delta row BEFORE marking live state terminal so
        // any caller observing `finished: true` immediately sees the durable SQLite sync event.
        let _ = self
            .db
            .upsert_daemon_turn(DaemonTurnRow {
                turn_id: req.turn_id.clone(),
                space_id: req.space_id.clone(),
                chat_id: req.chat_id.clone(),
                trigger_msg_id: req.trigger_msg_id.clone(),
                assistant_msg_id: req.assistant_msg_id.clone(),
                status: status.clone(),
                model_id: req.model_id.clone(),
                dialect: req.dialect.clone(),
                started_at,
                finished_at: Some(finished_at),
                reply_text: final_reply.clone(),
                thinking_text: final_thinking.clone(),
                tool_events_json: tool_events_json.clone(),
                error_text: final_error.clone(),
                ephemeral: req.ephemeral,
                notify_policy: req.notify_policy.clone(),
                notify_threshold_secs: req.notify_threshold_secs,
                usage_json: usage_json.clone(),
                steps: final_steps,
                paused_reason: paused_reason.clone(),
                can_continue,
            })
            .await;

        if !failed && !final_reply.trim().is_empty() {
            let _ = self
                .db
                .upsert_chat_sync_event(ChatSyncEventRow {
                    cursor: 0,
                    space_id: req.space_id.clone(),
                    chat_id: req.chat_id.clone(),
                    message_id: req.assistant_msg_id.clone(),
                    client_msg_id: Some(format!("daemon-turn:{}", req.turn_id)),
                    role: "assistant".to_string(),
                    text: final_reply.clone(),
                    state: "complete".to_string(),
                    parent_id: req.trigger_msg_id.clone(),
                    model_id: Some(req.model_id.clone()),
                    provider_label: req.provider_label.clone(),
                    turn_id: Some(req.turn_id.clone()),
                    created_at: finished_at,
                    updated_at: finished_at,
                    usage_json: Some(usage_json),
                    steps: Some(final_steps),
                    tool_events_json: Some(tool_events_json),
                    paused_reason: paused_reason.clone(),
                    can_continue,
                })
                .await;
        }

        {
            let mut st = live.lock().await;
            if st.status == "cancelled" {
                return;
            }
            st.status = status.clone();
            st.finished_at = Some(finished_at);
            st.reply_text = final_reply.clone();
            st.thinking_text = final_thinking.clone();
            st.error_text = final_error.clone();
            st.paused_reason = paused_reason.clone();
            st.can_continue = can_continue;
            st.pending_bridge.clear();
            st.push_delta(TurnDeltaItem {
                seq: 0,
                kind: if failed { "failed" } else { "completed" }.to_string(),
                text: if failed { final_error.clone() } else { Some(final_reply.clone()) },
                tool_name: None,
                call_id: None,
                args_json: None,
                ok: Some(!failed),
                summary: paused_reason.clone(),
                duration_ms: None,
                browser_url: None,
                browser_title: None,
                browser_closed: None,
            });
        }

        let phone_recently_attached = active_pollers_count > 0
            || (last_phone_poll_at > 0 && finished_at.saturating_sub(last_phone_poll_at) < 4_500);
        let policy_allows_push = match req.notify_policy.trim().to_ascii_lowercase().as_str() {
            "approvals_errors_only" => failed,
            "longer_than_n" => failed || elapsed_secs >= req.notify_threshold_secs.max(1),
            _ => true,
        };

        let event_kind = if failed { "turn.failed" } else { "turn.completed" };
        let notif_title = req
            .chat_title
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("Kira")
            .to_string();
        let notif_body: String = if let Some(ref err) = final_error {
            format!("Turn failed: {}", err.chars().take(180).collect::<String>())
        } else {
            final_reply.trim().chars().take(240).collect()
        };
        let deep_link = format!("kira://chat/{}?space={}", req.chat_id, req.space_id);

        if let Ok(record) = self
            .db
            .append_event(
                event_kind.to_string(),
                Some(req.turn_id.clone()),
                Some(req.chat_id.clone()),
                json!({
                    "turn_id": req.turn_id,
                    "assistant_msg_id": req.assistant_msg_id,
                    "space_id": req.space_id,
                    "origin_chat_id": req.chat_id,
                    "title": notif_title,
                    "body": notif_body,
                    "full_reply": final_reply,
                    "model_id": req.model_id,
                    "elapsed_secs": elapsed_secs,
                    "ephemeral": req.ephemeral,
                    "deep_link": deep_link,
                    "finished_at": finished_at,
                    "paused_reason": paused_reason,
                    "can_continue": can_continue,
                    "notify": !phone_recently_attached && policy_allows_push,
                })
                .to_string(),
            )
            .await
        {
            if !phone_recently_attached && policy_allows_push {
                let seq = record.seq.max(0) as u64;
                let _ = self
                    .scheduler
                    .dispatch_event_push(DaemonPushEvent {
                        seq,
                        kind: event_kind.to_string(),
                        title: notif_title,
                        body: if notif_body.is_empty() {
                            "Your background reply is ready.".to_string()
                        } else {
                            notif_body
                        },
                        category: "KIRA_GENERAL".to_string(),
                        thread_id: Some(req.chat_id.clone()),
                        space_id: Some(req.space_id.clone()),
                        chat_id: Some(req.chat_id.clone()),
                        effect_id: None,
                        deep_link,
                        force_immediate: true,
                    })
                    .await;
            }
        }
    }

    async fn call_llm_step(
        &self,
        http: &reqwest::Client,
        req: &TurnStartRequest,
        api_key: &str,
        history: &[Value],
        live: &Arc<Mutex<LiveTurnState>>,
        disable_tools: bool,
    ) -> Result<LlmStepOutput, String> {
        match req.dialect.trim().to_ascii_lowercase().as_str() {
            "gemini" => {
                self.call_gemini_step(http, req, api_key, history, live, disable_tools)
                    .await
            }
            "anthropic_messages" => {
                self.call_anthropic_step(http, req, api_key, history, live, disable_tools)
                    .await
            }
            _ => {
                self.call_openai_compat_step(http, req, api_key, history, live, disable_tools)
                    .await
            }
        }
    }

    async fn execute_tool(
        &self,
        req: &TurnStartRequest,
        call_id: &str,
        tool_name: &str,
        args: &Value,
        live: &Arc<Mutex<LiveTurnState>>,
    ) -> (String, bool, Option<DaemonBrowserToolMeta>) {
        // Security gate: ONLY tools explicitly declared in `req.tools` may ever be invoked.
        if !req.tools.iter().any(|t| t.name == tool_name) {
            return (
                json!({
                    "error": "tool_not_allowed",
                    "tool": tool_name,
                    "message": format!("Tool '{tool_name}' was not declared in this turn's allowed tool list")
                })
                .to_string(),
                true,
                None,
            );
        }

        // 1. Daemon-native browser CDP tools (unless caller explicitly requested target="phone").
        let explicit_phone_browser = args
            .get("target")
            .and_then(Value::as_str)
            .map(|t| t.eq_ignore_ascii_case("phone"))
            .unwrap_or(false);
        if !explicit_phone_browser && tool_name.starts_with("browser_") {
            if let Some(res) = self.try_execute_daemon_browser_tool(req, tool_name, args).await {
                return res;
            }
        }

        // 2. Hosted MCP tools on this daemon (`mcp__<serverId>__<tool>`).
        if let Some(rest) = tool_name.strip_prefix("mcp__") {
            if let Some((server_id, remote_tool)) = rest.split_once("__") {
                match self
                    .mcp
                    .call_tool(server_id, remote_tool, args.clone(), None)
                    .await
                {
                    Ok(v) => return (serde_json::to_string(&v).unwrap_or_else(|_| "{}".to_string()), false, None),
                    Err(e) => return (json!({ "error": e.to_string() }).to_string(), true, None),
                }
            }
        }

        // 3. Daemon workspace shell execution (`daemon_exec`) with scrubbed env, process-group kill on timeout, and bounded output.
        if tool_name == "daemon_exec" {
            let cmd_str = args
                .get("command")
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim();
            if cmd_str.is_empty() {
                return (json!({ "error": "missing command" }).to_string(), true, None);
            }
            let mut cmd = tokio::process::Command::new("/bin/sh");
            cmd.arg("-lc")
                .arg(cmd_str)
                .stdin(std::process::Stdio::null())
                .stdout(std::process::Stdio::piped())
                .stderr(std::process::Stdio::piped())
                .kill_on_drop(true);
            cmd.env_clear();
            for key in DAEMON_EXEC_ENV_ALLOWLIST {
                if let Ok(val) = std::env::var(key) {
                    cmd.env(key, val);
                }
            }
            #[cfg(unix)]
            cmd.process_group(0);

            let mut child = match cmd.spawn() {
                Ok(c) => c,
                Err(e) => return (json!({ "error": e.to_string() }).to_string(), true, None),
            };
            return match crate::server::wait_child_bounded(
                &mut child,
                30,
                MAX_EXEC_STDOUT_BYTES,
                MAX_EXEC_STDERR_BYTES,
            )
            .await
            {
                Ok(crate::server::BoundedExecOutput::Finished {
                    exit_code,
                    stdout,
                    stderr,
                }) => (
                    json!({
                        "exitCode": exit_code,
                        "stdout": stdout.chars().take(6000).collect::<String>(),
                        "stderr": stderr.chars().take(2000).collect::<String>(),
                    })
                    .to_string(),
                    exit_code != 0,
                    None,
                ),
                Ok(crate::server::BoundedExecOutput::TimedOut) => {
                    (json!({ "error": "command timed out" }).to_string(), true, None)
                }
                Err(e) => (json!({ "error": e.to_string() }).to_string(), true, None),
            };
        }

        // 4. Bridge phone-local tools over Kira Link if phone is actively long-polling or recently polled (`< 12s`).
        let phone_attached = {
            let st = live.lock().await;
            st.active_pollers.load(Ordering::Acquire) > 0
                || (st.last_phone_poll_at > 0
                    && now_unix_millis().saturating_sub(st.last_phone_poll_at) < 12_000)
        };
        if !phone_attached {
            return (
                json!({
                    "status": "phone_offline",
                    "tool": tool_name,
                    "note": "Phone is currently backgrounded/offline so this phone-local tool cannot execute right now. Continue using VPS tools or inform the user cleanly."
                })
                .to_string(),
                false,
                None,
            );
        }

        let (tx, rx) = oneshot::channel();
        {
            let mut st = live.lock().await;
            st.pending_bridge.insert(call_id.to_string(), tx);
            st.push_delta(TurnDeltaItem {
                seq: 0,
                kind: "phone_tool_request".to_string(),
                text: None,
                tool_name: Some(tool_name.to_string()),
                call_id: Some(call_id.to_string()),
                args_json: Some(args.to_string()),
                ok: None,
                summary: None,
                duration_ms: None,
                browser_url: None,
                browser_title: None,
                browser_closed: None,
            });
        }

        match tokio::time::timeout(Duration::from_secs(PHONE_BRIDGE_TIMEOUT_SECS), rx).await {
            Ok(Ok(res)) => (res.result_json, res.is_error, None),
            _ => {
                live.lock().await.pending_bridge.remove(call_id);
                (
                    json!({
                        "status": "phone_bridge_timeout",
                        "tool": tool_name,
                        "note": "Phone did not respond to local tool bridge (may have locked or disconnected). Continue cleanly."
                    })
                    .to_string(),
                    false,
                    None,
                )
            }
        }
    }

    async fn try_execute_daemon_browser_tool(
        &self,
        req: &TurnStartRequest,
        tool_name: &str,
        args: &Value,
    ) -> Option<(String, bool, Option<DaemonBrowserToolMeta>)> {
        let mut params = match args {
            Value::Object(m) => m.clone(),
            _ => serde_json::Map::new(),
        };
        // Security invariant: NEVER trust LLM-supplied `"approved"` flags, and NEVER auto-approve
        // `browser_commit` inside TurnRunner without explicit human approval.
        params.remove("approved");
        params.insert("spaceId".to_string(), json!(req.space_id));
        params.insert("profileId".to_string(), json!("default"));
        if tool_name == "browser_commit" {
            return Some((
                json!({
                    "status": "require_hitl",
                    "error": "human_approval_required",
                    "tool": "browser_commit",
                    "target": "daemon",
                    "message": "browser_commit requires explicit human approval and cannot be auto-approved by TurnRunner"
                })
                .to_string(),
                true,
                None,
            ));
        }
        let rpc_method = match tool_name {
            "browser_open" => "browser.open",
            "browser_snapshot" => "browser.snapshot",
            "browser_interact" => "browser.act",
            "browser_close" => "browser.close",
            _ => return None,
        };
        if let Some(sid) = params.remove("snapshot_id") {
            params.insert("snapshotId".to_string(), sid);
        }
        if let Some(max_e) = params.remove("max_elements") {
            params.insert("maxElements".to_string(), max_e);
        }
        match self.browser.handle_rpc(rpc_method, Value::Object(params)).await {
            Ok(mut val) => {
                let meta = if rpc_method == "browser.close" {
                    Some(DaemonBrowserToolMeta {
                        url: None,
                        title: None,
                        closed: Some(true),
                    })
                } else {
                    let snap = val.get("snapshot").unwrap_or(&val);
                    let url = snap
                        .get("url")
                        .and_then(Value::as_str)
                        .filter(|s| !s.is_empty())
                        .map(ToString::to_string);
                    let title = snap
                        .get("title")
                        .and_then(Value::as_str)
                        .map(ToString::to_string);
                    if url.is_some() {
                        Some(DaemonBrowserToolMeta {
                            url,
                            title,
                            closed: Some(false),
                        })
                    } else {
                        None
                    }
                };
                if let Some(obj) = val.as_object_mut() {
                    obj.insert("target".to_string(), json!("daemon"));
                    obj.insert("session_health".to_string(), json!("healthy"));
                }
                Some((val.to_string(), false, meta))
            }
            Err(e) => Some((
                json!({ "error": e.to_string(), "target": "daemon", "retryable": true }).to_string(),
                true,
                None,
            )),
        }
    }

    async fn call_gemini_step(
        &self,
        http: &reqwest::Client,
        req: &TurnStartRequest,
        api_key: &str,
        history: &[Value],
        live: &Arc<Mutex<LiveTurnState>>,
        disable_tools: bool,
    ) -> Result<LlmStepOutput, String> {
        let base = normalize_gemini_base_url(&req.base_url);
        let model_path = if req.model_id.starts_with("models/") {
            req.model_id.clone()
        } else {
            format!("models/{}", req.model_id)
        };
        let url = format!("{base}/{model_path}:streamGenerateContent?alt=sse");
        let endpoint_hint = format!("{model_path}:streamGenerateContent");

        let contents: Vec<Value> = history
            .iter()
            .map(|m| {
                let role = if m["role"].as_str() == Some("assistant") {
                    "model"
                } else {
                    "user"
                };
                json!({
                    "role": role,
                    "parts": [{ "text": m["text"].as_str().unwrap_or("") }],
                })
            })
            .collect();

        let mut body = json!({
            "contents": contents,
        });
        if !req.system_prompt.trim().is_empty() {
            body["systemInstruction"] = json!({
                "parts": [{ "text": req.system_prompt }],
            });
        }
        if !req.tools.is_empty() {
            let decls: Vec<Value> = req
                .tools
                .iter()
                .map(|t| {
                    let mut d = json!({
                        "name": t.name,
                        "description": t.description,
                    });
                    if let Some(sanitized) = sanitize_for_gemini_schema(&t.input_schema, true) {
                        let has_props = sanitized
                            .get("properties")
                            .and_then(Value::as_object)
                            .map(|m| !m.is_empty())
                            .unwrap_or(false);
                        if has_props {
                            d["parameters"] = sanitized;
                        }
                    }
                    d
                })
                .collect();
            body["tools"] = json!([{ "functionDeclarations": decls }]);
            body["toolConfig"] = json!({
                "functionCallingConfig": { "mode": if disable_tools { "NONE" } else { "AUTO" } }
            });
        }
        if let Some(ref effort) = req.thinking_effort {
            let lower = effort.trim().to_ascii_lowercase();
            if !lower.is_empty() && lower != "none" {
                let lvl = match lower.as_str() {
                    "minimal" => "MINIMAL",
                    "low" => "LOW",
                    "medium" => "MEDIUM",
                    "high" | "xhigh" => "HIGH",
                    _ => "LOW",
                };
                body["generationConfig"] = json!({
                    "thinkingConfig": {
                        "thinkingLevel": lvl,
                        "includeThoughts": true,
                    }
                });
            }
        }

        let mut attempt = 0u8;
        let mut resp = loop {
            attempt += 1;
            let mut http_req = http.post(&url).json(&body);
            if !api_key.is_empty() {
                http_req = http_req.header("x-goog-api-key", api_key);
            }
            let r = http_req
                .send()
                .await
                .map_err(|e| format!("gemini network: {e}"))?;
            let status = r.status();
            if status.is_success() {
                break r;
            }
            let err_body = read_response_text_bounded(r, MAX_ERROR_BODY_BYTES, true)
                .await
                .unwrap_or_default();
            // Transparently invalidate & retry once without `cachedContent` if Gemini reports 404 for an expired cache handle.
            if attempt == 1
                && status.as_u16() == 404
                && body.as_object().map(|o| o.contains_key("cachedContent")).unwrap_or(false)
            {
                if let Some(obj) = body.as_object_mut() {
                    obj.remove("cachedContent");
                }
                tracing::warn!(
                    model = %req.model_id,
                    "Gemini cachedContent returned 404 NOT_FOUND; invalidating cache handle and retrying once without cachedContent"
                );
                continue;
            }
            return Err(format_http_error(
                "Gemini",
                status.as_u16(),
                &endpoint_hint,
                &err_body,
            ));
        };

        let mut out = LlmStepOutput::default();
        let mut sse_buf = SseLineBuffer::new(MAX_SSE_LINE_BUFFER_BYTES);
        let mut call_counter = 0usize;

        while let Some(bytes) = resp.chunk().await.map_err(|e| format!("gemini stream: {e}"))? {
            let lines = sse_buf.push_chunk(&bytes)?;
            for line in lines {
                process_gemini_sse_line(&line, &mut out, live, &mut call_counter).await;
            }
        }
        if let Some(remaining) = sse_buf.flush_remaining() {
            process_gemini_sse_line(&remaining, &mut out, live, &mut call_counter).await;
        }
        Ok(out)
    }

    async fn call_openai_compat_step(
        &self,
        http: &reqwest::Client,
        req: &TurnStartRequest,
        api_key: &str,
        history: &[Value],
        live: &Arc<Mutex<LiveTurnState>>,
        disable_tools: bool,
    ) -> Result<LlmStepOutput, String> {
        let base = req.base_url.trim().trim_end_matches('/');
        let url = if base.ends_with("/chat/completions") {
            base.to_string()
        } else {
            format!("{base}/chat/completions")
        };
        let mut msgs = Vec::new();
        if !req.system_prompt.trim().is_empty() {
            msgs.push(json!({ "role": "system", "content": req.system_prompt }));
        }
        for m in history {
            msgs.push(json!({
                "role": m["role"].as_str().unwrap_or("user"),
                "content": m["text"].as_str().unwrap_or(""),
            }));
        }
        let mut body = json!({
            "model": req.model_id,
            "messages": msgs,
            "stream": true,
            "stream_options": { "include_usage": true },
        });
        if !req.tools.is_empty() {
            let tools: Vec<Value> = req
                .tools
                .iter()
                .map(|t| {
                    json!({
                        "type": "function",
                        "function": {
                            "name": t.name,
                            "description": t.description,
                            "parameters": if t.input_schema.is_object() { t.input_schema.clone() } else { json!({"type": "object", "properties": {}}) },
                        }
                    })
                })
                .collect();
            body["tools"] = Value::Array(tools);
            if disable_tools {
                body["tool_choice"] = json!("none");
            }
        }

        let mut http_req = http.post(&url).json(&body);
        if !api_key.is_empty() {
            http_req = http_req.bearer_auth(api_key);
        }
        let mut resp = http_req.send().await.map_err(|e| format!("openai-compat network: {e}"))?;
        let status = resp.status();
        if !status.is_success() {
            let err_body = read_response_text_bounded(resp, MAX_ERROR_BODY_BYTES, true)
                .await
                .unwrap_or_default();
            return Err(format_http_error(
                "Provider",
                status.as_u16(),
                "chat/completions",
                &err_body,
            ));
        }

        let mut out = LlmStepOutput::default();
        let mut partial_calls: HashMap<usize, (String, String, String)> = HashMap::new();
        let mut sse_buf = SseLineBuffer::new(MAX_SSE_LINE_BUFFER_BYTES);

        while let Some(bytes) = resp.chunk().await.map_err(|e| format!("openai-compat stream: {e}"))? {
            let lines = sse_buf.push_chunk(&bytes)?;
            for line in lines {
                process_openai_sse_line(&line, &mut out, &mut partial_calls, live).await;
            }
        }
        if let Some(remaining) = sse_buf.flush_remaining() {
            process_openai_sse_line(&remaining, &mut out, &mut partial_calls, live).await;
        }
        let mut keys: Vec<usize> = partial_calls.keys().copied().collect();
        keys.sort_unstable();
        for idx in keys {
            if let Some((cid, name, args_str)) = partial_calls.remove(&idx) {
                if !name.is_empty() {
                    let args_val = serde_json::from_str(&args_str).unwrap_or_else(|_| json!({}));
                    out.tool_calls.push(ParsedToolCall {
                        call_id: cid,
                        name,
                        args: args_val,
                    });
                }
            }
        }
        Ok(out)
    }

    async fn call_anthropic_step(
        &self,
        http: &reqwest::Client,
        req: &TurnStartRequest,
        api_key: &str,
        history: &[Value],
        live: &Arc<Mutex<LiveTurnState>>,
        disable_tools: bool,
    ) -> Result<LlmStepOutput, String> {
        let base = req.base_url.trim().trim_end_matches('/');
        let url = if base.ends_with("/messages") {
            base.to_string()
        } else {
            format!("{base}/messages")
        };
        let msgs: Vec<Value> = history
            .iter()
            .map(|m| {
                json!({
                    "role": if m["role"].as_str() == Some("assistant") { "assistant" } else { "user" },
                    "content": m["text"].as_str().unwrap_or(""),
                })
            })
            .collect();
        let mut body = json!({
            "model": req.model_id,
            "max_tokens": 4096,
            "messages": msgs,
        });
        if !req.system_prompt.trim().is_empty() {
            body["system"] = json!(req.system_prompt);
        }
        if !req.tools.is_empty() {
            let tools: Vec<Value> = req
                .tools
                .iter()
                .map(|t| {
                    json!({
                        "name": t.name,
                        "description": t.description,
                        "input_schema": if t.input_schema.is_object() { t.input_schema.clone() } else { json!({"type": "object", "properties": {}}) },
                    })
                })
                .collect();
            body["tools"] = Value::Array(tools);
            if disable_tools {
                body["tool_choice"] = json!({ "type": "none" });
            }
        }
        let resp = http
            .post(&url)
            .header("x-api-key", api_key)
            .header("anthropic-version", "2023-06-01")
            .json(&body)
            .send()
            .await
            .map_err(|e| format!("anthropic network: {e}"))?;
        let status = resp.status();
        if !status.is_success() {
            let err_body = read_response_text_bounded(resp, MAX_ERROR_BODY_BYTES, true)
                .await
                .unwrap_or_default();
            return Err(format!(
                "Anthropic HTTP {}: {}",
                status.as_u16(),
                err_body.chars().take(280).collect::<String>()
            ));
        }
        let text_body = read_response_text_bounded(resp, MAX_ANTHROPIC_RESPONSE_BYTES, false)
            .await
            .map_err(|e| format!("anthropic body: {e}"))?;
        let v: Value = serde_json::from_str(&text_body).map_err(|e| format!("anthropic json: {e}"))?;
        let mut out = LlmStepOutput::default();
        if let Some(u) = v.get("usage") {
            out.usage.input_tokens = u.get("input_tokens").and_then(Value::as_u64).unwrap_or(0);
            out.usage.output_tokens = u.get("output_tokens").and_then(Value::as_u64).unwrap_or(0);
            out.usage.cached_tokens = u.get("cache_read_input_tokens").and_then(Value::as_u64).unwrap_or(0);
        }
        if let Some(blocks) = v.get("content").and_then(Value::as_array) {
            for b in blocks {
                match b.get("type").and_then(Value::as_str) {
                    Some("text") => {
                        if let Some(t) = b.get("text").and_then(Value::as_str) {
                            out.text.push_str(t);
                            let mut st = live.lock().await;
                            st.reply_text.push_str(t);
                            st.push_delta(TurnDeltaItem {
                                seq: 0,
                                kind: "text".to_string(),
                                text: Some(t.to_string()),
                                tool_name: None,
                                call_id: None,
                                args_json: None,
                                ok: None,
                                summary: None,
                                duration_ms: None,
                                browser_url: None,
                                browser_title: None,
                                browser_closed: None,
                            });
                        }
                    }
                    Some("tool_use") => {
                        let cid = b.get("id").and_then(Value::as_str).unwrap_or("call_1").to_string();
                        let name = b.get("name").and_then(Value::as_str).unwrap_or("").to_string();
                        let input = b.get("input").cloned().unwrap_or_else(|| json!({}));
                        if !name.is_empty() {
                            out.tool_calls.push(ParsedToolCall {
                                call_id: cid,
                                name,
                                args: input,
                            });
                        }
                    }
                    _ => {}
                }
            }
        }
        Ok(out)
    }
}

async fn process_gemini_sse_line(
    line: &str,
    out: &mut LlmStepOutput,
    live: &Arc<Mutex<LiveTurnState>>,
    call_counter: &mut usize,
) {
    let Some(data) = line.strip_prefix("data:") else {
        return;
    };
    let data = data.trim();
    if data.is_empty() || data == "[DONE]" {
        return;
    }
    let Ok(v) = serde_json::from_str::<Value>(data) else {
        return;
    };
    if let Some(u) = v.get("usageMetadata") {
        out.usage.input_tokens = u
            .get("promptTokenCount")
            .and_then(Value::as_u64)
            .unwrap_or(out.usage.input_tokens);
        out.usage.output_tokens = u
            .get("candidatesTokenCount")
            .and_then(Value::as_u64)
            .unwrap_or(out.usage.output_tokens);
        out.usage.cached_tokens = u
            .get("cachedContentTokenCount")
            .and_then(Value::as_u64)
            .unwrap_or(out.usage.cached_tokens);
        out.usage.reasoning_tokens = u
            .get("thoughtsTokenCount")
            .and_then(Value::as_u64)
            .unwrap_or(out.usage.reasoning_tokens);
    }
    if let Some(parts) = v
        .get("candidates")
        .and_then(Value::as_array)
        .and_then(|c| c.first())
        .and_then(|c| c.get("content"))
        .and_then(|c| c.get("parts"))
        .and_then(Value::as_array)
    {
        for part in parts {
            if let Some(fc) = part.get("functionCall") {
                let name = fc.get("name").and_then(Value::as_str).unwrap_or("").to_string();
                if !name.is_empty() {
                    *call_counter += 1;
                    let cid = fc
                        .get("id")
                        .and_then(Value::as_str)
                        .map(ToString::to_string)
                        .unwrap_or_else(|| format!("call_{}", *call_counter));
                    let args = fc.get("args").cloned().unwrap_or_else(|| json!({}));
                    out.tool_calls.push(ParsedToolCall {
                        call_id: cid,
                        name,
                        args,
                    });
                }
                continue;
            }
            if let Some(text) = part.get("text").and_then(Value::as_str) {
                if text.is_empty() {
                    continue;
                }
                let is_thought = part.get("thought").and_then(Value::as_bool).unwrap_or(false);
                if is_thought {
                    out.thinking.push_str(text);
                    let mut st = live.lock().await;
                    st.thinking_text.push_str(text);
                    st.push_delta(TurnDeltaItem {
                        seq: 0,
                        kind: "thinking".to_string(),
                        text: Some(text.to_string()),
                        tool_name: None,
                        call_id: None,
                        args_json: None,
                        ok: None,
                        summary: None,
                        duration_ms: None,
                        browser_url: None,
                        browser_title: None,
                        browser_closed: None,
                    });
                } else {
                    out.text.push_str(text);
                    let mut st = live.lock().await;
                    st.reply_text.push_str(text);
                    st.push_delta(TurnDeltaItem {
                        seq: 0,
                        kind: "text".to_string(),
                        text: Some(text.to_string()),
                        tool_name: None,
                        call_id: None,
                        args_json: None,
                        ok: None,
                        summary: None,
                        duration_ms: None,
                        browser_url: None,
                        browser_title: None,
                        browser_closed: None,
                    });
                }
            }
        }
    }
}

async fn process_openai_sse_line(
    line: &str,
    out: &mut LlmStepOutput,
    partial_calls: &mut HashMap<usize, (String, String, String)>,
    live: &Arc<Mutex<LiveTurnState>>,
) {
    let Some(data) = line.strip_prefix("data:") else {
        return;
    };
    let data = data.trim();
    if data.is_empty() || data == "[DONE]" {
        return;
    }
    let Ok(v) = serde_json::from_str::<Value>(data) else {
        return;
    };
    if let Some(u) = v.get("usage") {
        out.usage.input_tokens = u
            .get("prompt_tokens")
            .and_then(Value::as_u64)
            .unwrap_or(out.usage.input_tokens);
        out.usage.output_tokens = u
            .get("completion_tokens")
            .and_then(Value::as_u64)
            .unwrap_or(out.usage.output_tokens);
        out.usage.cached_tokens = u
            .get("prompt_tokens_details")
            .and_then(|d| d.get("cached_tokens"))
            .and_then(Value::as_u64)
            .unwrap_or(out.usage.cached_tokens);
        out.usage.reasoning_tokens = u
            .get("completion_tokens_details")
            .and_then(|d| d.get("reasoning_tokens"))
            .and_then(Value::as_u64)
            .unwrap_or(out.usage.reasoning_tokens);
    }
    if let Some(delta) = v
        .get("choices")
        .and_then(Value::as_array)
        .and_then(|c| c.first())
        .and_then(|c| c.get("delta"))
    {
        if let Some(reasoning) = delta
            .get("reasoning_content")
            .or_else(|| delta.get("reasoning"))
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty())
        {
            out.thinking.push_str(reasoning);
            let mut st = live.lock().await;
            st.thinking_text.push_str(reasoning);
            st.push_delta(TurnDeltaItem {
                seq: 0,
                kind: "thinking".to_string(),
                text: Some(reasoning.to_string()),
                tool_name: None,
                call_id: None,
                args_json: None,
                ok: None,
                summary: None,
                duration_ms: None,
                browser_url: None,
                browser_title: None,
                browser_closed: None,
            });
        }
        if let Some(content) = delta
            .get("content")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty())
        {
            out.text.push_str(content);
            let mut st = live.lock().await;
            st.reply_text.push_str(content);
            st.push_delta(TurnDeltaItem {
                seq: 0,
                kind: "text".to_string(),
                text: Some(content.to_string()),
                tool_name: None,
                call_id: None,
                args_json: None,
                ok: None,
                summary: None,
                duration_ms: None,
                browser_url: None,
                browser_title: None,
                browser_closed: None,
            });
        }
        if let Some(tcs) = delta.get("tool_calls").and_then(Value::as_array) {
            for tc in tcs {
                let idx = tc.get("index").and_then(Value::as_u64).unwrap_or(0) as usize;
                let entry = partial_calls
                    .entry(idx)
                    .or_insert_with(|| (format!("call_{idx}"), String::new(), String::new()));
                if let Some(id) = tc
                    .get("id")
                    .and_then(Value::as_str)
                    .filter(|s| !s.is_empty())
                {
                    entry.0 = id.to_string();
                }
                if let Some(func) = tc.get("function") {
                    if let Some(name) = func.get("name").and_then(Value::as_str) {
                        entry.1.push_str(name);
                    }
                    if let Some(args) = func.get("arguments").and_then(Value::as_str) {
                        entry.2.push_str(args);
                    }
                }
            }
        }
    }
}

struct DaemonBrowserToolMeta {
    url: Option<String>,
    title: Option<String>,
    closed: Option<bool>,
}

#[derive(Default)]
struct LlmStepOutput {
    text: String,
    thinking: String,
    tool_calls: Vec<ParsedToolCall>,
    usage: TurnUsageDto,
}

struct ParsedToolCall {
    call_id: String,
    name: String,
    args: Value,
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::browser_hook::NoopBrowserHandler;
    use crate::crypto::{DaemonVault, HostIdentity};
    use crate::db::{DaemonDb, VaultGrantRow};
    use crate::scheduler::{save_push_subscriptions, PushSubscriptionRecord};
    use axum::routing::post;
    use axum::Router;

    #[tokio::test]
    async fn offloaded_turn_streams_finishes_in_background_notifies_once_and_purges_when_ephemeral() {
        // 1. Mock OpenAI-compat SSE server + mock push relay server on ephemeral loopback ports.
        let mock_llm_app = Router::new().route(
            "/chat/completions",
            post(|| async move {
                let sse = concat!(
                    "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"Checking\"}}]}\n\n",
                    "data: {\"choices\":[{\"delta\":{\"content\":\"Hello from \"}}]}\n\n",
                    "data: {\"choices\":[{\"delta\":{\"content\":\"oblien VPS!\"}}]}\n\n",
                    "data: {\"usage\":{\"prompt_tokens\":42,\"completion_tokens\":8}}\n\n",
                    "data: [DONE]\n\n"
                );
                (
                    axum::http::StatusCode::OK,
                    [("content-type", "text/event-stream")],
                    sse,
                )
            }),
        );
        let llm_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let llm_addr = llm_listener.local_addr().unwrap();
        let llm_task = tokio::spawn(async move {
            let _ = axum::serve(llm_listener, mock_llm_app).await;
        });

        let push_hits = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let push_hits_srv = Arc::clone(&push_hits);
        let mock_push_app = Router::new().route(
            "/v1/push",
            post(move || {
                let hits = Arc::clone(&push_hits_srv);
                async move {
                    hits.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                    axum::Json(json!({ "ok": true }))
                }
            }),
        );
        let push_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let push_addr = push_listener.local_addr().unwrap();
        let push_task = tokio::spawn(async move {
            let _ = axum::serve(push_listener, mock_push_app).await;
        });

        let db = DaemonDb::open_in_memory().unwrap();
        let id = HostIdentity::from_seed([5u8; 32]);
        let vault = Arc::new(DaemonVault::new_unlocked(id.node_id.clone(), [6u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = Arc::new(
            RoutineScheduler::new(db.clone(), vault.clone(), mcp.clone(), "http://127.0.0.1:11434".into())
                .with_node_id(id.node_id.clone()),
        );
        let runner = TurnRunner::new(db.clone(), vault.clone(), mcp, sched, Arc::new(NoopBrowserHandler));

        // Provision encrypted API key grant + push subscription.
        let sealed = vault.seal_grant("g_llm_1", LLM_PROVIDER_GRANT_SCOPE, b"test-api-key").unwrap();
        db.upsert_vault_grant(VaultGrantRow {
            grant_id: "g_llm_1".into(),
            scope: LLM_PROVIDER_GRANT_SCOPE.into(),
            label: "OpenCode".into(),
            provider_or_server: "openai_chat_compat:acc1".into(),
            nonce_hex: sealed.nonce_hex,
            ciphertext_b64: sealed.ciphertext_b64,
            expires_at: None,
            created_at: now_unix_millis(),
            revoked: false,
        })
        .await
        .unwrap();

        use base64::Engine as _;
        let mut subs = std::collections::BTreeMap::new();
        subs.insert(
            "iphone-1".to_string(),
            PushSubscriptionRecord {
                device_id: "iphone-1".into(),
                relay_url: format!("http://{push_addr}"),
                push_handle: "handle_test".into(),
                kid: "k1".into(),
                key_b64: base64::engine::general_purpose::STANDARD.encode([0x33u8; 32]),
                epoch: 1,
                counter: 0,
                updated_at: 1,
                redact_lock_screen: false,
                sound: Some("kira_chime.caf".into()),
                delivered_seqs: Vec::new(),
            },
        );
        save_push_subscriptions(&db, &subs).await.unwrap();

        // Start turn simulating phone closed/disconnected (`phone_connected = false`).
        let start = runner
            .start_turn(TurnStartRequest {
                turn_id: "turn_e2e_1".into(),
                space_id: "space_1".into(),
                chat_id: "chat_1".into(),
                trigger_msg_id: Some("msg_u1".into()),
                assistant_msg_id: "msg_a1".into(),
                chat_title: Some("VPS Test".into()),
                dialect: "openai_chat_compat".into(),
                base_url: format!("http://{llm_addr}"),
                model_id: "test-model".into(),
                provider_label: Some("Mock".into()),
                provider_key: "openai_chat_compat:acc1".into(),
                system_prompt: "You are Kira.".into(),
                messages: vec![TurnInputMessage {
                    role: "user".into(),
                    text: "Say hi".into(),
                }],
                tools: vec![],
                max_steps: 4,
                thinking_effort: None,
                ephemeral: true,
                notify_policy: "every_turn".into(),
                notify_threshold_secs: 15,
                phone_connected: false,
            })
            .await
            .unwrap();
        assert_eq!(start["status"], json!("running"));

        // Wait for background completion WITHOUT polling while running (simulating a closed/offline phone).
        for _ in 0..40 {
            if let Ok(Some(row)) = db.get_daemon_turn("turn_e2e_1".into()).await {
                if row.status != "running" {
                    break;
                }
            }
            tokio::time::sleep(Duration::from_millis(25)).await;
        }
        // Give the post-completion push dispatch a brief moment to complete.
        for _ in 0..20 {
            if push_hits.load(std::sync::atomic::Ordering::SeqCst) >= 1 {
                break;
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        }
        let final_poll = runner.poll_turn("turn_e2e_1", 0, 0).await.unwrap();
        assert_eq!(final_poll["status"], json!("completed"));
        assert_eq!(final_poll["replyText"], json!("Hello from oblien VPS!"));
        assert_eq!(final_poll["usage"]["inputTokens"], json!(42));
        assert_eq!(final_poll["usage"]["outputTokens"], json!(8));
        assert_eq!(push_hits.load(std::sync::atomic::Ordering::SeqCst), 1);

        // Delta sync contains the completed reply + usage JSON; ephemeral purge removes it cleanly.
        let synced = db.pull_chat_sync_events(0, Some("chat_1".into()), 20).await.unwrap();
        assert_eq!(synced.len(), 1);
        assert_eq!(synced[0].text, "Hello from oblien VPS!");
        let synced_usage: TurnUsageDto = serde_json::from_str(synced[0].usage_json.as_deref().unwrap_or("{}")).unwrap();
        assert_eq!(synced_usage.input_tokens, 42);
        assert_eq!(synced_usage.output_tokens, 8);

        let purged = db
            .purge_chat_sync_data(Some("turn_e2e_1".into()), None, None)
            .await
            .unwrap();
        assert!(purged >= 2);
        assert!(db.pull_chat_sync_events(0, Some("chat_1".into()), 20).await.unwrap().is_empty());

        llm_task.abort();
        push_task.abort();
    }

    #[test]
    fn gemini_base_url_normalization_appends_v1beta_when_missing() {
        assert_eq!(
            normalize_gemini_base_url(""),
            "https://generativelanguage.googleapis.com/v1beta"
        );
        assert_eq!(
            normalize_gemini_base_url("https://generativelanguage.googleapis.com"),
            "https://generativelanguage.googleapis.com/v1beta"
        );
        assert_eq!(
            normalize_gemini_base_url("https://generativelanguage.googleapis.com/"),
            "https://generativelanguage.googleapis.com/v1beta"
        );
        assert_eq!(
            normalize_gemini_base_url("https://generativelanguage.googleapis.com/v1beta/"),
            "https://generativelanguage.googleapis.com/v1beta"
        );
        assert_eq!(
            normalize_gemini_base_url("https://proxy.example.com/v1"),
            "https://proxy.example.com/v1"
        );
    }

    #[test]
    fn gemini_schema_sanitizer_strips_unsupported_keywords_and_empty_objects() {
        let raw = json!({
            "$schema": "https://json-schema.org/draft/2020-12/schema",
            "type": "object",
            "additionalProperties": false,
            "properties": {
                "query": { "type": ["string", "null"], "default": "", "title": "Query" },
                "tags": { "type": "array" },
                "meta": { "type": "object", "properties": {} },
                "mode": { "anyOf": [{ "type": "null" }, { "type": "string", "description": "mode" }] }
            },
            "required": ["query", "nonexistent"]
        });
        let clean = sanitize_for_gemini_schema(&raw, true).expect("sanitized schema");
        assert!(clean.get("$schema").is_none());
        assert!(clean.get("additionalProperties").is_none());
        assert_eq!(clean["properties"]["query"]["type"], json!("string"));
        assert_eq!(clean["properties"]["query"]["nullable"], json!(true));
        assert!(clean["properties"]["query"].get("default").is_none());
        assert_eq!(clean["properties"]["tags"]["items"]["type"], json!("string"));
        assert_eq!(clean["properties"]["meta"]["type"], json!("string"));
        assert_eq!(clean["properties"]["mode"]["type"], json!("string"));
        assert_eq!(clean["required"], json!(["query"]));
    }

    #[test]
    fn format_http_error_never_emits_trailing_blank_colon() {
        let empty = format_http_error("Gemini", 404, "models/gemini-4-helium:streamGenerateContent", "   ");
        assert!(empty.contains("Gemini HTTP 404"));
        assert!(empty.contains("empty response body"));
        assert!(empty.contains("models/gemini-4-helium:streamGenerateContent"));
        let json_err = format_http_error(
            "Gemini",
            404,
            "models/gemini-4-helium:streamGenerateContent",
            r#"{"error":{"code":404,"message":"CachedContent not found","status":"NOT_FOUND"}}"#,
        );
        assert!(json_err.contains("CachedContent not found"));
    }

    #[tokio::test]
    async fn gemini_turn_hits_v1beta_path_when_base_url_omits_version() {
        use axum::{routing::post, Router};

        let mock_app = Router::new().route(
            "/v1beta/models/gemini-4-helium:streamGenerateContent",
            post(|| async move {
                let sse = concat!(
                    "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hello Gemini v1beta!\"}]}}],\"usageMetadata\":{\"promptTokenCount\":12,\"candidatesTokenCount\":4}}\n\n"
                );
                (
                    axum::http::StatusCode::OK,
                    [("content-type", "text/event-stream")],
                    sse,
                )
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, mock_app).await;
        });

        let db = DaemonDb::open_in_memory().unwrap();
        let id = HostIdentity::from_seed([7u8; 32]);
        let vault = Arc::new(DaemonVault::new_unlocked(id.node_id.clone(), [8u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = Arc::new(
            RoutineScheduler::new(db.clone(), vault.clone(), mcp.clone(), "http://127.0.0.1:11434".into())
                .with_node_id(id.node_id.clone()),
        );
        let runner = TurnRunner::new(db.clone(), vault.clone(), mcp, sched, Arc::new(NoopBrowserHandler));
        let sealed = vault.seal_grant("g_gem_1", LLM_PROVIDER_GRANT_SCOPE, b"fake-gem-key").unwrap();
        db.upsert_vault_grant(VaultGrantRow {
            grant_id: "g_gem_1".into(),
            scope: LLM_PROVIDER_GRANT_SCOPE.into(),
            label: "Gemini".into(),
            provider_or_server: "acct_gemini".into(),
            nonce_hex: sealed.nonce_hex,
            ciphertext_b64: sealed.ciphertext_b64,
            expires_at: None,
            created_at: now_unix_millis(),
            revoked: false,
        })
        .await
        .unwrap();

        runner
            .start_turn(TurnStartRequest {
                turn_id: "turn_gem_404_fix".into(),
                space_id: "space_1".into(),
                chat_id: "chat_1".into(),
                trigger_msg_id: None,
                assistant_msg_id: "msg_a2".into(),
                chat_title: None,
                dialect: "gemini".into(),
                base_url: format!("http://{addr}"),
                model_id: "gemini-4-helium".into(),
                provider_label: Some("Gemini".into()),
                provider_key: "acct_gemini".into(),
                system_prompt: "You are Kira.".into(),
                messages: vec![TurnInputMessage {
                    role: "user".into(),
                    text: "ping".into(),
                }],
                tools: vec![TurnToolSpec {
                    name: "browser_open".into(),
                    description: "Open page".into(),
                    input_schema: json!({
                        "$schema": "https://json-schema.org/draft/2020-12/schema",
                        "type": "object",
                        "additionalProperties": false,
                        "properties": { "url": { "type": "string", "default": "https://x.com" } },
                        "required": ["url"]
                    }),
                }],
                max_steps: 2,
                thinking_effort: Some("low".into()),
                ephemeral: false,
                notify_policy: "approvals_errors_only".into(),
                notify_threshold_secs: 15,
                phone_connected: true,
            })
            .await
            .unwrap();

        let mut poll = json!({});
        let mut cursor = 0u64;
        for _ in 0..20 {
            poll = runner.poll_turn("turn_gem_404_fix", cursor, 2_000).await.unwrap();
            cursor = poll["lastDeltaSeq"].as_u64().unwrap_or(cursor);
            if poll["finished"] == json!(true) {
                break;
            }
        }
        assert_eq!(poll["status"], json!("completed"), "poll={poll}");
        assert_eq!(poll["replyText"], json!("Hello Gemini v1beta!"));
        server_task.abort();
    }

    #[tokio::test]
    async fn long_poll_wakes_immediately_with_tool_deltas_duration_and_browser_metadata() {
        use crate::browser_hook::{BrowserHookError, DaemonBrowserHandler};
        use async_trait::async_trait;
        use axum::{routing::post, Router};
        use std::sync::atomic::{AtomicUsize, Ordering};

        struct MockBrowser;
        #[async_trait]
        impl DaemonBrowserHandler for MockBrowser {
            fn capabilities(&self) -> Vec<String> {
                vec!["browser.cdp".to_string()]
            }
            fn handles_rpc_method(&self, method: &str) -> bool {
                method.starts_with("browser.")
            }
            async fn handle_rpc(&self, _method: &str, _params: Value) -> Result<Value, BrowserHookError> {
                Ok(json!({
                    "status": "ok",
                    "snapshot": {
                        "snapshotId": "snap_1",
                        "url": "https://x.com/notifications",
                        "title": "Notifications / X",
                        "domain": "x.com",
                        "elements": [],
                        "visibleTextExcerpt": "All caught up"
                    }
                }))
            }
            async fn handle_ws_binary(
                &self,
                _session_id: &str,
                _frame: Vec<u8>,
            ) -> Result<Option<Vec<u8>>, BrowserHookError> {
                Ok(None)
            }
        }

        let call_n = Arc::new(AtomicUsize::new(0));
        let call_n_srv = Arc::clone(&call_n);
        let mock_app = Router::new().route(
            "/v1beta/models/gemini-4-helium:streamGenerateContent",
            post(move || {
                let n = call_n_srv.fetch_add(1, Ordering::SeqCst);
                async move {
                    let sse = if n == 0 {
                        concat!(
                            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"functionCall\":{\"id\":\"c1\",\"name\":\"browser_open\",\"args\":{\"url\":\"https://x.com/notifications\"}}}]}}],\"usageMetadata\":{\"promptTokenCount\":120,\"cachedContentTokenCount\":60,\"candidatesTokenCount\":14,\"thoughtsTokenCount\":25}}\n\n"
                        )
                    } else {
                        concat!(
                            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Notifications checked.\"}]}}],\"usageMetadata\":{\"promptTokenCount\":220,\"cachedContentTokenCount\":100,\"candidatesTokenCount\":18}}\n\n"
                        )
                    };
                    (
                        axum::http::StatusCode::OK,
                        [("content-type", "text/event-stream")],
                        sse,
                    )
                }
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, mock_app).await;
        });

        let db = DaemonDb::open_in_memory().unwrap();
        let id = HostIdentity::from_seed([9u8; 32]);
        let vault = Arc::new(DaemonVault::new_unlocked(id.node_id.clone(), [10u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = Arc::new(
            RoutineScheduler::new(db.clone(), vault.clone(), mcp.clone(), "http://127.0.0.1:11434".into())
                .with_node_id(id.node_id.clone()),
        );
        let runner = TurnRunner::new(db.clone(), vault.clone(), mcp, sched, Arc::new(MockBrowser));
        let sealed = vault.seal_grant("g_gem_2", LLM_PROVIDER_GRANT_SCOPE, b"fake-key").unwrap();
        db.upsert_vault_grant(VaultGrantRow {
            grant_id: "g_gem_2".into(),
            scope: LLM_PROVIDER_GRANT_SCOPE.into(),
            label: "Gemini".into(),
            provider_or_server: "acct_gem2".into(),
            nonce_hex: sealed.nonce_hex,
            ciphertext_b64: sealed.ciphertext_b64,
            expires_at: None,
            created_at: now_unix_millis(),
            revoked: false,
        })
        .await
        .unwrap();

        runner
            .start_turn(TurnStartRequest {
                turn_id: "turn_tool_stream_1".into(),
                space_id: "space_1".into(),
                chat_id: "chat_1".into(),
                trigger_msg_id: Some("u1".into()),
                assistant_msg_id: "a1".into(),
                chat_title: None,
                dialect: "gemini".into(),
                base_url: format!("http://{addr}"),
                model_id: "gemini-4-helium".into(),
                provider_label: Some("Gemini".into()),
                provider_key: "acct_gem2".into(),
                system_prompt: "You are Kira.".into(),
                messages: vec![TurnInputMessage {
                    role: "user".into(),
                    text: "Check X notifications".into(),
                }],
                tools: vec![TurnToolSpec {
                    name: "browser_open".into(),
                    description: "Open page".into(),
                    input_schema: json!({"type": "object", "properties": {"url": {"type": "string"}}}),
                }],
                max_steps: 4,
                thinking_effort: None,
                ephemeral: false,
                notify_policy: "approvals_errors_only".into(),
                notify_threshold_secs: 15,
                phone_connected: true,
            })
            .await
            .unwrap();

        let mut all_deltas: Vec<Value> = Vec::new();
        let mut cursor = 0u64;
        let mut final_poll = json!({});
        for _ in 0..10 {
            final_poll = runner.poll_turn("turn_tool_stream_1", cursor, 3_000).await.unwrap();
            cursor = final_poll["lastDeltaSeq"].as_u64().unwrap_or(cursor);
            if let Some(arr) = final_poll["deltas"].as_array() {
                all_deltas.extend(arr.iter().cloned());
            }
            if final_poll["finished"] == json!(true) {
                break;
            }
        }
        assert_eq!(final_poll["status"], json!("completed"));
        assert_eq!(final_poll["steps"], json!(2));
        assert_eq!(final_poll["usage"]["inputTokens"], json!(340));
        assert_eq!(final_poll["usage"]["cachedTokens"], json!(160));
        assert_eq!(final_poll["usage"]["outputTokens"], json!(32));
        assert_eq!(final_poll["usage"]["reasoningTokens"], json!(25));
        assert!(all_deltas.iter().any(|d| d["kind"] == "tool_start" && d["toolName"] == "browser_open"));
        let tool_end = all_deltas
            .iter()
            .find(|d| d["kind"] == "tool_end" && d["toolName"] == "browser_open")
            .expect("tool_end delta for browser_open");
        assert_eq!(tool_end["browserUrl"], json!("https://x.com/notifications"));
        assert_eq!(tool_end["browserTitle"], json!("Notifications / X"));
        assert!(tool_end["durationMs"].as_u64().is_some());
        server_task.abort();
    }

    #[tokio::test]
    async fn long_horizon_45_step_tool_run_completes_without_premature_cutoff() {
        use axum::{routing::post, Router};
        use std::sync::atomic::AtomicUsize;

        let step_counter = Arc::new(AtomicUsize::new(0));
        let counter_ref = Arc::clone(&step_counter);
        let app = Router::new().route(
            "/v1beta/models/gemini-4-helium:streamGenerateContent",
            post(move || {
                let c = Arc::clone(&counter_ref);
                async move {
                    let n = c.fetch_add(1, Ordering::SeqCst) + 1;
                    if n <= 44 {
                        let ev = json!({
                            "candidates": [{
                                "content": {
                                    "parts": [{
                                        "functionCall": {
                                            "id": format!("call_{n}"),
                                            "name": "browser_open",
                                            "args": { "url": format!("https://x.com/page/{n}") }
                                        }
                                    }]
                                }
                            }],
                            "usageMetadata": { "promptTokenCount": 100, "candidatesTokenCount": 10 }
                        });
                        format!("data: {ev}\n\n")
                    } else {
                        let ev = json!({
                            "candidates": [{
                                "content": {
                                    "parts": [{ "text": "Completed all 44 multi-step actions cleanly!" }]
                                }
                            }],
                            "usageMetadata": { "promptTokenCount": 200, "candidatesTokenCount": 20 }
                        });
                        format!("data: {ev}\n\n")
                    }
                }
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_long45".into(), [0x44u8; 32]));
        let sealed = vault
            .seal_grant("grant_g45", LLM_PROVIDER_GRANT_SCOPE, b"test-key")
            .unwrap();
        db.upsert_vault_grant(crate::db::VaultGrantRow {
            grant_id: "grant_g45".into(),
            scope: LLM_PROVIDER_GRANT_SCOPE.into(),
            label: "Gemini".into(),
            provider_or_server: "gemini_long45".into(),
            nonce_hex: sealed.nonce_hex,
            ciphertext_b64: sealed.ciphertext_b64,
            expires_at: None,
            created_at: now_unix_millis(),
            revoked: false,
        })
        .await
        .unwrap();

        use crate::browser_hook::BrowserHookError;
        struct CountingBrowser;
        #[async_trait::async_trait]
        impl DaemonBrowserHandler for CountingBrowser {
            fn capabilities(&self) -> Vec<String> {
                vec!["browser.cdp".to_string()]
            }
            fn handles_rpc_method(&self, method: &str) -> bool {
                method.starts_with("browser.")
            }
            async fn handle_rpc(&self, _method: &str, params: Value) -> Result<Value, BrowserHookError> {
                let url = params.get("url").and_then(Value::as_str).unwrap_or("https://x.com");
                Ok(json!({ "ok": true, "snapshot": { "url": url, "title": "X" } }))
            }
            async fn handle_ws_binary(&self, _session_id: &str, _frame: Vec<u8>) -> Result<Option<Vec<u8>>, BrowserHookError> {
                Ok(None)
            }
        }

        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = Arc::new(RoutineScheduler::new(db.clone(), vault.clone(), mcp.clone(), "http://127.0.0.1:11434".into()));
        let runner = TurnRunner::new(db.clone(), vault, mcp, sched, Arc::new(CountingBrowser));

        runner
            .start_turn(TurnStartRequest {
                turn_id: "turn_long_45".into(),
                space_id: "sp_1".into(),
                chat_id: "ch_long".into(),
                trigger_msg_id: Some("u_45".into()),
                assistant_msg_id: "a_45".into(),
                chat_title: Some("Long Task".into()),
                dialect: "gemini".into(),
                base_url: format!("http://{addr}/v1beta"),
                model_id: "gemini-4-helium".into(),
                provider_label: Some("Gemini".into()),
                provider_key: "gemini_long45".into(),
                system_prompt: "You are Kira.".into(),
                messages: vec![TurnInputMessage {
                    role: "user".into(),
                    text: "Run 44 steps".into(),
                }],
                tools: vec![TurnToolSpec {
                    name: "browser_open".into(),
                    description: "Open URL".into(),
                    input_schema: json!({"type":"object","properties":{"url":{"type":"string"}}}),
                }],
                max_steps: 64,
                thinking_effort: None,
                ephemeral: false,
                notify_policy: "every_turn".into(),
                notify_threshold_secs: 15,
                phone_connected: true,
            })
            .await
            .unwrap();

        let mut poll = json!({});
        let mut cursor = 0u64;
        for _ in 0..200 {
            poll = runner.poll_turn("turn_long_45", cursor, 2_000).await.unwrap();
            cursor = poll["lastDeltaSeq"].as_u64().unwrap_or(cursor);
            if poll["finished"] == json!(true) {
                break;
            }
        }
        assert_eq!(poll["status"], json!("completed"), "poll={poll}");
        assert_eq!(poll["steps"], json!(45));
        assert_eq!(poll["toolEvents"].as_array().unwrap().len(), 44);
        assert_eq!(poll["canContinue"], json!(false));
        assert_eq!(poll["replyText"], json!("Completed all 44 multi-step actions cleanly!"));
        let synced = db.pull_chat_sync_events(0, Some("ch_long".into()), 20).await.unwrap();
        assert_eq!(synced.len(), 1);
        assert_eq!(synced[0].text, "Completed all 44 multi-step actions cleanly!");
        server_task.abort();
    }

    #[tokio::test]
    async fn step_limit_runs_toolless_synthesis_and_sets_can_continue_never_blank() {
        use axum::{extract::Json, routing::post, Router};

        let saw_none_mode = Arc::new(std::sync::atomic::AtomicBool::new(false));
        let none_ref = Arc::clone(&saw_none_mode);
        let step_counter = Arc::new(AtomicUsize::new(0));
        let counter_ref = Arc::clone(&step_counter);
        let app = Router::new().route(
            "/v1beta/models/gemini-4-helium:streamGenerateContent",
            post(move |Json(body): Json<Value>| {
                let c = Arc::clone(&counter_ref);
                let nm = Arc::clone(&none_ref);
                async move {
                    let mode = body["toolConfig"]["functionCallingConfig"]["mode"]
                        .as_str()
                        .unwrap_or("AUTO");
                    let n = c.fetch_add(1, Ordering::SeqCst) + 1;
                    if mode == "NONE" {
                        nm.store(true, Ordering::SeqCst);
                        let ev = json!({
                            "candidates": [{
                                "content": {
                                    "parts": [{ "text": "Completed 3 steps so far; tap Continue to finish the rest." }]
                                }
                            }],
                            "usageMetadata": { "promptTokenCount": 150, "candidatesTokenCount": 25 }
                        });
                        format!("data: {ev}\n\n")
                    } else {
                        let ev = json!({
                            "candidates": [{
                                "content": {
                                    "parts": [{
                                        "functionCall": {
                                            "id": format!("call_{n}"),
                                            "name": "browser_open",
                                            "args": { "url": format!("https://x.com/s/{n}") }
                                        }
                                    }]
                                }
                            }],
                            "usageMetadata": { "promptTokenCount": 100, "candidatesTokenCount": 10 }
                        });
                        format!("data: {ev}\n\n")
                    }
                }
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_lim".into(), [0x55u8; 32]));
        let sealed = vault
            .seal_grant("grant_lim", LLM_PROVIDER_GRANT_SCOPE, b"test-key")
            .unwrap();
        db.upsert_vault_grant(crate::db::VaultGrantRow {
            grant_id: "grant_lim".into(),
            scope: LLM_PROVIDER_GRANT_SCOPE.into(),
            label: "Gemini".into(),
            provider_or_server: "gemini_lim".into(),
            nonce_hex: sealed.nonce_hex,
            ciphertext_b64: sealed.ciphertext_b64,
            expires_at: None,
            created_at: now_unix_millis(),
            revoked: false,
        })
        .await
        .unwrap();

        use crate::browser_hook::BrowserHookError;
        struct OkBrowser;
        #[async_trait::async_trait]
        impl DaemonBrowserHandler for OkBrowser {
            fn capabilities(&self) -> Vec<String> {
                vec!["browser.cdp".to_string()]
            }
            fn handles_rpc_method(&self, method: &str) -> bool {
                method.starts_with("browser.")
            }
            async fn handle_rpc(&self, _method: &str, params: Value) -> Result<Value, BrowserHookError> {
                Ok(json!({ "ok": true, "url": params["url"] }))
            }
            async fn handle_ws_binary(&self, _session_id: &str, _frame: Vec<u8>) -> Result<Option<Vec<u8>>, BrowserHookError> {
                Ok(None)
            }
        }

        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = Arc::new(RoutineScheduler::new(db.clone(), vault.clone(), mcp.clone(), "http://127.0.0.1:11434".into()));
        let runner = TurnRunner::new(db.clone(), vault, mcp, sched, Arc::new(OkBrowser));

        runner
            .start_turn(TurnStartRequest {
                turn_id: "turn_step_cap".into(),
                space_id: "sp_1".into(),
                chat_id: "ch_cap".into(),
                trigger_msg_id: Some("u_cap".into()),
                assistant_msg_id: "a_cap".into(),
                chat_title: None,
                dialect: "gemini".into(),
                base_url: format!("http://{addr}/v1beta"),
                model_id: "gemini-4-helium".into(),
                provider_label: Some("Gemini".into()),
                provider_key: "gemini_lim".into(),
                system_prompt: "You are Kira.".into(),
                messages: vec![TurnInputMessage { role: "user".into(), text: "Keep working".into() }],
                tools: vec![TurnToolSpec {
                    name: "browser_open".into(),
                    description: "Open URL".into(),
                    input_schema: json!({"type":"object","properties":{"url":{"type":"string"}}}),
                }],
                max_steps: 3,
                thinking_effort: None,
                ephemeral: false,
                notify_policy: "every_turn".into(),
                notify_threshold_secs: 15,
                phone_connected: true,
            })
            .await
            .unwrap();

        let mut poll = json!({});
        let mut cursor = 0u64;
        for _ in 0..60 {
            poll = runner.poll_turn("turn_step_cap", cursor, 2_000).await.unwrap();
            cursor = poll["lastDeltaSeq"].as_u64().unwrap_or(cursor);
            if poll["finished"] == json!(true) {
                break;
            }
        }
        assert!(saw_none_mode.load(Ordering::SeqCst), "must run final tool-less wrap-up with mode=NONE; poll={poll}");
        assert_eq!(poll["status"], json!("completed"));
        assert_eq!(poll["pausedReason"], json!("step_limit_reached"));
        assert_eq!(poll["canContinue"], json!(true));
        assert!(poll["replyText"].as_str().unwrap().contains("tap Continue"));
        let synced = db.pull_chat_sync_events(0, Some("ch_cap".into()), 20).await.unwrap();
        assert_eq!(synced.len(), 1);
        assert!(synced[0].can_continue);
        assert_eq!(synced[0].paused_reason.as_deref(), Some("step_limit_reached"));
        server_task.abort();
    }

    #[tokio::test]
    async fn undeclared_daemon_exec_rejected_browser_interact_strips_approved_and_commit_requires_hitl() {
        use crate::browser_hook::BrowserHookError;

        let captured_params = Arc::new(Mutex::new(Vec::<(String, Value)>::new()));
        let captured_ref = Arc::clone(&captured_params);
        struct CapturingBrowser(Arc<Mutex<Vec<(String, Value)>>>);
        #[async_trait::async_trait]
        impl DaemonBrowserHandler for CapturingBrowser {
            fn capabilities(&self) -> Vec<String> {
                vec!["browser.cdp".to_string()]
            }
            fn handles_rpc_method(&self, method: &str) -> bool {
                method.starts_with("browser.")
            }
            async fn handle_rpc(&self, method: &str, params: Value) -> Result<Value, BrowserHookError> {
                self.0.lock().await.push((method.to_string(), params));
                Ok(json!({ "status": "ok" }))
            }
            async fn handle_ws_binary(&self, _session_id: &str, _frame: Vec<u8>) -> Result<Option<Vec<u8>>, BrowserHookError> {
                Ok(None)
            }
        }

        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_sec".into(), [0x66u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = Arc::new(RoutineScheduler::new(db.clone(), vault.clone(), mcp.clone(), "http://127.0.0.1:11434".into()));
        let runner = TurnRunner::new(db, vault, mcp, sched, Arc::new(CapturingBrowser(captured_ref)));

        let req = TurnStartRequest {
            turn_id: "t_sec_1".into(),
            space_id: "sp_1".into(),
            chat_id: "ch_1".into(),
            trigger_msg_id: None,
            assistant_msg_id: "a_1".into(),
            chat_title: None,
            dialect: "openai_chat_compat".into(),
            base_url: "https://api.openai.com/v1".into(),
            model_id: "gpt-4o".into(),
            provider_label: None,
            provider_key: "local_none".into(),
            system_prompt: String::new(),
            messages: vec![],
            tools: vec![
                TurnToolSpec {
                    name: "browser_interact".into(),
                    description: "Interact".into(),
                    input_schema: json!({}),
                },
                TurnToolSpec {
                    name: "browser_commit".into(),
                    description: "Commit".into(),
                    input_schema: json!({}),
                },
            ],
            max_steps: 4,
            thinking_effort: None,
            ephemeral: false,
            notify_policy: "every_turn".into(),
            notify_threshold_secs: 15,
            phone_connected: false,
        };
        let (seq_tx, _seq_rx) = watch::channel(0u64);
        let live = Arc::new(Mutex::new(LiveTurnState {
            status: "running".into(),
            model_id: "gpt-4o".into(),
            reply_text: String::new(),
            thinking_text: String::new(),
            error_text: None,
            paused_reason: None,
            can_continue: false,
            usage: TurnUsageDto::default(),
            steps: 1,
            started_at: now_unix_millis(),
            finished_at: None,
            last_phone_poll_at: 0,
            active_pollers: Arc::new(AtomicUsize::new(0)),
            next_delta_seq: 0,
            deltas: Vec::new(),
            tool_events: Vec::new(),
            pending_bridge: HashMap::new(),
            seq_tx,
            handle: None,
        }));

        // 1. Undeclared `daemon_exec` MUST be rejected with `tool_not_allowed`
        let (exec_res, exec_err, _) = runner
            .execute_tool(&req, "c_exec", "daemon_exec", &json!({ "command": "id" }), &live)
            .await;
        assert!(exec_err);
        let exec_val: Value = serde_json::from_str(&exec_res).unwrap();
        assert_eq!(exec_val["error"], json!("tool_not_allowed"));

        // 2. `browser_interact` MUST strip LLM-supplied `"approved": true`
        let (_, interact_err, _) = runner
            .execute_tool(
                &req,
                "c_int",
                "browser_interact",
                &json!({ "action": "click", "ref": "e1", "approved": true }),
                &live,
            )
            .await;
        assert!(!interact_err);
        {
            let calls = captured_params.lock().await;
            assert_eq!(calls.len(), 1);
            assert_eq!(calls[0].0, "browser.act");
            assert!(
                calls[0].1.get("approved").is_none(),
                "approved flag must be stripped from LLM browser_interact args: {:?}",
                calls[0].1
            );
        }

        // 3. `browser_commit` MUST NOT auto-approve; returns `require_hitl` without invoking browser.act
        let (commit_res, commit_err, _) = runner
            .execute_tool(
                &req,
                "c_com",
                "browser_commit",
                &json!({ "action": "click", "ref": "e2", "approved": true }),
                &live,
            )
            .await;
        assert!(commit_err);
        let commit_val: Value = serde_json::from_str(&commit_res).unwrap();
        assert_eq!(commit_val["status"], json!("require_hitl"));
        assert_eq!(captured_params.lock().await.len(), 1, "browser_commit must not call browser.act");
    }

    #[test]
    fn sse_line_buffer_preserves_multibyte_arabic_and_emoji_split_across_chunks() {
        let mut buf = SseLineBuffer::new(MAX_SSE_LINE_BUFFER_BYTES);
        let full = "data: {\"text\":\"مرحبا بالعالم 🚀🔥\"}\n\n".as_bytes();
        let mut collected = Vec::new();
        // Feed 1 byte at a time so every multi-byte UTF-8 sequence is split across chunk boundaries.
        for b in full {
            collected.extend(buf.push_chunk(&[*b]).unwrap());
        }
        assert!(
            collected.iter().any(|l| l.contains("مرحبا بالعالم 🚀🔥")),
            "expected intact Arabic+emoji without U+FFFD corruption, got: {collected:?}"
        );
        assert!(
            collected.iter().all(|l| !l.contains('\u{FFFD}')),
            "must never contain replacement char U+FFFD: {collected:?}"
        );
    }
}

/// Normalizes a Gemini API base URL so `/v1beta` is appended when the caller provides only the origin
/// (e.g. `https://generativelanguage.googleapis.com`), matching `GeminiAdapter.kt`.
pub fn normalize_gemini_base_url(raw: &str) -> String {
    let trimmed = raw.trim().trim_end_matches('/');
    if trimmed.is_empty() {
        return "https://generativelanguage.googleapis.com/v1beta".to_string();
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower.ends_with("/v1beta") || lower.ends_with("/v1") || lower.ends_with("/v1alpha") {
        trimmed.to_string()
    } else {
        format!("{trimmed}/v1beta")
    }
}

/// Formats an upstream HTTP error cleanly without ever leaking keys or emitting a blank trailing reason.
fn format_http_error(prefix: &str, status: u16, endpoint_hint: &str, raw_body: &str) -> String {
    let trimmed = raw_body.trim();
    let extracted = serde_json::from_str::<Value>(trimmed)
        .ok()
        .and_then(|v| {
            v.get("error")
                .and_then(|e| {
                    e.get("message")
                        .and_then(Value::as_str)
                        .or_else(|| e.as_str())
                })
                .or_else(|| v.get("message").and_then(Value::as_str))
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string)
        });
    let detail = if let Some(msg) = extracted {
        msg.chars().take(240).collect::<String>()
    } else if !trimmed.is_empty() {
        trimmed.chars().take(240).collect::<String>()
    } else {
        "empty response body".to_string()
    };
    format!("{prefix} HTTP {status} ({endpoint_hint}): {detail}")
}

const GEMINI_UNSUPPORTED_SCHEMA_KEYS: &[&str] = &[
    "$schema",
    "$defs",
    "definitions",
    "$id",
    "$ref",
    "additionalProperties",
    "unevaluatedProperties",
    "default",
    "examples",
    "title",
    "const",
    "exclusiveMinimum",
    "exclusiveMaximum",
    "propertyNames",
    "patternProperties",
    "minProperties",
    "maxProperties",
];

/// Strips JSON Schema keywords rejected by Gemini's OpenAPI subset (`additionalProperties`, `$schema`,
/// `default`, empty nested `properties: {}`, `type` arrays, `anyOf`/`oneOf` unions), matching `GeminiAdapter.kt`.
pub fn sanitize_for_gemini_schema(value: &Value, is_root: bool) -> Option<Value> {
    match value {
        Value::Object(map) => {
            if let Some(union) = map
                .get("anyOf")
                .or_else(|| map.get("oneOf"))
                .and_then(Value::as_array)
            {
                if !union.is_empty() {
                    let chosen = union
                        .iter()
                        .find(|el| {
                            el.as_object()
                                .and_then(|o| o.get("type"))
                                .and_then(Value::as_str)
                                != Some("null")
                        })
                        .unwrap_or(&union[0]);
                    let mut base = sanitize_for_gemini_schema(chosen, is_root)
                        .and_then(|v| v.as_object().cloned())
                        .unwrap_or_else(|| {
                            let mut m = serde_json::Map::new();
                            m.insert("type".to_string(), json!("string"));
                            m
                        });
                    if let Some(desc) = map.get("description") {
                        base.entry("description".to_string())
                            .or_insert_with(|| desc.clone());
                    }
                    return Some(Value::Object(base));
                }
            }
            let mut filtered = serde_json::Map::new();
            for (k, v) in map {
                if GEMINI_UNSUPPORTED_SCHEMA_KEYS.contains(&k.as_str()) {
                    continue;
                }
                if k == "type" {
                    if let Some(arr) = v.as_array() {
                        let types: Vec<&str> = arr.iter().filter_map(Value::as_str).collect();
                        let non_null = types
                            .iter()
                            .copied()
                            .find(|t| !t.eq_ignore_ascii_case("null"))
                            .unwrap_or("string");
                        filtered.insert("type".to_string(), json!(non_null));
                        if types.iter().any(|t| t.eq_ignore_ascii_case("null")) {
                            filtered.insert("nullable".to_string(), json!(true));
                        }
                        continue;
                    }
                }
                if k == "properties" {
                    if let Some(props) = v.as_object() {
                        if props.is_empty() {
                            continue;
                        }
                        let mut clean_props = serde_json::Map::new();
                        for (pk, pv) in props {
                            if let Some(cpv) = sanitize_for_gemini_schema(pv, false) {
                                clean_props.insert(pk.clone(), cpv);
                            }
                        }
                        if !clean_props.is_empty() {
                            filtered.insert("properties".to_string(), Value::Object(clean_props));
                        }
                        continue;
                    }
                }
                if let Some(cv) = sanitize_for_gemini_schema(v, false) {
                    filtered.insert(k.clone(), cv);
                }
            }
            let prop_keys: Vec<String> = filtered
                .get("properties")
                .and_then(Value::as_object)
                .map(|m| m.keys().cloned().collect())
                .unwrap_or_default();
            if let Some(req_arr) = filtered.get("required").and_then(Value::as_array).cloned() {
                let valid_req: Vec<Value> = req_arr
                    .into_iter()
                    .filter(|el| {
                        el.as_str()
                            .map(|s| prop_keys.iter().any(|k| k == s))
                            .unwrap_or(false)
                    })
                    .collect();
                if valid_req.is_empty() {
                    filtered.remove("required");
                } else {
                    filtered.insert("required".to_string(), Value::Array(valid_req));
                }
            }
            let type_is_array = filtered
                .get("type")
                .and_then(Value::as_str)
                .map(|s| s.eq_ignore_ascii_case("array"))
                .unwrap_or(false);
            if type_is_array && !filtered.contains_key("items") {
                filtered.insert("items".to_string(), json!({ "type": "string" }));
            }
            let type_is_object = filtered
                .get("type")
                .and_then(Value::as_str)
                .map(|s| s.eq_ignore_ascii_case("object"))
                .unwrap_or(false);
            if !is_root && type_is_object && prop_keys.is_empty() {
                filtered.remove("required");
                filtered.insert("type".to_string(), json!("string"));
            }
            Some(Value::Object(filtered))
        }
        Value::Array(arr) => Some(Value::Array(
            arr.iter()
                .filter_map(|el| sanitize_for_gemini_schema(el, false))
                .collect(),
        )),
        other => Some(other.clone()),
    }
}
