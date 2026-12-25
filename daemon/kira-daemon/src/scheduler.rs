use crate::crypto::{now_unix_millis, random_hex, DaemonVault};
use crate::db::{
    DaemonDb, DaemonEffectRow, RoutineCheckpointRow, RoutineRow, ScheduledOccurrenceRow,
};
use crate::mcp_supervisor::McpSupervisor;
use chrono::{DateTime, TimeZone, Utc};
use chrono_tz::Tz;
use croner::Cron;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::str::FromStr;
use std::sync::Arc;
use std::time::Duration;
use thiserror::Error;

pub const DEFAULT_STALE_GRACE_MS: i64 = 5 * 60 * 1000; // 5 minutes
pub const MAX_CATCHUP_TICKS: usize = 64;
pub const SUPPORTED_ROUTINE_STEP_KINDS: &[&str] = &[
    "template",
    "http_fetch",
    "script",
    "mcp_read",
    "mcp_write",
    "webhook",
    "llm",
];

/// Returns true only for globally routable public IP addresses (blocks loopback, RFC1918, CGNAT/Tailscale,
/// link-local, metadata, unspecified, multicast, IPv6 ULA, site-local, NAT64, 6to4, Teredo/IETF special,
/// and IPv4-mapped addresses) by delegating to `kira_cdp::ssrf_proxy::classify_ip`.
pub fn is_public_ip(ip: std::net::IpAddr) -> bool {
    kira_cdp::ssrf_proxy::classify_ip(ip).is_public()
}

/// Validates a static `http_fetch` URL (HTTPS only, blocks localhost / internal suffixes / single-label
/// hosts / obfuscated numeric hosts / non-public IP literals).
pub fn validate_http_fetch_url_static(raw_url: &str) -> Result<reqwest::Url, SchedulerError> {
    let parsed = reqwest::Url::parse(raw_url.trim())
        .map_err(|e| SchedulerError::InvalidSteps(format!("invalid http_fetch url: {e}")))?;
    if parsed.scheme() != "https" {
        return Err(SchedulerError::InvalidSteps(
            "http_fetch only permits https:// URLs".into(),
        ));
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err(SchedulerError::InvalidSteps(
            "http_fetch URLs must not embed userinfo credentials".into(),
        ));
    }
    let host_raw = parsed.host_str().unwrap_or_default();
    let canonical = kira_cdp::ssrf_proxy::canonical_host(host_raw);
    if canonical.is_empty() {
        return Err(SchedulerError::InvalidSteps("blocked private host ''".into()));
    }
    if let Some(ip) = kira_cdp::ssrf_proxy::parse_strict_ip(&canonical)
        .or_else(|| canonical.parse::<std::net::IpAddr>().ok())
    {
        if !is_public_ip(ip) {
            return Err(SchedulerError::InvalidSteps(format!(
                "blocked non-public IP '{ip}'"
            )));
        }
    } else if let Some(reason) = kira_cdp::ssrf_proxy::blocked_host_name(&canonical) {
        return Err(SchedulerError::InvalidSteps(format!(
            "blocked private host '{canonical}' ({reason})"
        )));
    }
    Ok(parsed)
}

/// Validates a static push relay URL (HTTPS only unless `cfg!(test)` loopback, blocks userinfo,
/// private/internal IPs, and internal DNS suffixes).
pub fn validate_push_relay_url_static(raw_url: &str) -> Result<reqwest::Url, String> {
    let parsed = reqwest::Url::parse(raw_url.trim())
        .map_err(|e| format!("relay_url must be a valid URL: {e}"))?;
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err("relay_url must not embed userinfo credentials".into());
    }
    let host_raw = parsed
        .host_str()
        .ok_or_else(|| "relay_url missing host".to_string())?;
    let canonical = kira_cdp::ssrf_proxy::canonical_host(host_raw);
    if canonical.is_empty() {
        return Err("relay_url has empty host".into());
    }
    let allow_test_loopback =
        cfg!(test) && matches!(canonical.as_str(), "127.0.0.1" | "localhost" | "::1");
    if parsed.scheme() != "https" && !(parsed.scheme() == "http" && allow_test_loopback) {
        return Err("relay_url must use https://".into());
    }
    if !allow_test_loopback {
        if let Some(ip) = kira_cdp::ssrf_proxy::parse_strict_ip(&canonical)
            .or_else(|| canonical.parse::<std::net::IpAddr>().ok())
        {
            if !is_public_ip(ip) {
                return Err(format!("relay_url blocked non-public IP '{ip}'"));
            }
        } else if let Some(reason) = kira_cdp::ssrf_proxy::blocked_host_name(&canonical) {
            return Err(format!("relay_url blocked host '{canonical}' ({reason})"));
        }
    }
    Ok(parsed)
}

/// Validates a push `relay_url`, resolves DNS, enforces `is_public_ip` for every resolved address
/// (unless `cfg!(test)` loopback), and returns `(parsed_url, (host, pinned_addr))` for DNS pinning.
pub async fn resolve_and_validate_push_relay_url(
    raw_url: &str,
) -> Result<(reqwest::Url, (String, std::net::SocketAddr)), String> {
    let parsed = validate_push_relay_url_static(raw_url)?;
    let host_raw = parsed.host_str().unwrap_or_default().to_string();
    let canonical = kira_cdp::ssrf_proxy::canonical_host(&host_raw);
    let allow_test_loopback =
        cfg!(test) && matches!(canonical.as_str(), "127.0.0.1" | "localhost" | "::1");
    let port = parsed.port_or_known_default().unwrap_or(443);
    let addrs: Vec<std::net::SocketAddr> = tokio::net::lookup_host((canonical.as_str(), port))
        .await
        .map_err(|e| format!("push relay DNS lookup failed for '{canonical}': {e}"))?
        .collect();
    if addrs.is_empty() {
        return Err(format!(
            "push relay DNS returned no addresses for '{canonical}'"
        ));
    }
    if !allow_test_loopback {
        for addr in &addrs {
            if !is_public_ip(addr.ip()) {
                return Err(format!(
                    "blocked non-public resolved IP {} for push relay host '{}'",
                    addr.ip(),
                    canonical
                ));
            }
        }
    }
    Ok((parsed, (host_raw, addrs[0])))
}

/// Validates an LLM provider `base_url`: enforces HTTPS + public/non-internal host unless
/// `allow_localhost` is true AND the host is explicitly loopback (`127.0.0.1`, `localhost`, `::1`).
pub fn validate_llm_base_url(raw_url: &str, allow_localhost: bool) -> Result<reqwest::Url, String> {
    let parsed = reqwest::Url::parse(raw_url.trim())
        .map_err(|e| format!("invalid LLM base_url: {e}"))?;
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err("LLM base_url must not embed userinfo credentials".into());
    }
    let host_raw = parsed
        .host_str()
        .ok_or_else(|| "LLM base_url missing host".to_string())?;
    let canonical = kira_cdp::ssrf_proxy::canonical_host(host_raw);
    if canonical.is_empty() {
        return Err("LLM base_url has empty host".into());
    }
    let is_loopback = matches!(canonical.as_str(), "127.0.0.1" | "localhost" | "::1");
    if allow_localhost && is_loopback {
        if matches!(parsed.scheme(), "http" | "https") {
            return Ok(parsed);
        }
        return Err("LLM base_url must use http:// or https://".into());
    }
    if parsed.scheme() != "https" {
        return Err("LLM base_url must use https:// for non-localhost endpoints".into());
    }
    if let Some(ip) = kira_cdp::ssrf_proxy::parse_strict_ip(&canonical)
        .or_else(|| canonical.parse::<std::net::IpAddr>().ok())
    {
        if !is_public_ip(ip) {
            return Err(format!("blocked non-public LLM base_url IP '{ip}'"));
        }
    } else if let Some(reason) = kira_cdp::ssrf_proxy::blocked_host_name(&canonical) {
        return Err(format!("blocked LLM base_url host '{canonical}' ({reason})"));
    }
    Ok(parsed)
}

/// Validates an LLM `base_url` and resolves DNS for non-localhost endpoints to block private/internal IPs.
pub async fn resolve_and_validate_llm_base_url(
    raw_url: &str,
    allow_localhost: bool,
) -> Result<(reqwest::Url, Option<(String, std::net::SocketAddr)>), String> {
    let parsed = validate_llm_base_url(raw_url, allow_localhost)?;
    let host_raw = parsed.host_str().unwrap_or_default().to_string();
    let canonical = kira_cdp::ssrf_proxy::canonical_host(&host_raw);
    let is_loopback = matches!(canonical.as_str(), "127.0.0.1" | "localhost" | "::1");
    if allow_localhost && is_loopback {
        return Ok((parsed, None));
    }
    let port = parsed.port_or_known_default().unwrap_or(443);
    let addrs: Vec<std::net::SocketAddr> = tokio::net::lookup_host((canonical.as_str(), port))
        .await
        .map_err(|e| format!("LLM base_url DNS lookup failed for '{canonical}': {e}"))?
        .collect();
    if addrs.is_empty() {
        return Err(format!("LLM base_url DNS returned no addresses for '{canonical}'"));
    }
    for addr in &addrs {
        if !is_public_ip(addr.ip()) {
            return Err(format!(
                "blocked non-public resolved IP {} for LLM host '{}'",
                addr.ip(),
                canonical
            ));
        }
    }
    Ok((parsed, Some((host_raw, addrs[0]))))
}

/// Validates a routine schedule (`cron_expr`, `timezone`, `missed_policy`) and every step definition at
/// creation/update time so malformed schedules or unsupported step kinds are rejected immediately.
pub fn validate_routine_definition(
    cron_expr: &str,
    timezone: &str,
    missed_policy: &str,
    steps_json: &str,
) -> Result<Vec<RoutineStep>, SchedulerError> {
    let trimmed_tz = timezone.trim();
    Tz::from_str(trimmed_tz)
        .map_err(|_| SchedulerError::InvalidTimezone(timezone.to_string()))?;

    let trimmed_expr = cron_expr.trim();
    if let Some(raw_ts) = trimmed_expr.strip_prefix("once:") {
        let ts = raw_ts.trim().parse::<i64>().map_err(|_| {
            SchedulerError::InvalidCron(
                cron_expr.to_string(),
                "invalid once:<epoch_ms> timestamp".into(),
            )
        })?;
        if ts <= 0 {
            return Err(SchedulerError::InvalidCron(
                cron_expr.to_string(),
                "once:<epoch_ms> must be a positive epoch millisecond timestamp".into(),
            ));
        }
    } else {
        Cron::from_str(trimmed_expr)
            .map_err(|e| SchedulerError::InvalidCron(cron_expr.to_string(), e.to_string()))?;
    }

    if !matches!(missed_policy.trim(), "coalesce_latest" | "skip_stale") {
        return Err(SchedulerError::InvalidSteps(format!(
            "unsupported missed_policy '{missed_policy}' (expected 'coalesce_latest' or 'skip_stale')"
        )));
    }

    let steps: Vec<RoutineStep> = serde_json::from_str(steps_json)
        .map_err(|e| SchedulerError::InvalidSteps(e.to_string()))?;
    if steps.is_empty() {
        return Err(SchedulerError::InvalidSteps(
            "routine must contain at least one step".into(),
        ));
    }

    for (idx, step) in steps.iter().enumerate() {
        if !SUPPORTED_ROUTINE_STEP_KINDS.contains(&step.kind.as_str()) {
            return Err(SchedulerError::InvalidSteps(format!(
                "unsupported routine step kind '{}' at step {idx} (supported: {})",
                step.kind,
                SUPPORTED_ROUTINE_STEP_KINDS.join(", ")
            )));
        }
        match step.kind.as_str() {
            "http_fetch" => {
                let raw_url = step
                    .url
                    .as_deref()
                    .or_else(|| step.arguments.get("url").and_then(Value::as_str))
                    .map(str::trim)
                    .filter(|u| !u.is_empty())
                    .ok_or_else(|| {
                        SchedulerError::InvalidSteps(format!(
                            "http_fetch at step {idx} requires non-empty url"
                        ))
                    })?;
                if !raw_url.contains("{{prev}}") {
                    validate_http_fetch_url_static(raw_url)?;
                }
            }
            "script" => {
                let sid = step
                    .script_id
                    .as_deref()
                    .or_else(|| step.arguments.get("script_id").and_then(Value::as_str))
                    .map(str::trim)
                    .filter(|s| !s.is_empty());
                if sid.is_none() {
                    return Err(SchedulerError::InvalidSteps(format!(
                        "script at step {idx} requires non-empty script_id"
                    )));
                }
            }
            "mcp_read" | "mcp_write" => {
                let server = step.server_id.as_deref().map(str::trim).unwrap_or("");
                let tool = step.tool_name.as_deref().map(str::trim).unwrap_or("");
                if server.is_empty() || tool.is_empty() {
                    return Err(SchedulerError::InvalidSteps(format!(
                        "{} at step {idx} requires server_id and tool_name",
                        step.kind
                    )));
                }
            }
            _ => {}
        }
    }

    Ok(steps)
}

#[derive(Debug, Error)]
pub enum SchedulerError {
    #[error("invalid cron expression '{0}': {1}")]
    InvalidCron(String, String),
    #[error("invalid timezone '{0}'")]
    InvalidTimezone(String),
    #[error("invalid routine steps JSON: {0}")]
    InvalidSteps(String),
    #[error("database error: {0}")]
    Db(String),
    #[error("execution error: {0}")]
    Execution(String),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct RoutineStep {
    /// "llm" | "mcp_read" | "mcp_write" | "webhook" | "template" | "http_fetch" | "script"
    pub kind: String,
    #[serde(default)]
    pub prompt: String,
    #[serde(default)]
    pub url: Option<String>,
    #[serde(default)]
    pub json_path: Option<String>,
    #[serde(default)]
    pub raw_json: bool,
    #[serde(default)]
    pub script_id: Option<String>,
    #[serde(default)]
    pub provider: Option<String>, // "ollama" | "openai" | "anthropic" | "gemini" | "openai_compat"
    #[serde(default)]
    pub model: Option<String>,
    #[serde(default)]
    pub base_url: Option<String>,
    #[serde(default)]
    pub server_id: Option<String>,
    #[serde(default)]
    pub tool_name: Option<String>,
    #[serde(default)]
    pub expected_tool_digest: Option<String>,
    #[serde(default)]
    pub arguments: Value,
    #[serde(default)]
    pub consequential: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OccurrencePlanAction {
    Run,
    SkipCoalesced,
    SkipStale,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PlannedOccurrence {
    pub occurrence_id: String,
    pub scheduled_for_ms: i64,
    pub action: OccurrencePlanAction,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StepExecutionOutcome {
    Completed { final_output: String },
    AwaitingApproval { effect_id: String, step_index: usize },
}

/// Computes the deterministic occurrence identifier (`occ_<24 hex>`) for `(routine_id, scheduled_for_ms)`.
pub fn deterministic_occurrence_id(routine_id: &str, scheduled_for_ms: i64) -> String {
    let mut hasher = Sha256::new();
    hasher.update(routine_id.as_bytes());
    hasher.update(b":");
    hasher.update(scheduled_for_ms.to_string().as_bytes());
    let hex_digest = hex::encode(hasher.finalize());
    format!("occ_{}", &hex_digest[..24])
}

/// Computes due occurrences in `(since_ms, now_ms]` in the routine's IANA timezone (DST-safe via `croner` + `chrono-tz`)
/// or evaluates one-shot `once:<epoch_ms>` schedules, and applies reboot catch-up policy (`coalesce_latest` or `skip_stale`).
pub fn plan_due_occurrences(
    routine_id: &str,
    cron_expr: &str,
    timezone: &str,
    missed_policy: &str,
    since_ms: i64,
    now_ms: i64,
    stale_grace_ms: i64,
) -> Result<Vec<PlannedOccurrence>, SchedulerError> {
    if now_ms <= since_ms {
        return Ok(Vec::new());
    }
    let trimmed_expr = cron_expr.trim();
    if let Some(raw_ts) = trimmed_expr.strip_prefix("once:") {
        let target_ms = raw_ts.trim().parse::<i64>().map_err(|_| {
            SchedulerError::InvalidCron(cron_expr.to_string(), "invalid once:<epoch_ms> timestamp".into())
        })?;
        if target_ms <= since_ms || target_ms > now_ms {
            return Ok(Vec::new());
        }
        let is_stale = (now_ms - target_ms) > stale_grace_ms;
        let action = if missed_policy == "skip_stale" && is_stale {
            OccurrencePlanAction::SkipStale
        } else {
            OccurrencePlanAction::Run
        };
        return Ok(vec![PlannedOccurrence {
            occurrence_id: deterministic_occurrence_id(routine_id, target_ms),
            scheduled_for_ms: target_ms,
            action,
        }]);
    }
    let tz = Tz::from_str(timezone.trim())
        .map_err(|_| SchedulerError::InvalidTimezone(timezone.to_string()))?;
    let cron = Cron::from_str(trimmed_expr)
        .map_err(|e| SchedulerError::InvalidCron(cron_expr.to_string(), e.to_string()))?;

    let start_utc = Utc
        .timestamp_millis_opt(since_ms)
        .single()
        .ok_or_else(|| SchedulerError::Execution("invalid since_ms".into()))?;
    let end_utc = Utc
        .timestamp_millis_opt(now_ms)
        .single()
        .ok_or_else(|| SchedulerError::Execution("invalid now_ms".into()))?;

    let mut cursor: DateTime<Tz> = start_utc.with_timezone(&tz);
    let end_tz: DateTime<Tz> = end_utc.with_timezone(&tz);
    let mut due_times_ms = Vec::new();

    for _ in 0..MAX_CATCHUP_TICKS {
        match cron.find_next_occurrence(&cursor, false) {
            Ok(next) => {
                if next > end_tz {
                    break;
                }
                let next_ms = next.timestamp_millis();
                if due_times_ms.last().copied() != Some(next_ms) {
                    due_times_ms.push(next_ms);
                }
                cursor = next;
            }
            Err(_) => break,
        }
    }

    if due_times_ms.is_empty() {
        return Ok(Vec::new());
    }

    let len = due_times_ms.len();
    let mut planned = Vec::with_capacity(len);
    for (idx, ts) in due_times_ms.into_iter().enumerate() {
        let is_latest = idx + 1 == len;
        let is_stale = (now_ms - ts) > stale_grace_ms;
        let action = match missed_policy {
            "skip_stale" => {
                if is_stale {
                    OccurrencePlanAction::SkipStale
                } else {
                    OccurrencePlanAction::Run
                }
            }
            _ => {
                // Default: `coalesce_latest` runs only the latest due tick after downtime/reboot.
                if is_latest {
                    OccurrencePlanAction::Run
                } else {
                    OccurrencePlanAction::SkipCoalesced
                }
            }
        };
        planned.push(PlannedOccurrence {
            occurrence_id: deterministic_occurrence_id(routine_id, ts),
            scheduled_for_ms: ts,
            action,
        });
    }

    Ok(planned)
}

/// Replaces `{{prev}}` placeholders across strings and nested JSON values.
pub fn substitute_prev(template: &str, prev: &str) -> String {
    template.replace("{{prev}}", prev)
}

pub fn substitute_prev_json(value: &Value, prev: &str) -> Value {
    match value {
        Value::String(s) => Value::String(substitute_prev(s, prev)),
        Value::Array(arr) => Value::Array(arr.iter().map(|v| substitute_prev_json(v, prev)).collect()),
        Value::Object(map) => Value::Object(
            map.iter()
                .map(|(k, v)| (k.clone(), substitute_prev_json(v, prev)))
                .collect(),
        ),
        other => other.clone(),
    }
}

/// Tracks when a paired mobile device last polled `/v1/events` in the foreground so
/// `kira-daemon` can suppress redundant pushes for already-acked events while dispatching
/// immediately when the app is backgrounded or closed.
#[derive(Debug, Clone, Copy, Default)]
pub struct DeviceForegroundPresence {
    pub last_seen_at: i64,
    pub last_acked_seq: u64,
}

#[derive(Debug, Clone, Copy, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PushDispatchSummary {
    pub subscriptions: usize,
    pub delivered: usize,
    pub failed: usize,
    pub skipped_foreground: usize,
    pub deferred_grace: usize,
}

#[derive(Debug, Clone)]
pub struct DaemonPushEvent {
    pub seq: u64,
    pub kind: String,
    pub title: String,
    pub body: String,
    pub category: String,
    pub thread_id: Option<String>,
    pub space_id: Option<String>,
    pub chat_id: Option<String>,
    pub effect_id: Option<String>,
    pub deep_link: String,
    pub force_immediate: bool,
}

/// 24/7 persistent routine scheduler & multi-step runner.
pub struct RoutineScheduler {
    node_id: String,
    db: DaemonDb,
    vault: Arc<DaemonVault>,
    mcp: Arc<McpSupervisor>,
    http: reqwest::Client,
    push_lock: Arc<tokio::sync::Mutex<()>>,
    device_presence: Arc<std::sync::RwLock<std::collections::HashMap<String, DeviceForegroundPresence>>>,
    ollama_base_url: String,
    stale_grace_ms: i64,
    deferred_grace_ms: u64,
}

pub const PUSH_SUBSCRIPTIONS_META_KEY: &str = "push_subscriptions_v1";
pub const PUSH_NONCE_HIGHWATER_META_KEY: &str = "push_nonce_highwater_v1";

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PushSubscriptionRecord {
    pub device_id: String,
    pub relay_url: String,
    pub push_handle: String,
    pub kid: String,
    pub key_b64: String,
    pub epoch: u32,
    pub counter: u64,
    pub updated_at: i64,
    #[serde(default)]
    pub redact_lock_screen: bool,
    #[serde(default)]
    pub sound: Option<String>,
    /// Bounded history of daemon event sequence numbers already accepted by APNs/FCM for this device,
    /// exposed back on `GET /v1/events` (`pushDelivered: true`) so reopening the app after dismissing
    /// a closed-app push never fires a duplicate local notification.
    #[serde(default)]
    pub delivered_seqs: Vec<i64>,
}

impl PushSubscriptionRecord {
    pub fn record_delivered_seq(&mut self, seq: i64) {
        if seq <= 0 {
            return;
        }
        if !self.delivered_seqs.contains(&seq) {
            self.delivered_seqs.push(seq);
            if self.delivered_seqs.len() > 128 {
                let excess = self.delivered_seqs.len() - 128;
                self.delivered_seqs.drain(0..excess);
            }
        }
    }
}

pub async fn load_push_subscriptions(
    db: &DaemonDb,
) -> Result<std::collections::BTreeMap<String, PushSubscriptionRecord>, String> {
    let raw = db
        .get_meta(PUSH_SUBSCRIPTIONS_META_KEY.to_string())
        .await
        .map_err(|e| e.to_string())?;
    let parsed: std::collections::BTreeMap<String, PushSubscriptionRecord> = match raw {
        Some(text) if !text.trim().is_empty() => serde_json::from_str(&text)
            .map_err(|e| format!("corrupt push subscriptions store: {e}"))?,
        _ => return Ok(std::collections::BTreeMap::new()),
    };
    Ok(deduplicate_push_subscriptions(parsed))
}

/// Deduplicates push subscriptions by BOTH `device_id` (map key) AND `push_handle` (keeping the newest
/// `updated_at` record while preserving merged `delivered_seqs`), preventing back-to-back duplicate APNs/FCM
/// deliveries when a device re-pairs or rotates its device ID while retaining the same push handle.
pub fn deduplicate_push_subscriptions(
    subs: std::collections::BTreeMap<String, PushSubscriptionRecord>,
) -> std::collections::BTreeMap<String, PushSubscriptionRecord> {
    let mut by_handle: std::collections::HashMap<String, PushSubscriptionRecord> =
        std::collections::HashMap::new();
    for (_, rec) in subs {
        let handle = rec.push_handle.trim().to_string();
        if handle.is_empty() {
            continue;
        }
        match by_handle.entry(handle) {
            std::collections::hash_map::Entry::Vacant(e) => {
                e.insert(rec);
            }
            std::collections::hash_map::Entry::Occupied(mut e) => {
                let existing = e.get_mut();
                let mut merged_seqs = existing.delivered_seqs.clone();
                for s in &rec.delivered_seqs {
                    if !merged_seqs.contains(s) {
                        merged_seqs.push(*s);
                    }
                }
                if merged_seqs.len() > 128 {
                    let excess = merged_seqs.len() - 128;
                    merged_seqs.drain(0..excess);
                }
                if rec.updated_at >= existing.updated_at {
                    let mut newer = rec;
                    newer.delivered_seqs = merged_seqs;
                    *existing = newer;
                } else {
                    existing.delivered_seqs = merged_seqs;
                }
            }
        }
    }
    by_handle
        .into_values()
        .map(|rec| (rec.device_id.clone(), rec))
        .collect()
}

pub async fn save_push_subscriptions(
    db: &DaemonDb,
    subs: &std::collections::BTreeMap<String, PushSubscriptionRecord>,
) -> Result<(), String> {
    let deduped = deduplicate_push_subscriptions(subs.clone());
    let json_text = serde_json::to_string(&deduped).map_err(|e| e.to_string())?;
    db.upsert_meta(PUSH_SUBSCRIPTIONS_META_KEY.to_string(), json_text)
        .await
        .map_err(|e| e.to_string())
}

fn push_nonce_hw_key(kid: &str, epoch: u32) -> String {
    format!("{kid}:{epoch}")
}

pub async fn load_push_nonce_highwater(
    db: &DaemonDb,
) -> Result<std::collections::BTreeMap<String, u64>, String> {
    let raw = db
        .get_meta(PUSH_NONCE_HIGHWATER_META_KEY.to_string())
        .await
        .map_err(|e| e.to_string())?;
    match raw {
        Some(text) if !text.trim().is_empty() => serde_json::from_str(&text)
            .map_err(|e| format!("corrupt push nonce highwater store: {e}")),
        _ => Ok(std::collections::BTreeMap::new()),
    }
}

pub async fn save_push_nonce_highwater(
    db: &DaemonDb,
    hw: &std::collections::BTreeMap<String, u64>,
) -> Result<(), String> {
    let json_text = serde_json::to_string(hw).map_err(|e| e.to_string())?;
    db.upsert_meta(PUSH_NONCE_HIGHWATER_META_KEY.to_string(), json_text)
        .await
        .map_err(|e| e.to_string())
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RoutineOutcomeKind {
    Noop { summary: String },
    Action { summary: String },
    Error { summary: String },
}

/// Classifies a routine's raw output (structured JSON or plain text) into `Noop`, `Action`, or `Error`,
/// and formats a concise human-readable summary so chat cards and push notifications stay clean and quiet
/// during idle polling checks (e.g. `no_new_replies`).
pub fn classify_routine_outcome(routine_name: &str, raw_output: &str) -> RoutineOutcomeKind {
    let trimmed = raw_output.trim();
    if trimmed.is_empty() {
        return RoutineOutcomeKind::Noop {
            summary: "Checked — no output.".to_string(),
        };
    }

    // Parse full JSON or last JSON object line (in case a script logged diagnostic lines before JSON).
    let parsed_json: Option<Value> = serde_json::from_str::<Value>(trimmed).ok().or_else(|| {
        trimmed
            .lines()
            .rev()
            .find_map(|line| {
                let l = line.trim();
                if l.starts_with('{') && l.ends_with('}') {
                    serde_json::from_str::<Value>(l).ok()
                } else {
                    None
                }
            })
    });

    if let Some(Value::Object(map)) = parsed_json {
        let errors_arr = map.get("errors").and_then(Value::as_array);
        let error_count = errors_arr.map(|a| a.len()).unwrap_or(0);
        let explicit_error = map.get("error").and_then(Value::as_str).filter(|s| !s.trim().is_empty());
        let ok_flag = map.get("ok").and_then(Value::as_bool);

        if ok_flag == Some(false) || explicit_error.is_some() || error_count > 0 {
            let detail = explicit_error
                .map(ToString::to_string)
                .or_else(|| {
                    errors_arr
                        .and_then(|a| a.first())
                        .map(|first| {
                            if let Some(s) = first.as_str() {
                                s.to_string()
                            } else if let Some(obj) = first.as_object() {
                                let user = obj.get("user").and_then(Value::as_str).map(|u| format!("@{u}: ")).unwrap_or_default();
                                let msg = obj
                                    .get("error")
                                    .or_else(|| obj.get("gql_error"))
                                    .or_else(|| obj.get("message"))
                                    .map(|v| v.as_str().map(ToString::to_string).unwrap_or_else(|| v.to_string()))
                                    .unwrap_or_else(|| first.to_string());
                                format!("{user}{msg}")
                            } else {
                                first.to_string()
                            }
                        })
                })
                .unwrap_or_else(|| "Run reported errors.".to_string());
            let prefix = if error_count > 1 {
                format!("{error_count} errors: ")
            } else {
                "Error: ".to_string()
            };
            return RoutineOutcomeKind::Error {
                summary: format!("{prefix}{}", detail.chars().take(240).collect::<String>()),
            };
        }

        // Check explicit action outputs first (e.g. `replied: [...]`, `actions: [...]`, `sent: [...]`).
        if let Some(replied) = map.get("replied").and_then(Value::as_array).filter(|a| !a.is_empty()) {
            let targets: Vec<String> = replied
                .iter()
                .take(3)
                .map(|item| {
                    if let Some(u) = item
                        .get("to_user")
                        .or_else(|| item.get("user"))
                        .or_else(|| item.get("handle"))
                        .and_then(Value::as_str)
                    {
                        format!("@{}", u.trim_start_matches('@'))
                    } else if let Some(id) = item.get("to_id").and_then(Value::as_str) {
                        format!("post {id}")
                    } else {
                        "reply".to_string()
                    }
                })
                .collect();
            let extra = if replied.len() > 3 {
                format!(" +{} more", replied.len() - 3)
            } else {
                String::new()
            };
            let reply_text_hint = map
                .get("reply_text")
                .or_else(|| map.get("summary"))
                .and_then(Value::as_str)
                .map(|s| format!(" — {}", s.trim()))
                .unwrap_or_default();
            return RoutineOutcomeKind::Action {
                summary: format!(
                    "Replied to {}{extra} ({} new {}){reply_text_hint}",
                    targets.join(", "),
                    replied.len(),
                    if replied.len() == 1 { "reply" } else { "replies" }
                ),
            };
        }

        if let Some(actions) = map
            .get("actions")
            .or_else(|| map.get("sent"))
            .or_else(|| map.get("items_processed"))
            .and_then(Value::as_array)
            .filter(|a| !a.is_empty())
        {
            let custom = map
                .get("summary")
                .or_else(|| map.get("message"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string);
            return RoutineOutcomeKind::Action {
                summary: custom.unwrap_or_else(|| {
                    format!(
                        "{routine_name}: completed {} {}",
                        actions.len(),
                        if actions.len() == 1 { "action" } else { "actions" }
                    )
                }),
            };
        }

        let explicit_noop = map.get("noop").and_then(Value::as_bool) == Some(true)
            || map.get("notify").and_then(Value::as_bool) == Some(false)
            || map.get("action_taken").and_then(Value::as_bool) == Some(false);
        let status_lower = map
            .get("status")
            .and_then(Value::as_str)
            .map(|s| s.trim().to_ascii_lowercase())
            .unwrap_or_default();
        let idle_status = matches!(
            status_lower.as_str(),
            "no_new_replies"
                | "noop"
                | "no_op"
                | "idle"
                | "unchanged"
                | "nothing_to_do"
                | "no_changes"
                | "up_to_date"
                | "no_new_items"
        );
        let zero_action_signals = {
            let has_zero_counter = ["new_replies_found", "new_items", "matches", "triggered", "sent_count"]
                .iter()
                .any(|k| map.get(*k).and_then(Value::as_u64) == Some(0));
            let has_empty_list = ["replied", "actions", "sent", "items_processed"]
                .iter()
                .any(|k| map.get(*k).and_then(Value::as_array).map(|a| a.is_empty()).unwrap_or(false));
            has_zero_counter || has_empty_list
        };

        if explicit_noop || idle_status || zero_action_signals {
            let summary = map
                .get("summary")
                .or_else(|| map.get("message"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string)
                .unwrap_or_else(|| {
                    if !status_lower.is_empty() {
                        format!("No action ({})", status_lower.replace('_', " "))
                    } else {
                        "No new items".to_string()
                    }
                });
            return RoutineOutcomeKind::Noop { summary };
        }

        let human = map
            .get("summary")
            .or_else(|| map.get("message"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(ToString::to_string)
            .unwrap_or_else(|| trimmed.chars().take(400).collect());
        return RoutineOutcomeKind::Action { summary: human };
    }

    RoutineOutcomeKind::Action {
        summary: trimmed.chars().take(800).collect(),
    }
}

/// Seals a `kira-push-v1` E2EE push notification envelope wire-compatible with KMP `EncryptedPushEnvelope`
/// and iOS `KiraNotificationService` (`ChaCha20-Poly1305` IETF, 12-byte `[epoch || counter]` nonce,
/// fixed 256/512/1024 bucket padding, AAD `"kira-push-v1:" || kid || sha256(push_handle)`).
pub fn seal_kira_push_v1(
    payload: &Value,
    key_bytes: &[u8; 32],
    kid: &str,
    push_handle: &str,
    epoch: u32,
    counter: u64,
) -> Result<String, String> {
    use base64::Engine as _;
    use chacha20poly1305::aead::{Aead, KeyInit, Payload};
    use chacha20poly1305::{ChaCha20Poly1305, Nonce};

    let raw = serde_json::to_vec(payload).map_err(|e| e.to_string())?;
    let needed = raw.len() + 2;
    let bucket = [256usize, 512, 1024]
        .into_iter()
        .find(|&b| b >= needed)
        .ok_or_else(|| format!("push payload exceeds 1022 bytes ({} bytes)", raw.len()))?;
    let mut padded = vec![0u8; bucket];
    padded[0] = ((raw.len() >> 8) & 0xFF) as u8;
    padded[1] = (raw.len() & 0xFF) as u8;
    padded[2..2 + raw.len()].copy_from_slice(&raw);

    let mut nonce_bytes = [0u8; 12];
    nonce_bytes[0..4].copy_from_slice(&epoch.to_be_bytes());
    nonce_bytes[4..12].copy_from_slice(&counter.to_be_bytes());

    let mut handle_hash = Sha256::new();
    handle_hash.update(push_handle.as_bytes());
    let mut aad = Vec::with_capacity("kira-push-v1:".len() + kid.len() + 32);
    aad.extend_from_slice(b"kira-push-v1:");
    aad.extend_from_slice(kid.as_bytes());
    aad.extend_from_slice(&handle_hash.finalize());

    let cipher = ChaCha20Poly1305::new(key_bytes.into());
    let ct = cipher
        .encrypt(
            Nonce::from_slice(&nonce_bytes),
            Payload {
                msg: &padded,
                aad: &aad,
            },
        )
        .map_err(|_| "ChaCha20-Poly1305 seal failed".to_string())?;

    let mut combined = Vec::with_capacity(12 + ct.len());
    combined.extend_from_slice(&nonce_bytes);
    combined.extend_from_slice(&ct);

    let envelope = json!({
        "v": 1,
        "kid": kid,
        "epoch": epoch,
        "counter": counter,
        "sealed_b64": base64::engine::general_purpose::STANDARD.encode(combined),
    });
    let env_json = serde_json::to_vec(&envelope).map_err(|e| e.to_string())?;
    Ok(base64::engine::general_purpose::STANDARD.encode(env_json))
}

impl RoutineScheduler {
    pub fn new(
        db: DaemonDb,
        vault: Arc<DaemonVault>,
        mcp: Arc<McpSupervisor>,
        ollama_base_url: String,
    ) -> Self {
        let http = reqwest::Client::builder()
            .timeout(Duration::from_secs(90))
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .expect("reqwest rustls scheduler client");
        Self {
            node_id: "local".to_string(),
            db,
            vault,
            mcp,
            http,
            push_lock: Arc::new(tokio::sync::Mutex::new(())),
            device_presence: Arc::new(std::sync::RwLock::new(std::collections::HashMap::new())),
            ollama_base_url,
            stale_grace_ms: DEFAULT_STALE_GRACE_MS,
            deferred_grace_ms: 12_000,
        }
    }

    /// Atomically registers/updates a push subscription while holding `push_lock` so concurrent
    /// `dispatch_event_push` calls can NEVER race and reuse a ChaCha20-Poly1305 `(epoch, counter)` nonce.
    #[allow(clippy::too_many_arguments)]
    pub async fn register_push_subscription(
        &self,
        device_id: String,
        relay_url: String,
        push_handle: String,
        kid: String,
        key_b64: String,
        epoch: u32,
        redact_lock_screen: bool,
        sound: Option<String>,
    ) -> Result<usize, String> {
        let _guard = self.push_lock.lock().await;
        let mut subs = load_push_subscriptions(&self.db).await?;
        let mut hw = load_push_nonce_highwater(&self.db).await?;
        let hw_key = push_nonce_hw_key(&kid, epoch);
        let mut prev_delivered_seqs: Vec<i64> = subs
            .get(&device_id)
            .map(|s| s.delivered_seqs.clone())
            .unwrap_or_default();
        let mut prev_counter = hw.get(&hw_key).copied().unwrap_or(0);
        if let Some(existing) = subs.get(&device_id) {
            if existing.kid == kid && existing.epoch == epoch {
                prev_counter = prev_counter.max(existing.counter);
            }
        }
        let duplicate_ids: Vec<String> = subs
            .iter()
            .filter(|(id, rec)| *id != &device_id && rec.push_handle.trim() == push_handle.trim())
            .map(|(id, _)| id.clone())
            .collect();
        for dup_id in duplicate_ids {
            if let Some(removed) = subs.remove(&dup_id) {
                let rem_hw_key = push_nonce_hw_key(&removed.kid, removed.epoch);
                let rem_hw = hw.get(&rem_hw_key).copied().unwrap_or(0).max(removed.counter);
                hw.insert(rem_hw_key, rem_hw);
                if removed.kid == kid && removed.epoch == epoch {
                    prev_counter = prev_counter.max(removed.counter);
                }
                for s in removed.delivered_seqs {
                    if !prev_delivered_seqs.contains(&s) {
                        prev_delivered_seqs.push(s);
                    }
                }
            }
        }
        if prev_delivered_seqs.len() > 128 {
            let excess = prev_delivered_seqs.len() - 128;
            prev_delivered_seqs.drain(0..excess);
        }
        let updated_hw = hw.get(&hw_key).copied().unwrap_or(0).max(prev_counter);
        hw.insert(hw_key, updated_hw);
        save_push_nonce_highwater(&self.db, &hw).await?;
        subs.insert(
            device_id.clone(),
            PushSubscriptionRecord {
                device_id,
                relay_url,
                push_handle,
                kid,
                key_b64,
                epoch,
                counter: updated_hw,
                updated_at: now_unix_millis(),
                redact_lock_screen,
                sound,
                delivered_seqs: prev_delivered_seqs,
            },
        );
        save_push_subscriptions(&self.db, &subs).await?;
        Ok(subs.len())
    }

    /// Atomically unregisters a push subscription while holding `push_lock`, preserving the
    /// monotonic `(kid, epoch)` nonce high-water counter so re-registration never reuses nonces.
    pub async fn unregister_push_subscription(
        &self,
        device_id: &str,
    ) -> Result<(bool, usize), String> {
        let _guard = self.push_lock.lock().await;
        let mut subs = load_push_subscriptions(&self.db).await?;
        let removed_rec = subs.remove(device_id);
        if let Some(ref removed) = removed_rec {
            let mut hw = load_push_nonce_highwater(&self.db).await?;
            let hw_key = push_nonce_hw_key(&removed.kid, removed.epoch);
            let next_hw = hw.get(&hw_key).copied().unwrap_or(0).max(removed.counter);
            hw.insert(hw_key, next_hw);
            save_push_nonce_highwater(&self.db, &hw).await?;
        }
        save_push_subscriptions(&self.db, &subs).await?;
        Ok((removed_rec.is_some(), subs.len()))
    }

    #[cfg(test)]
    pub fn with_deferred_grace_ms(mut self, ms: u64) -> Self {
        self.deferred_grace_ms = ms;
        self
    }

    pub fn with_node_id(mut self, node_id: String) -> Self {
        if !node_id.trim().is_empty() {
            self.node_id = node_id;
        }
        self
    }

    /// Records an authenticated foreground `/v1/events` poll from `device_id` without touching SQLite.
    pub fn record_foreground_poll(&self, device_id: &str, ack_seq: u64, now_ms: i64) {
        if device_id.trim().is_empty() {
            return;
        }
        if let Ok(mut map) = self.device_presence.write() {
            let entry = map.entry(device_id.to_string()).or_default();
            entry.last_seen_at = entry.last_seen_at.max(now_ms);
            entry.last_acked_seq = entry.last_acked_seq.max(ack_seq);
        }
    }

    pub fn canonical_event_id(&self, seq: u64) -> String {
        format!("daemon:{}:{}", self.node_id, seq)
    }

    fn build_chat_deep_link(space_id: Option<&str>, chat_id: Option<&str>) -> String {
        match chat_id.map(str::trim).filter(|s| !s.is_empty()) {
            Some(cid) => match space_id.map(str::trim).filter(|s| !s.is_empty()) {
                Some(sid) => format!("kira://chat/{cid}?space={sid}"),
                None => format!("kira://chat/{cid}"),
            },
            None => "kira://home".to_string(),
        }
    }

    /// Evaluates all enabled routines at `now_ms`, persisting deterministic occurrences and executing due ones.
    pub async fn tick_at(&self, now_ms: i64) -> Result<usize, SchedulerError> {
        let routines = self
            .db
            .list_routines(true)
            .await
            .map_err(|e| SchedulerError::Db(e.to_string()))?;
        let mut executed = 0usize;

        for routine in routines {
            let last_ms = self
                .db
                .last_scheduled_for_routine(routine.routine_id.clone())
                .await
                .map_err(|e| SchedulerError::Db(e.to_string()))?;
            let is_one_shot = routine.cron_expr.trim().starts_with("once:");
            let since_ms = match last_ms {
                Some(prev) => prev,
                None if is_one_shot => 0,
                None => routine.updated_at.min(now_ms - 60_000),
            };
            let planned = match plan_due_occurrences(
                &routine.routine_id,
                &routine.cron_expr,
                &routine.timezone,
                &routine.missed_policy,
                since_ms,
                now_ms,
                self.stale_grace_ms,
            ) {
                Ok(p) => p,
                Err(err) => {
                    tracing::warn!(routine_id = %routine.routine_id, error = %err, "skipping invalid routine schedule");
                    let _ = self
                        .db
                        .record_routine_run(
                            routine.routine_id.clone(),
                            now_ms,
                            "failed".to_string(),
                            Some(err.to_string()),
                            now_ms,
                        )
                        .await;
                    continue;
                }
            };

            for item in planned {
                let status = match item.action {
                    OccurrencePlanAction::Run => "pending",
                    OccurrencePlanAction::SkipCoalesced => "skipped_coalesced",
                    OccurrencePlanAction::SkipStale => "skipped_stale",
                };
                let inserted = self
                    .db
                    .ensure_occurrence(ScheduledOccurrenceRow {
                        occurrence_id: item.occurrence_id.clone(),
                        routine_id: routine.routine_id.clone(),
                        scheduled_for_ms: item.scheduled_for_ms,
                        status: status.to_string(),
                        started_at: None,
                        finished_at: if status == "pending" {
                            None
                        } else {
                            Some(now_ms)
                        },
                        last_error: None,
                    })
                    .await
                    .map_err(|e| SchedulerError::Db(e.to_string()))?;

                if inserted && item.action == OccurrencePlanAction::Run {
                    let run_res = self.execute_occurrence(&routine, &item.occurrence_id).await;
                    if is_one_shot {
                        let mut disabled = routine.clone();
                        disabled.enabled = false;
                        disabled.updated_at = now_unix_millis();
                        match &run_res {
                            Ok(StepExecutionOutcome::Completed { .. }) => {
                                disabled.last_run_at = Some(disabled.updated_at);
                                disabled.last_status = Some("completed".to_string());
                                disabled.last_error = None;
                            }
                            Ok(StepExecutionOutcome::AwaitingApproval { .. }) => {
                                disabled.last_run_at = Some(disabled.updated_at);
                                disabled.last_status = Some("awaiting_approval".to_string());
                                disabled.last_error = None;
                            }
                            Err(err) => {
                                disabled.last_run_at = Some(disabled.updated_at);
                                disabled.last_status = Some("failed".to_string());
                                disabled.last_error = Some(err.to_string());
                            }
                        }
                        let _ = self.db.upsert_routine(disabled).await;
                    }
                    executed += 1;
                }
            }
        }
        Ok(executed)
    }

    /// Executes (or resumes from checkpoints) a routine occurrence, enforcing hard HITL pause on consequential/tainted writes.
    pub async fn execute_occurrence(
        &self,
        routine: &RoutineRow,
        occurrence_id: &str,
    ) -> Result<StepExecutionOutcome, SchedulerError> {
        let steps: Vec<RoutineStep> = match serde_json::from_str(&routine.steps_json) {
            Ok(s) => s,
            Err(e) => {
                let err = SchedulerError::InvalidSteps(e.to_string());
                let failed_at = now_unix_millis();
                let _ = self
                    .db
                    .update_occurrence_status(
                        occurrence_id.to_string(),
                        "failed".to_string(),
                        None,
                        Some(failed_at),
                        Some(err.to_string()),
                    )
                    .await;
                let _ = self
                    .db
                    .record_routine_run(
                        routine.routine_id.clone(),
                        failed_at,
                        "failed".to_string(),
                        Some(err.to_string()),
                        failed_at,
                    )
                    .await;
                let ev_seq = self
                    .db
                    .append_event(
                        "routine.failed",
                        Some(occurrence_id.to_string()),
                        routine.origin_chat_id.clone(),
                        json!({
                            "routine_id": routine.routine_id,
                            "routine_name": routine.name,
                            "space_id": routine.space_id,
                            "origin_chat_id": routine.origin_chat_id,
                            "occurrence_id": occurrence_id,
                            "finished_at": failed_at,
                            "notify": true,
                            "error": err.to_string(),
                        })
                        .to_string(),
                    )
                    .await
                    .map(|row| row.seq.max(0) as u64)
                    .unwrap_or(0);
                let deep_link = Self::build_chat_deep_link(
                    Some(routine.space_id.as_str()),
                    routine.origin_chat_id.as_deref(),
                );
                let _ = self
                    .dispatch_event_push(DaemonPushEvent {
                        seq: ev_seq,
                        kind: "routine_failed".to_string(),
                        title: format!("{} (failed)", routine.name),
                        body: err.to_string(),
                        category: "KIRA_GENERAL".to_string(),
                        thread_id: Some(routine.routine_id.clone()),
                        space_id: Some(routine.space_id.clone()),
                        chat_id: routine.origin_chat_id.clone(),
                        effect_id: None,
                        deep_link,
                        force_immediate: false,
                    })
                    .await;
                return Err(err);
            }
        };

        let started = now_unix_millis();
        self.db
            .update_occurrence_status(
                occurrence_id.to_string(),
                "running".to_string(),
                Some(started),
                None,
                None,
            )
            .await
            .map_err(|e| SchedulerError::Db(e.to_string()))?;

        let checkpoints = self
            .db
            .list_checkpoints(occurrence_id.to_string())
            .await
            .map_err(|e| SchedulerError::Db(e.to_string()))?;

        let mut prev_output = checkpoints
            .last()
            .map(|c| c.output_text.clone())
            .unwrap_or_default();
        let mut tainted = checkpoints.iter().any(|c| c.tainted);
        let start_step = checkpoints
            .last()
            .map(|c| (c.step_index + 1) as usize)
            .unwrap_or(0);

        for (idx, step) in steps.iter().enumerate().skip(start_step) {
            let is_write_kind = matches!(step.kind.as_str(), "mcp_write" | "webhook");
            // When untrusted external data has tainted the routine pipeline, scripts as well as writes
            // must pause for explicit human approval before executing.
            let requires_hitl = is_write_kind
                || step.consequential
                || (tainted && !matches!(step.kind.as_str(), "template" | "llm" | "http_fetch"));

            if requires_hitl {
                let effect_id = format!("eff_{}", random_hex(12));
                let substituted_args = substitute_prev_json(&step.arguments, &prev_output);
                let target = match (&step.server_id, &step.tool_name) {
                    (Some(s), Some(t)) => format!("{s}/{t}"),
                    _ => step.kind.clone(),
                };
                let payload = json!({
                    "routine_id": routine.routine_id,
                    "occurrence_id": occurrence_id,
                    "step_index": idx,
                    "kind": step.kind,
                    "server_id": step.server_id,
                    "tool_name": step.tool_name,
                    "arguments": substituted_args,
                    "prompt": substitute_prev(&step.prompt, &prev_output),
                    "tainted": tainted,
                });
                let now = now_unix_millis();
                self.db
                    .create_effect(DaemonEffectRow {
                        effect_id: effect_id.clone(),
                        occurrence_id: Some(occurrence_id.to_string()),
                        kind: if step.kind == "mcp_write" {
                            "mcp.call".to_string()
                        } else {
                            step.kind.clone()
                        },
                        target: target.clone(),
                        payload_json: payload.to_string(),
                        expected_tool_digest: step.expected_tool_digest.clone(),
                        status: "pending_approval".to_string(),
                        decision_by: None,
                        decision_sig_hex: None,
                        result_json: None,
                        last_error: None,
                        created_at: now,
                        updated_at: now,
                    })
                    .await
                    .map_err(|e| SchedulerError::Db(e.to_string()))?;

                self.db
                    .update_occurrence_status(
                        occurrence_id.to_string(),
                        "awaiting_approval".to_string(),
                        None,
                        None,
                        None,
                    )
                    .await
                    .map_err(|e| SchedulerError::Db(e.to_string()))?;

                let ev_seq = self
                    .db
                    .append_event(
                        "approval.requested",
                        Some(occurrence_id.to_string()),
                        routine.origin_chat_id.clone(),
                        json!({
                            "effect_id": effect_id,
                            "routine_id": routine.routine_id,
                            "routine_name": routine.name,
                            "space_id": routine.space_id,
                            "origin_chat_id": routine.origin_chat_id,
                            "occurrence_id": occurrence_id,
                            "step_index": idx,
                            "target": target,
                            "tainted": tainted,
                            "notify": true,
                        })
                        .to_string(),
                    )
                    .await
                    .map(|row| row.seq.max(0) as u64)
                    .unwrap_or(0);

                let _ = self
                    .db
                    .record_routine_run(
                        routine.routine_id.clone(),
                        now,
                        "awaiting_approval".to_string(),
                        None,
                        now,
                    )
                    .await;

                let _ = self
                    .dispatch_event_push(DaemonPushEvent {
                        seq: ev_seq,
                        kind: "approval".to_string(),
                        title: format!("Approval needed: {}", routine.name),
                        body: format!("Action {} is waiting for your approval.", target),
                        category: "KIRA_HITL_APPROVAL".to_string(),
                        thread_id: Some(routine.routine_id.clone()),
                        space_id: Some(routine.space_id.clone()),
                        chat_id: routine.origin_chat_id.clone(),
                        effect_id: Some(effect_id.clone()),
                        deep_link: "kira://inbox".to_string(),
                        force_immediate: false,
                    })
                    .await;

                return Ok(StepExecutionOutcome::AwaitingApproval {
                    effect_id,
                    step_index: idx,
                });
            }

            let step_res = match step.kind.as_str() {
                "template" => Ok((substitute_prev(&step.prompt, &prev_output), tainted)),
                "http_fetch" => {
                    let raw_url = step
                        .url
                        .as_deref()
                        .or_else(|| step.arguments.get("url").and_then(Value::as_str))
                        .ok_or_else(|| {
                            SchedulerError::InvalidSteps("http_fetch requires url".into())
                        })?;
                    let target_url = substitute_prev(raw_url, &prev_output);
                    let json_path = step
                        .json_path
                        .as_deref()
                        .or_else(|| step.arguments.get("json_path").and_then(Value::as_str));
                    let raw_json = step.raw_json
                        || step.arguments.get("raw_json").and_then(Value::as_bool).unwrap_or(false);
                    self.run_http_fetch_step(&target_url, json_path, raw_json)
                        .await
                        .map(|out| (out, true))
                }
                "script" => {
                    let script_id = step
                        .script_id
                        .as_deref()
                        .or_else(|| step.arguments.get("script_id").and_then(Value::as_str))
                        .ok_or_else(|| {
                            SchedulerError::InvalidSteps("script step requires script_id".into())
                        })?;
                    let args = substitute_prev_json(&step.arguments, &prev_output);
                    let res = crate::server::run_saved_script_on_db(&self.db, script_id, &args, 30)
                        .await
                        .map_err(|(_, _, msg)| SchedulerError::Execution(msg))?;
                    let exit_code = res.get("exitCode").and_then(Value::as_i64).unwrap_or(-1);
                    let stdout = res.get("stdout").and_then(Value::as_str).unwrap_or("").trim().to_string();
                    let stderr = res.get("stderr").and_then(Value::as_str).unwrap_or("").trim().to_string();
                    if exit_code != 0 {
                        Err(SchedulerError::Execution(format!(
                            "script '{script_id}' exited with {exit_code}: {stderr}"
                        )))
                    } else {
                        Ok((if stdout.is_empty() { res.to_string() } else { stdout }, true))
                    }
                }
                "mcp_read" => {
                    let server_id = step.server_id.as_deref().ok_or_else(|| {
                        SchedulerError::InvalidSteps("mcp_read requires server_id".into())
                    })?;
                    let tool_name = step.tool_name.as_deref().ok_or_else(|| {
                        SchedulerError::InvalidSteps("mcp_read requires tool_name".into())
                    })?;
                    let args = substitute_prev_json(&step.arguments, &prev_output);
                    match self
                        .mcp
                        .call_tool(
                            server_id,
                            tool_name,
                            args,
                            step.expected_tool_digest.as_deref(),
                        )
                        .await
                    {
                        Ok(resp) if !resp.is_error => Ok((resp.text, true)),
                        Ok(resp) => Err(SchedulerError::Execution(format!(
                            "mcp_read error: {}",
                            resp.text
                        ))),
                        Err(e) => Err(SchedulerError::Execution(e.to_string())),
                    }
                }
                "llm" => {
                    let prompt = substitute_prev(&step.prompt, &prev_output);
                    self.run_llm_step(step, &prompt)
                        .await
                        .map(|out| (out, tainted))
                }
                other => Err(SchedulerError::InvalidSteps(format!(
                    "unsupported routine step kind '{other}'"
                ))),
            };

            match step_res {
                Ok((output, now_tainted)) => {
                    prev_output = output.clone();
                    tainted = now_tainted;
                    self.db
                        .upsert_checkpoint(RoutineCheckpointRow {
                            occurrence_id: occurrence_id.to_string(),
                            step_index: idx as i64,
                            output_text: output,
                            tainted,
                            updated_at: now_unix_millis(),
                        })
                        .await
                        .map_err(|e| SchedulerError::Db(e.to_string()))?;
                }
                Err(err) => {
                    let failed_at = now_unix_millis();
                    self.db
                        .update_occurrence_status(
                            occurrence_id.to_string(),
                            "failed".to_string(),
                            None,
                            Some(failed_at),
                            Some(err.to_string()),
                        )
                        .await
                        .map_err(|e| SchedulerError::Db(e.to_string()))?;
                    let _ = self
                        .db
                        .record_routine_run(
                            routine.routine_id.clone(),
                            failed_at,
                            "failed".to_string(),
                            Some(err.to_string()),
                            failed_at,
                        )
                        .await;
                    let ev_seq = self
                        .db
                        .append_event(
                            "routine.failed",
                            Some(occurrence_id.to_string()),
                            routine.origin_chat_id.clone(),
                            json!({
                                "routine_id": routine.routine_id,
                                "routine_name": routine.name,
                                "space_id": routine.space_id,
                                "origin_chat_id": routine.origin_chat_id,
                                "occurrence_id": occurrence_id,
                                "finished_at": failed_at,
                                "notify": true,
                                "error": err.to_string(),
                            })
                            .to_string(),
                        )
                        .await
                        .map(|row| row.seq.max(0) as u64)
                        .unwrap_or(0);
                    let deep_link = Self::build_chat_deep_link(
                        Some(routine.space_id.as_str()),
                        routine.origin_chat_id.as_deref(),
                    );
                    let _ = self
                        .dispatch_event_push(DaemonPushEvent {
                            seq: ev_seq,
                            kind: "routine_failed".to_string(),
                            title: format!("{} (failed)", routine.name),
                            body: err.to_string(),
                            category: "KIRA_GENERAL".to_string(),
                            thread_id: Some(routine.routine_id.clone()),
                            space_id: Some(routine.space_id.clone()),
                            chat_id: routine.origin_chat_id.clone(),
                            effect_id: None,
                            deep_link,
                            force_immediate: false,
                        })
                        .await;
                    return Err(err);
                }
            }
        }

        let finished_at = now_unix_millis();
        let outcome = classify_routine_outcome(&routine.name, &prev_output);
        let notify_policy = routine.notify_policy.trim().to_ascii_lowercase();
        let (is_noop, is_action, is_outcome_error, human_summary) = match outcome {
            RoutineOutcomeKind::Noop { summary } => (true, false, false, summary),
            RoutineOutcomeKind::Action { summary } => (false, true, false, summary),
            RoutineOutcomeKind::Error { summary } => (false, false, true, summary),
        };
        let should_notify = match notify_policy.as_str() {
            "errors_only" => is_outcome_error,
            "action_or_error" => !is_noop,
            _ => true, // "every_run"
        };

        let occ_status = if is_outcome_error {
            "failed"
        } else if is_noop && !should_notify {
            "noop"
        } else {
            "completed"
        };
        self.db
            .update_occurrence_status(
                occurrence_id.to_string(),
                occ_status.to_string(),
                None,
                Some(finished_at),
                if is_outcome_error {
                    Some(human_summary.clone())
                } else {
                    None
                },
            )
            .await
            .map_err(|e| SchedulerError::Db(e.to_string()))?;
        let _ = self
            .db
            .record_routine_run_detailed(
                routine.routine_id.clone(),
                finished_at,
                occ_status.to_string(),
                if is_outcome_error {
                    Some(human_summary.clone())
                } else {
                    None
                },
                finished_at,
                is_noop,
                is_action,
                Some(human_summary.clone()),
            )
            .await;

        // Quiet no-op check: dashboard counters & last_noop_summary updated above, ZERO chat cards & ZERO pushes!
        if !should_notify {
            tracing::debug!(
                routine_id = %routine.routine_id,
                routine_name = %routine.name,
                notify_policy = %notify_policy,
                summary = %human_summary,
                "suppressed no-op routine notification and chat card"
            );
            return Ok(StepExecutionOutcome::Completed {
                final_output: prev_output,
            });
        }

        let raw_preview: String = prev_output.chars().take(1_500).collect();
        let clean_preview = if human_summary.trim().is_empty() {
            raw_preview.clone()
        } else {
            human_summary.clone()
        };
        let event_kind = if is_outcome_error {
            "routine.failed"
        } else {
            "routine.completed"
        };
        let ev_seq = self
            .db
            .append_event(
                event_kind,
                Some(occurrence_id.to_string()),
                routine.origin_chat_id.clone(),
                json!({
                    "routine_id": routine.routine_id,
                    "routine_name": routine.name,
                    "space_id": routine.space_id,
                    "origin_chat_id": routine.origin_chat_id,
                    "occurrence_id": occurrence_id,
                    "finished_at": finished_at,
                    "notify": true,
                    "outcome_kind": if is_outcome_error { "error" } else if is_noop { "noop" } else { "action" },
                    "output_preview": clean_preview,
                    "raw_output": raw_preview,
                    "error": if is_outcome_error { Some(clean_preview.clone()) } else { None },
                })
                .to_string(),
            )
            .await
            .map(|row| row.seq.max(0) as u64)
            .unwrap_or(0);

        let deep_link = Self::build_chat_deep_link(
            Some(routine.space_id.as_str()),
            routine.origin_chat_id.as_deref(),
        );
        let push_title = if is_outcome_error {
            format!("{} (error)", routine.name)
        } else {
            routine.name.clone()
        };
        let _ = self
            .dispatch_event_push(DaemonPushEvent {
                seq: ev_seq,
                kind: if is_outcome_error {
                    "routine_failed".to_string()
                } else {
                    "routine".to_string()
                },
                title: push_title,
                body: if clean_preview.trim().is_empty() {
                    "Scheduled task completed.".to_string()
                } else {
                    clean_preview.trim().to_string()
                },
                category: "KIRA_GENERAL".to_string(),
                thread_id: Some(routine.routine_id.clone()),
                space_id: Some(routine.space_id.clone()),
                chat_id: routine.origin_chat_id.clone(),
                effect_id: None,
                deep_link,
                force_immediate: false,
            })
            .await;

        Ok(StepExecutionOutcome::Completed {
            final_output: prev_output,
        })
    }

    pub async fn dispatch_event_push(&self, ev: DaemonPushEvent) -> PushDispatchSummary {
        let mut summary = PushDispatchSummary::default();
        let now_ms = now_unix_millis();
        let mut deferred_devices: Vec<String> = Vec::new();
        {
            let _guard = self.push_lock.lock().await;
            let Ok(mut subs) = load_push_subscriptions(&self.db).await else {
                return summary;
            };
            if subs.is_empty() {
                return summary;
            }
            let Ok(mut hw) = load_push_nonce_highwater(&self.db).await else {
                tracing::error!("failed to load push nonce highwater; aborting push dispatch fail-closed");
                return summary;
            };
            summary.subscriptions = subs.len();
            let device_ids: Vec<String> = subs.keys().cloned().collect();
            let mut delivered_dirty = false;
            for device_id in device_ids {
                let already_delivered = subs
                    .get(&device_id)
                    .map(|sub| ev.seq > 0 && sub.delivered_seqs.contains(&(ev.seq as i64)))
                    .unwrap_or(true);
                if already_delivered {
                    summary.skipped_foreground += 1;
                    continue;
                }
                if !ev.force_immediate && ev.seq > 0 {
                    let presence = self
                        .device_presence
                        .read()
                        .ok()
                        .and_then(|m| m.get(&device_id).copied())
                        .unwrap_or_default();
                    if presence.last_acked_seq >= ev.seq {
                        summary.skipped_foreground += 1;
                        continue;
                    }
                    if presence.last_seen_at > 0 && now_ms.saturating_sub(presence.last_seen_at) < 20_000 {
                        deferred_devices.push(device_id.clone());
                        summary.deferred_grace += 1;
                        continue;
                    }
                }
                match send_single_push(&self.db, &self.node_id, &mut subs, &mut hw, &device_id, &ev, now_ms).await {
                    Ok(true) => {
                        if let Some(sub) = subs.get_mut(&device_id) {
                            sub.record_delivered_seq(ev.seq as i64);
                        }
                        delivered_dirty = true;
                        summary.delivered += 1;
                    }
                    Ok(false) => {}
                    Err(err) => {
                        summary.failed += 1;
                        tracing::warn!(device_id = %device_id, error = %err, "E2EE push relay delivery failed");
                    }
                }
            }
            if delivered_dirty {
                let _ = save_push_subscriptions(&self.db, &subs).await;
            }
        }
        tracing::info!(
            seq = ev.seq,
            kind = %ev.kind,
            subscriptions = summary.subscriptions,
            delivered = summary.delivered,
            failed = summary.failed,
            skipped_foreground = summary.skipped_foreground,
            deferred_grace = summary.deferred_grace,
            "push dispatch completed"
        );

        // For devices that polled very recently (<20s), wait a grace window covering one foreground
        // poll cycle (default 12s) so an actively open client acks `ev.seq` without racing an APNs push.
        if !deferred_devices.is_empty() {
            let db = self.db.clone();
            let push_lock = self.push_lock.clone();
            let presence_map = self.device_presence.clone();
            let node_id = self.node_id.clone();
            let deferred_ev = ev.clone();
            let grace_ms = self.deferred_grace_ms;
            tokio::spawn(async move {
                tokio::time::sleep(Duration::from_millis(grace_ms)).await;
                let _guard = push_lock.lock().await;
                let Ok(mut subs) = load_push_subscriptions(&db).await else {
                    return;
                };
                let Ok(mut hw) = load_push_nonce_highwater(&db).await else {
                    tracing::error!("failed to load push nonce highwater; aborting deferred push fail-closed");
                    return;
                };
                let mut delivered_dirty = false;
                let send_ms = now_unix_millis();
                for device_id in deferred_devices {
                    let acked = presence_map
                        .read()
                        .ok()
                        .and_then(|m| m.get(&device_id).copied())
                        .map(|p| deferred_ev.seq > 0 && p.last_acked_seq >= deferred_ev.seq)
                        .unwrap_or(false);
                    if acked {
                        continue;
                    }
                    let should_send = subs
                        .get(&device_id)
                        .map(|sub| !(deferred_ev.seq > 0 && sub.delivered_seqs.contains(&(deferred_ev.seq as i64))))
                        .unwrap_or(false);
                    if !should_send {
                        continue;
                    }
                    match send_single_push(&db, &node_id, &mut subs, &mut hw, &device_id, &deferred_ev, send_ms).await {
                        Ok(true) => {
                            if let Some(sub) = subs.get_mut(&device_id) {
                                sub.record_delivered_seq(deferred_ev.seq as i64);
                            }
                            delivered_dirty = true;
                            tracing::info!(device_id = %device_id, seq = deferred_ev.seq, "deferred E2EE push relay delivered");
                        }
                        Ok(false) => {}
                        Err(err) => {
                            tracing::warn!(device_id = %device_id, error = %err, "deferred E2EE push relay delivery failed");
                        }
                    }
                }
                if delivered_dirty {
                    let _ = save_push_subscriptions(&db, &subs).await;
                }
            });
        }
        summary
    }

    async fn run_http_fetch_step(
        &self,
        raw_url: &str,
        json_path: Option<&str>,
        raw_json: bool,
    ) -> Result<String, SchedulerError> {
        let parsed = validate_http_fetch_url_static(raw_url)
            .map_err(|e| SchedulerError::Execution(e.to_string()))?;
        let host_raw = parsed.host_str().unwrap_or_default().to_string();
        let canonical = kira_cdp::ssrf_proxy::canonical_host(&host_raw);
        let port = parsed.port_or_known_default().unwrap_or(443);
        // Resolve DNS up front using canonical_host (handles bracketed IPv6 literals) and enforce
        // that every resolved address is publicly routable (SSRF guard).
        let addrs: Vec<std::net::SocketAddr> = tokio::net::lookup_host((canonical.as_str(), port))
            .await
            .map_err(|e| SchedulerError::Execution(format!("http_fetch DNS lookup failed for '{canonical}': {e}")))?
            .collect();
        if addrs.is_empty() {
            return Err(SchedulerError::Execution(format!("http_fetch DNS returned no addresses for '{canonical}'")));
        }
        for addr in &addrs {
            if !is_public_ip(addr.ip()) {
                return Err(SchedulerError::Execution(format!(
                    "blocked non-public resolved IP {} for host '{}'",
                    addr.ip(),
                    canonical
                )));
            }
        }
        // Pin the validated resolved IP to eliminate DNS rebinding TOCTOU between check and connect.
        let pinned_client = reqwest::Client::builder()
            .timeout(Duration::from_secs(30))
            .redirect(reqwest::redirect::Policy::none())
            .resolve(&host_raw, addrs[0])
            .build()
            .map_err(|e| SchedulerError::Execution(format!("http_fetch client build: {e}")))?;
        let mut resp = pinned_client
            .get(parsed)
            .header("user-agent", "kira-daemon/0.2")
            .send()
            .await
            .map_err(|e| SchedulerError::Execution(format!("http_fetch failed: {e}")))?;
        if resp.status().is_redirection() {
            return Err(SchedulerError::Execution(format!(
                "http_fetch blocked redirect HTTP {} for SSRF safety",
                resp.status()
            )));
        }
        if !resp.status().is_success() {
            return Err(SchedulerError::Execution(format!("http_fetch HTTP {}", resp.status())));
        }
        // Stream-bound response reads so an adversarial upstream cannot OOM the daemon.
        const MAX_HTTP_FETCH_BODY_BYTES: usize = 1024 * 1024; // 1 MiB
        let mut body_bytes = Vec::new();
        while let Some(chunk) = resp
            .chunk()
            .await
            .map_err(|e| SchedulerError::Execution(format!("http_fetch body: {e}")))?
        {
            let remaining = MAX_HTTP_FETCH_BODY_BYTES.saturating_sub(body_bytes.len());
            if remaining == 0 {
                break;
            }
            let take = chunk.len().min(remaining);
            body_bytes.extend_from_slice(&chunk[..take]);
            if body_bytes.len() >= MAX_HTTP_FETCH_BODY_BYTES {
                break;
            }
        }
        let text = String::from_utf8_lossy(&body_bytes);
        let formatted = format_http_fetch_output(&text, json_path, raw_json);
        Ok(formatted.chars().take(8_192).collect())
    }

    async fn llm_client_for_base(
        &self,
        base_url: &str,
        allow_localhost: bool,
    ) -> Result<(reqwest::Client, String), SchedulerError> {
        let (parsed, pinned) = resolve_and_validate_llm_base_url(base_url, allow_localhost)
            .await
            .map_err(SchedulerError::Execution)?;
        let client = if let Some((host, addr)) = pinned {
            reqwest::Client::builder()
                .timeout(Duration::from_secs(90))
                .redirect(reqwest::redirect::Policy::none())
                .resolve(&host, addr)
                .build()
                .map_err(|e| SchedulerError::Execution(format!("llm client build: {e}")))?
        } else {
            self.http.clone()
        };
        Ok((client, parsed.as_str().trim_end_matches('/').to_string()))
    }

    async fn run_llm_step(&self, step: &RoutineStep, prompt: &str) -> Result<String, SchedulerError> {
        let provider = step.provider.as_deref().unwrap_or("ollama");
        let model = step.model.as_deref().unwrap_or("llama3.2");

        if provider.eq_ignore_ascii_case("ollama") {
            let raw_base = step
                .base_url
                .as_deref()
                .unwrap_or(&self.ollama_base_url);
            let (client, base) = self.llm_client_for_base(raw_base, true).await?;
            let url = format!("{base}/api/chat");
            let resp = client
                .post(&url)
                .json(&json!({
                    "model": model,
                    "stream": false,
                    "messages": [{ "role": "user", "content": prompt }]
                }))
                .send()
                .await
                .map_err(|e| SchedulerError::Execution(format!("ollama request failed: {e}")))?;
            if !resp.status().is_success() {
                return Err(SchedulerError::Execution(format!(
                    "ollama HTTP {}",
                    resp.status()
                )));
            }
            let body: Value = resp
                .json()
                .await
                .map_err(|e| SchedulerError::Execution(format!("ollama JSON: {e}")))?;
            return Ok(body
                .get("message")
                .and_then(|m| m.get("content"))
                .and_then(|c| c.as_str())
                .unwrap_or_default()
                .to_string());
        }

        // BYOK provider via encrypted `daemon_vault` grant.
        let grant = self
            .db
            .find_active_vault_grant("byok".to_string(), provider.to_string(), now_unix_millis())
            .await
            .map_err(|e| SchedulerError::Db(e.to_string()))?
            .ok_or_else(|| {
                SchedulerError::Execution(format!(
                    "no active vaulted BYOK grant for provider '{provider}'"
                ))
            })?;
        let key_bytes = self
            .vault
            .open_grant(&grant.grant_id, &grant.scope, &grant.sealed())
            .map_err(|e| SchedulerError::Execution(format!("vault open failed: {e}")))?;
        let api_key = String::from_utf8_lossy(&key_bytes).trim().to_string();

        if provider.eq_ignore_ascii_case("gemini") {
            let raw_base = step
                .base_url
                .as_deref()
                .unwrap_or("https://generativelanguage.googleapis.com");
            let (client, base) = self.llm_client_for_base(raw_base, cfg!(test)).await?;
            let model_path = if model.starts_with("models/") {
                model.to_string()
            } else {
                format!("models/{model}")
            };
            let resp = client
                .post(format!("{base}/v1beta/{model_path}:generateContent"))
                .header("x-goog-api-key", api_key)
                .json(&json!({
                    "contents": [{ "role": "user", "parts": [{ "text": prompt }] }]
                }))
                .send()
                .await
                .map_err(|e| SchedulerError::Execution(format!("gemini request failed: {e}")))?;
            if !resp.status().is_success() {
                return Err(SchedulerError::Execution(format!(
                    "gemini HTTP {}",
                    resp.status()
                )));
            }
            let body: Value = resp
                .json()
                .await
                .map_err(|e| SchedulerError::Execution(format!("gemini JSON: {e}")))?;
            let text = body
                .get("candidates")
                .and_then(|c| c.as_array())
                .and_then(|arr| arr.first())
                .and_then(|c| c.get("content"))
                .and_then(|c| c.get("parts"))
                .and_then(|p| p.as_array())
                .map(|parts| {
                    parts
                        .iter()
                        .filter_map(|p| p.get("text").and_then(|t| t.as_str()))
                        .collect::<Vec<_>>()
                        .join("")
                })
                .unwrap_or_default();
            return Ok(text);
        }

        if provider.eq_ignore_ascii_case("anthropic") {
            let raw_base = step
                .base_url
                .as_deref()
                .unwrap_or("https://api.anthropic.com");
            let (client, base) = self.llm_client_for_base(raw_base, cfg!(test)).await?;
            let resp = client
                .post(format!("{base}/v1/messages"))
                .header("x-api-key", api_key)
                .header("anthropic-version", "2023-06-01")
                .json(&json!({
                    "model": model,
                    "max_tokens": 1024,
                    "messages": [{ "role": "user", "content": prompt }]
                }))
                .send()
                .await
                .map_err(|e| SchedulerError::Execution(format!("anthropic request failed: {e}")))?;
            if !resp.status().is_success() {
                return Err(SchedulerError::Execution(format!(
                    "anthropic HTTP {}",
                    resp.status()
                )));
            }
            let body: Value = resp
                .json()
                .await
                .map_err(|e| SchedulerError::Execution(format!("anthropic JSON: {e}")))?;
            let text = body
                .get("content")
                .and_then(|c| c.as_array())
                .and_then(|arr| arr.first())
                .and_then(|b| b.get("text"))
                .and_then(|t| t.as_str())
                .unwrap_or_default();
            return Ok(text.to_string());
        }

        // OpenAI / OpenAI-compatible chat completions endpoint.
        let raw_base = step
            .base_url
            .as_deref()
            .unwrap_or("https://api.openai.com/v1");
        let (client, base) = self.llm_client_for_base(raw_base, cfg!(test)).await?;
        let resp = client
            .post(format!("{base}/chat/completions"))
            .bearer_auth(api_key)
            .json(&json!({
                "model": model,
                "messages": [{ "role": "user", "content": prompt }]
            }))
            .send()
            .await
            .map_err(|e| SchedulerError::Execution(format!("openai request failed: {e}")))?;
        if !resp.status().is_success() {
            return Err(SchedulerError::Execution(format!(
                "openai HTTP {}",
                resp.status()
            )));
        }
        let body: Value = resp
            .json()
            .await
            .map_err(|e| SchedulerError::Execution(format!("openai JSON: {e}")))?;
        let text = body
            .get("choices")
            .and_then(|c| c.as_array())
            .and_then(|arr| arr.first())
            .and_then(|ch| ch.get("message"))
            .and_then(|m| m.get("content"))
            .and_then(|c| c.as_str())
            .unwrap_or_default();
        Ok(text.to_string())
    }

    /// Spawns the 24/7 background ticker loop checking due routines every 2 seconds so one-shot timers fire on time.
    pub fn spawn_background(self: Arc<Self>) -> tokio::task::JoinHandle<()> {
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_secs(2));
            interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
            loop {
                interval.tick().await;
                if let Err(err) = self.tick_at(now_unix_millis()).await {
                    tracing::warn!(error = %err, "scheduler tick error");
                }
            }
        })
    }
}

/// Formats JSON responses from `http_fetch` steps into clean, human-readable text (avoiding raw
/// minified JSON dumps that break BiDi rendering in Arabic chat bubbles), unless `raw_json` is true.
pub fn format_http_fetch_output(raw: &str, json_path: Option<&str>, raw_json: bool) -> String {
    let trimmed = raw.trim();
    if raw_json || trimmed.is_empty() {
        return trimmed.to_string();
    }
    let Ok(val) = serde_json::from_str::<Value>(trimmed) else {
        return trimmed.to_string();
    };
    if let Some(path) = json_path.map(str::trim).filter(|p| !p.is_empty()) {
        if let Some(selected) = select_json_path(&val, path) {
            return match selected {
                Value::String(s) => s.clone(),
                Value::Number(n) => n.to_string(),
                Value::Bool(b) => b.to_string(),
                other => serde_json::to_string_pretty(other).unwrap_or_else(|_| other.to_string()),
            };
        }
    }
    // Common Coinbase / spot-price envelope: `{"data":{"amount":"44788.24","base":"BTC","currency":"USD"}}`.
    let candidate = val.get("data").filter(|d| d.is_object()).unwrap_or(&val);
    if let Some(obj) = candidate.as_object() {
        if let (Some(amount), Some(currency)) = (
            obj.get("amount").and_then(|v| v.as_str().map(str::to_string).or_else(|| v.as_f64().map(|f| format!("{f:.2}")))),
            obj.get("currency").and_then(Value::as_str),
        ) {
            let formatted_amount = format_thousands(&amount);
            let sym = match currency.to_ascii_uppercase().as_str() {
                "USD" => "$",
                "EUR" => "€",
                "GBP" => "£",
                _ => "",
            };
            let base = obj.get("base").and_then(Value::as_str);
            return match base {
                Some(b) if !sym.is_empty() => format!("{b}/{currency}: {sym}{formatted_amount}"),
                Some(b) => format!("{b}/{currency}: {formatted_amount} {currency}"),
                None if !sym.is_empty() => format!("{sym}{formatted_amount} {currency}"),
                None => format!("{formatted_amount} {currency}"),
            };
        }
        // Flat or shallow key-value JSON object -> clean bullet lines instead of raw punctuation JSON.
        if !obj.is_empty() && obj.len() <= 8 && obj.values().all(|v| v.is_string() || v.is_number() || v.is_boolean()) {
            let mut lines = Vec::with_capacity(obj.len());
            for (k, v) in obj {
                let v_str = match v {
                    Value::String(s) => s.clone(),
                    other => other.to_string(),
                };
                lines.push(format!("{k}: {v_str}"));
            }
            return lines.join("\n");
        }
    }
    serde_json::to_string_pretty(&val).unwrap_or_else(|_| trimmed.to_string())
}

fn select_json_path<'a>(root: &'a Value, path: &str) -> Option<&'a Value> {
    let mut cur = root;
    for part in path.trim_start_matches("$.").split('.').filter(|s| !s.is_empty()) {
        if let Ok(idx) = part.parse::<usize>() {
            cur = cur.get(idx)?;
        } else {
            cur = cur.get(part)?;
        }
    }
    Some(cur)
}

fn format_thousands(num_str: &str) -> String {
    let trimmed = num_str.trim();
    let (neg, rest) = if let Some(r) = trimmed.strip_prefix('-') {
        ("-", r)
    } else {
        ("", trimmed)
    };
    let (int_part, frac_part) = match rest.split_once('.') {
        Some((i, f)) => (i, Some(f)),
        None => (rest, None),
    };
    if !int_part.chars().all(|c| c.is_ascii_digit()) || int_part.len() <= 3 {
        return trimmed.to_string();
    }
    let mut out = String::with_capacity(trimmed.len() + 4);
    out.push_str(neg);
    for (idx, ch) in int_part.chars().enumerate() {
        if idx > 0 && (int_part.len() - idx) % 3 == 0 {
            out.push(',');
        }
        out.push(ch);
    }
    if let Some(f) = frac_part {
        out.push('.');
        out.push_str(f);
    }
    out
}

async fn send_single_push(
    db: &DaemonDb,
    node_id: &str,
    subs: &mut std::collections::BTreeMap<String, PushSubscriptionRecord>,
    hw: &mut std::collections::BTreeMap<String, u64>,
    device_id: &str,
    ev: &DaemonPushEvent,
    now_ms: i64,
) -> Result<bool, String> {
    use base64::Engine as _;

    let (relay_url_raw, key_b64) = {
        let Some(sub) = subs.get(device_id) else {
            return Ok(false);
        };
        (sub.relay_url.clone(), sub.key_b64.clone())
    };

    // 1. Validate push key and resolve + SSRF-pin relay_url BEFORE burning a nonce counter.
    let key_vec = base64::engine::general_purpose::STANDARD
        .decode(&key_b64)
        .map_err(|_| "invalid push key base64".to_string())?;
    let key_arr: [u8; 32] = key_vec
        .try_into()
        .map_err(|_| "push key must be 32 bytes".to_string())?;
    let (parsed_relay, (pinned_host, pinned_addr)) =
        resolve_and_validate_push_relay_url(&relay_url_raw).await?;
    let pinned_client = reqwest::Client::builder()
        .timeout(Duration::from_secs(30))
        .redirect(reqwest::redirect::Policy::none())
        .resolve(&pinned_host, pinned_addr)
        .build()
        .map_err(|e| format!("push client build: {e}"))?;

    let event_id = format!("daemon:{}:{}", node_id, ev.seq);
    let truncated_title: String = ev.title.chars().take(100).collect();
    // Dynamically fit body into the 1022-byte kira-push-v1 bucket even for multi-byte UTF-8 (Arabic/emoji).
    let mut body_chars = 280usize;
    let payload = loop {
        let truncated_body: String = ev.body.chars().take(body_chars).collect();
        let mut obj = serde_json::Map::new();
        obj.insert("kind".to_string(), json!(ev.kind));
        obj.insert("title".to_string(), json!(truncated_title));
        obj.insert("body".to_string(), json!(truncated_body));
        obj.insert("deepLink".to_string(), json!(ev.deep_link));
        obj.insert("category".to_string(), json!(ev.category));
        obj.insert("eventId".to_string(), json!(event_id));
        obj.insert("daemonNodeId".to_string(), json!(node_id));
        obj.insert("seq".to_string(), json!(ev.seq));
        obj.insert("createdAt".to_string(), json!(now_ms));
        if let Some(ref tid) = ev.thread_id {
            obj.insert("threadId".to_string(), json!(tid));
        }
        if let Some(ref sid) = ev.space_id {
            obj.insert("spaceId".to_string(), json!(sid));
        }
        if let Some(ref cid) = ev.chat_id {
            obj.insert("chatId".to_string(), json!(cid));
        }
        if let Some(ref eid) = ev.effect_id {
            obj.insert("effectId".to_string(), json!(eid));
        }
        let val = Value::Object(obj);
        let raw_len = serde_json::to_vec(&val).map(|v| v.len()).unwrap_or(usize::MAX);
        if raw_len <= 1022 || body_chars == 0 {
            break val;
        }
        body_chars /= 2;
    };

    // 2. Cryptographic invariant: advance monotonic counter above persisted (kid, epoch) high-water
    //    mark and commit BOTH high-water and subscription counter to SQLite BEFORE sealing or sending!
    //    Fail closed if either SQLite write fails so a ChaCha20-Poly1305 nonce can NEVER be reused.
    let sub_snapshot = {
        let Some(sub) = subs.get_mut(device_id) else {
            return Ok(false);
        };
        let hw_key = push_nonce_hw_key(&sub.kid, sub.epoch);
        let prev_max = sub.counter.max(hw.get(&hw_key).copied().unwrap_or(0));
        let next_counter = prev_max
            .checked_add(1)
            .ok_or_else(|| "push counter exhausted; rotate push key epoch".to_string())?;
        sub.counter = next_counter;
        sub.updated_at = now_ms;
        hw.insert(hw_key, next_counter);
        sub.clone()
    };
    save_push_nonce_highwater(db, hw)
        .await
        .map_err(|e| format!("fail-closed persisting push nonce highwater: {e}"))?;
    save_push_subscriptions(db, subs)
        .await
        .map_err(|e| format!("fail-closed persisting push counter: {e}"))?;

    let envelope_b64 = seal_kira_push_v1(
        &payload,
        &key_arr,
        &sub_snapshot.kid,
        &sub_snapshot.push_handle,
        sub_snapshot.epoch,
        sub_snapshot.counter,
    )?;

    let short_node: String = node_id.chars().take(12).collect();
    let collapse_id = format!("kira-{short_node}-{}", ev.seq);
    let endpoint = format!("{}/v1/push", parsed_relay.as_str().trim_end_matches('/'));
    let sound_name = sub_snapshot
        .sound
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("kira_chime.caf");
    let mut req_obj = serde_json::Map::new();
    req_obj.insert("push_handle".to_string(), json!(sub_snapshot.push_handle));
    req_obj.insert("envelope_b64".to_string(), json!(envelope_b64));
    req_obj.insert("collapse_id".to_string(), json!(collapse_id));
    req_obj.insert("ttl_seconds".to_string(), json!(3600));
    req_obj.insert("sound".to_string(), json!(sound_name));
    req_obj.insert("interruption_level".to_string(), json!("time-sensitive"));
    req_obj.insert("category".to_string(), json!(ev.category));
    req_obj.insert("event_id".to_string(), json!(event_id));
    if let Some(ref tid) = ev.thread_id {
        req_obj.insert("thread_id".to_string(), json!(tid));
    }
    if !sub_snapshot.redact_lock_screen {
        let preview_body: String = ev.body.trim().chars().take(280).collect();
        req_obj.insert(
            "alert".to_string(),
            json!({
                "title": truncated_title,
                "body": preview_body,
            }),
        );
        req_obj.insert("deep_link".to_string(), json!(ev.deep_link));
    }
    let req_body = Value::Object(req_obj);
    let mut resp = pinned_client
        .post(&endpoint)
        .json(&req_body)
        .send()
        .await
        .map_err(|e| e.to_string())?;
    let status_code = resp.status();
    let mut err_buf = Vec::new();
    while let Some(chunk) = resp.chunk().await.unwrap_or(None) {
        let rem = 4096usize.saturating_sub(err_buf.len());
        if rem == 0 {
            break;
        }
        err_buf.extend_from_slice(&chunk[..chunk.len().min(rem)]);
    }
    let resp_text = String::from_utf8_lossy(&err_buf);
    if !status_code.is_success() {
        return Err(format!(
            "push relay HTTP {} ({})",
            status_code.as_u16(),
            resp_text.chars().take(180).collect::<String>()
        ));
    }
    tracing::info!(
        device_id = %sub_snapshot.device_id,
        seq = ev.seq,
        counter = sub_snapshot.counter,
        redacted = sub_snapshot.redact_lock_screen,
        sound = %sound_name,
        "push relay accepted notification"
    );
    Ok(true)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn occurrence_ids_are_deterministic_and_reboot_coalescing_works() {
        // 3 missed hourly ticks between 09:30 and 12:30 UTC: 10:00, 11:00, 12:00.
        let since = Utc.with_ymd_and_hms(2026, 6, 1, 9, 30, 0).unwrap().timestamp_millis();
        let now = Utc.with_ymd_and_hms(2026, 6, 1, 12, 30, 0).unwrap().timestamp_millis();

        let coalesced = plan_due_occurrences(
            "routine_daily",
            "0 * * * *",
            "UTC",
            "coalesce_latest",
            since,
            now,
            DEFAULT_STALE_GRACE_MS,
        )
        .expect("plan coalesced");

        assert_eq!(coalesced.len(), 3);
        assert_eq!(coalesced[0].action, OccurrencePlanAction::SkipCoalesced);
        assert_eq!(coalesced[1].action, OccurrencePlanAction::SkipCoalesced);
        assert_eq!(coalesced[2].action, OccurrencePlanAction::Run);

        // Deterministic ID check across repeated invocations.
        let coalesced_again = plan_due_occurrences(
            "routine_daily",
            "0 * * * *",
            "UTC",
            "coalesce_latest",
            since,
            now,
            DEFAULT_STALE_GRACE_MS,
        )
        .expect("plan again");
        assert_eq!(coalesced, coalesced_again);
        assert!(coalesced[2].occurrence_id.starts_with("occ_"));

        // skip_stale skips ticks older than stale grace (30m old at 12:30 -> all 3 stale).
        let skip_stale = plan_due_occurrences(
            "routine_daily",
            "0 * * * *",
            "UTC",
            "skip_stale",
            since,
            now,
            DEFAULT_STALE_GRACE_MS,
        )
        .expect("plan skip_stale");
        assert!(skip_stale.iter().all(|p| p.action == OccurrencePlanAction::SkipStale));
    }

    #[test]
    fn dst_timezone_scheduling_handles_spring_forward() {
        // America/New_York spring forward on 2026-03-08 (02:00 -> 03:00 EDT).
        // Daily at 09:00 America/New_York on 2026-03-08 should be 13:00 UTC (EDT = UTC-4).
        let since = Utc.with_ymd_and_hms(2026, 3, 8, 5, 0, 0).unwrap().timestamp_millis();
        let now = Utc.with_ymd_and_hms(2026, 3, 8, 15, 0, 0).unwrap().timestamp_millis();

        let planned = plan_due_occurrences(
            "routine_ny",
            "0 9 * * *",
            "America/New_York",
            "coalesce_latest",
            since,
            now,
            DEFAULT_STALE_GRACE_MS,
        )
        .expect("dst plan");

        assert_eq!(planned.len(), 1);
        let expected = Utc.with_ymd_and_hms(2026, 3, 8, 13, 0, 0).unwrap().timestamp_millis();
        assert_eq!(planned[0].scheduled_for_ms, expected);
    }

    #[tokio::test]
    async fn multi_step_prev_substitution_and_hard_hitl_pause_on_write() {
        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_test".into(), [1u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = RoutineScheduler::new(db.clone(), vault, mcp, "http://127.0.0.1:11434".into());

        let steps = json!([
            { "kind": "template", "prompt": "Morning brief" },
            { "kind": "template", "prompt": "Summary: {{prev}}!" },
            { "kind": "mcp_write", "server_id": "srv_slack", "tool_name": "post_message", "arguments": { "text": "{{prev}}" }, "consequential": true }
        ]);
        let now = now_unix_millis();
        let routine = RoutineRow {
            routine_id: "rt_1".into(),
            space_id: "space_1".into(),
            origin_chat_id: Some("chat_origin_1".into()),
            name: "Daily Slack Brief".into(),
            cron_expr: "0 9 * * *".into(),
            timezone: "UTC".into(),
            missed_policy: "coalesce_latest".into(),
            steps_json: steps.to_string(),
            enabled: true,
            updated_at: now,
            last_run_at: None,
            last_status: None,
            last_error: None,
            notify_policy: "every_run".into(),
            run_count: 0,
            noop_count: 0,
            action_count: 0,
            last_noop_at: None,
            last_noop_summary: None,
            last_action_at: None,
            last_action_summary: None,
            last_output_summary: None,
        };
        db.upsert_routine(routine.clone()).await.unwrap();
        let occ_id = deterministic_occurrence_id("rt_1", now);
        db.ensure_occurrence(ScheduledOccurrenceRow {
            occurrence_id: occ_id.clone(),
            routine_id: "rt_1".into(),
            scheduled_for_ms: now,
            status: "pending".into(),
            started_at: None,
            finished_at: None,
            last_error: None,
        })
        .await
        .unwrap();

        let outcome = sched
            .execute_occurrence(&routine, &occ_id)
            .await
            .expect("execute");
        let effect_id = match outcome {
            StepExecutionOutcome::AwaitingApproval {
                effect_id,
                step_index,
            } => {
                assert_eq!(step_index, 2);
                effect_id
            }
            other => panic!("expected AwaitingApproval, got {other:?}"),
        };

        // Checkpoints 0 and 1 were persisted with `{{prev}}` substituted.
        let cps = db.list_checkpoints(occ_id.clone()).await.unwrap();
        assert_eq!(cps.len(), 2);
        assert_eq!(cps[1].output_text, "Summary: Morning brief!");

        // Effect is pending approval with substituted text.
        let eff = db.get_effect(effect_id).await.unwrap().unwrap();
        assert_eq!(eff.status, "pending_approval");
        let payload: Value = serde_json::from_str(&eff.payload_json).unwrap();
        assert_eq!(payload["arguments"]["text"], json!("Summary: Morning brief!"));
    }

    #[test]
    fn one_shot_once_schedule_fires_when_due_and_ignores_future() {
        let since = 1_700_000_000_000i64;
        let target = since + 180_000;
        let expr = format!("once:{target}");

        // Before target -> nothing due yet.
        let before = plan_due_occurrences(
            "sched_btc",
            &expr,
            "UTC",
            "coalesce_latest",
            since,
            target - 1,
            DEFAULT_STALE_GRACE_MS,
        )
        .expect("before");
        assert!(before.is_empty());

        // At/after target -> fires once.
        let due = plan_due_occurrences(
            "sched_btc",
            &expr,
            "UTC",
            "coalesce_latest",
            since,
            target + 1_000,
            DEFAULT_STALE_GRACE_MS,
        )
        .expect("due");
        assert_eq!(due.len(), 1);
        assert_eq!(due[0].scheduled_for_ms, target);
        assert_eq!(due[0].action, OccurrencePlanAction::Run);
    }

    #[test]
    fn http_fetch_ssrf_guard_blocks_private_and_allows_public_https() {
        assert!(validate_http_fetch_url_static("https://api.coinbase.com/v2/prices/BTC-USD/spot").is_ok());
        assert!(is_public_ip("1.1.1.1".parse().unwrap()));
        assert!(is_public_ip("2606:4700:4700::1111".parse().unwrap()));

        for bad in [
            "http://api.coinbase.com/v2/prices/BTC-USD/spot",
            "https://localhost/secret",
            "https://foo.local/secret",
            "https://127.0.0.1/admin",
            "https://10.0.0.1/internal",
            "https://172.16.0.5/internal",
            "https://192.168.1.1/router",
            "https://169.254.169.254/latest/meta-data/",
            "https://100.64.0.10/tailscale",
            "https://[::1]/loopback",
            "https://[fc00::1]/ula",
            "https://[fe80::1]/link-local",
            "https://[::ffff:127.0.0.1]/mapped",
            "https://user:pass@api.coinbase.com/",
        ] {
            assert!(
                validate_http_fetch_url_static(bad).is_err(),
                "expected SSRF guard to block: {bad}"
            );
        }
    }

    #[test]
    fn validate_routine_definition_checks_every_supported_step_kind_and_rejects_bad_input() {
        let all_supported = json!([
            { "kind": "http_fetch", "url": "https://api.coinbase.com/v2/prices/BTC-USD/spot" },
            { "kind": "script", "script_id": "btc_fmt", "arguments": { "raw": "{{prev}}" } },
            { "kind": "mcp_read", "server_id": "srv1", "tool_name": "get_rate" },
            { "kind": "llm", "prompt": "Summarize {{prev}}", "provider": "gemini", "model": "gemini-3.5-flash-lite" },
            { "kind": "template", "prompt": "BTC: {{prev}}" },
            { "kind": "mcp_write", "server_id": "srv1", "tool_name": "notify", "consequential": true },
            { "kind": "webhook", "url": "https://hooks.example.com/kira", "consequential": true }
        ]);
        let parsed = validate_routine_definition(
            "once:1797877564545",
            "Africa/Cairo",
            "coalesce_latest",
            &all_supported.to_string(),
        )
        .expect("all supported step kinds must validate");
        assert_eq!(parsed.len(), SUPPORTED_ROUTINE_STEP_KINDS.len());

        // Unsupported step kind rejected immediately at creation time.
        let bad_kind = json!([{ "kind": "shell_magic", "prompt": "nope" }]);
        let err = validate_routine_definition("0 9 * * *", "UTC", "coalesce_latest", &bad_kind.to_string())
            .unwrap_err()
            .to_string();
        assert!(err.contains("unsupported routine step kind 'shell_magic'"), "err={err}");

        // Invalid timezone & bad http_fetch URL rejected at creation time.
        assert!(validate_routine_definition("0 9 * * *", "Not/A_Zone", "coalesce_latest", &all_supported.to_string()).is_err());
        let bad_url = json!([{ "kind": "http_fetch", "url": "http://169.254.169.254/latest/meta-data/" }]);
        assert!(validate_routine_definition("once:1797877564545", "UTC", "coalesce_latest", &bad_url.to_string()).is_err());
    }

    #[tokio::test]
    async fn one_shot_tick_records_run_status_and_surfaces_failures_with_routine_metadata() {
        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_test".into(), [2u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = RoutineScheduler::new(db.clone(), vault, mcp, "http://127.0.0.1:11434".into());

        let created_at = 1_700_000_000_000i64;
        let due_at = created_at + 180_000;

        // 1. Successful one-shot routine: auto-fires via tick_at, updates last_run_at/last_status/updated_at, disables itself, emits routine.completed with origin_chat_id.
        db.upsert_routine(RoutineRow {
            routine_id: "sched_ok".into(),
            space_id: "space_personal".into(),
            origin_chat_id: Some("chat_child_btc".into()),
            name: "BTC Spot Check".into(),
            cron_expr: format!("once:{due_at}"),
            timezone: "Africa/Cairo".into(),
            missed_policy: "coalesce_latest".into(),
            steps_json: json!([
                { "kind": "template", "prompt": "99,500 USD" },
                { "kind": "template", "prompt": "Live BTC: {{prev}}" }
            ])
            .to_string(),
            enabled: true,
            updated_at: created_at,
            last_run_at: None,
            last_status: None,
            last_error: None,
            notify_policy: "every_run".into(),
            run_count: 0,
            noop_count: 0,
            action_count: 0,
            last_noop_at: None,
            last_noop_summary: None,
            last_action_at: None,
            last_action_summary: None,
            last_output_summary: None,
        })
        .await
        .unwrap();

        // 2. Failing one-shot routine (blocked SSRF URL): auto-fires, records last_status="failed" + last_error, emits routine.failed with name, space_id & origin_chat_id.
        db.upsert_routine(RoutineRow {
            routine_id: "sched_fail".into(),
            space_id: "space_personal".into(),
            origin_chat_id: Some("chat_child_fail".into()),
            name: "Blocked Fetch".into(),
            cron_expr: format!("once:{due_at}"),
            timezone: "Africa/Cairo".into(),
            missed_policy: "coalesce_latest".into(),
            steps_json: json!([
                { "kind": "http_fetch", "url": "https://127.0.0.1/secret" }
            ])
            .to_string(),
            enabled: true,
            updated_at: created_at,
            last_run_at: None,
            last_status: None,
            last_error: None,
            notify_policy: "every_run".into(),
            run_count: 0,
            noop_count: 0,
            action_count: 0,
            last_noop_at: None,
            last_noop_summary: None,
            last_action_at: None,
            last_action_summary: None,
            last_output_summary: None,
        })
        .await
        .unwrap();

        let count = sched.tick_at(due_at + 1_000).await.expect("tick");
        assert_eq!(count, 2);

        let routines = db.list_routines(false).await.unwrap();
        let ok_row = routines.iter().find(|r| r.routine_id == "sched_ok").unwrap();
        assert!(!ok_row.enabled, "one-shot routine must disable after firing");
        assert_eq!(ok_row.last_status.as_deref(), Some("completed"));
        assert!(ok_row.last_run_at.is_some());
        assert!(ok_row.last_error.is_none());
        assert!(ok_row.updated_at > created_at);

        let fail_row = routines.iter().find(|r| r.routine_id == "sched_fail").unwrap();
        assert!(!fail_row.enabled, "failed one-shot routine must not silently loop forever");
        assert_eq!(fail_row.last_status.as_deref(), Some("failed"));
        assert!(fail_row.last_run_at.is_some());
        assert!(fail_row.last_error.as_deref().unwrap_or("").contains("blocked non-public IP"));
        assert!(fail_row.updated_at > created_at);

        let events = db.poll_events(0, 50).await.unwrap();
        let completed_ev = events.iter().find(|e| e.kind == "routine.completed").expect("completed event");
        assert_eq!(completed_ev.chat_id.as_deref(), Some("chat_child_btc"));
        let completed_json: Value = serde_json::from_str(&completed_ev.payload_json).unwrap();
        assert_eq!(completed_json["routine_name"], json!("BTC Spot Check"));
        assert_eq!(completed_json["space_id"], json!("space_personal"));
        assert_eq!(completed_json["origin_chat_id"], json!("chat_child_btc"));
        assert_eq!(completed_json["notify"], json!(true));
        assert_eq!(completed_json["output_preview"], json!("Live BTC: 99,500 USD"));

        let failed_ev = events.iter().find(|e| e.kind == "routine.failed").expect("failed event");
        assert_eq!(failed_ev.chat_id.as_deref(), Some("chat_child_fail"));
        let failed_json: Value = serde_json::from_str(&failed_ev.payload_json).unwrap();
        assert_eq!(failed_json["routine_name"], json!("Blocked Fetch"));
        assert_eq!(failed_json["space_id"], json!("space_personal"));
        assert_eq!(failed_json["origin_chat_id"], json!("chat_child_fail"));
        assert_eq!(failed_json["notify"], json!(true));
        assert!(failed_json["error"].as_str().unwrap_or("").contains("blocked non-public IP"));
    }

    #[test]
    fn http_fetch_output_formats_coinbase_and_json_path_cleanly() {
        let coinbase = r#"{"data":{"amount":"44788.24","base":"BTC","currency":"USD"}}"#;
        assert_eq!(format_http_fetch_output(coinbase, None, false), "BTC/USD: $44,788.24");
        assert_eq!(format_http_fetch_output(coinbase, Some("data.amount"), false), "44788.24");
        assert_eq!(format_http_fetch_output(coinbase, None, true), coinbase);
    }

    #[test]
    fn seal_kira_push_v1_roundtrips_with_deterministic_nonce_aad_and_bucket_padding() {
        use base64::Engine as _;
        use chacha20poly1305::aead::{Aead, KeyInit, Payload};
        use chacha20poly1305::{ChaCha20Poly1305, Nonce};

        let key = [0x5Au8; 32];
        let kid = "k1";
        let push_handle = "opaque-handle-abc1234567890";
        let epoch = 2u32;
        let counter = 42u64;
        let payload = json!({
            "kind": "routine",
            "title": "BTC Price Alert",
            "body": "BTC is $99,500",
            "deepLink": "kira://home",
            "category": "KIRA_GENERAL",
            "threadId": "sched_btc",
            "createdAt": 1797877564545i64,
        });

        let env_b64 = seal_kira_push_v1(&payload, &key, kid, push_handle, epoch, counter)
            .expect("seal push");
        let env_json = base64::engine::general_purpose::STANDARD
            .decode(&env_b64)
            .expect("decode outer b64");
        let env: Value = serde_json::from_slice(&env_json).expect("parse outer json");
        assert_eq!(env["v"], json!(1));
        assert_eq!(env["kid"], json!(kid));
        assert_eq!(env["epoch"], json!(epoch));
        assert_eq!(env["counter"], json!(counter));

        let combined = base64::engine::general_purpose::STANDARD
            .decode(env["sealed_b64"].as_str().unwrap())
            .expect("decode sealed_b64");
        let mut expected_nonce = [0u8; 12];
        expected_nonce[0..4].copy_from_slice(&epoch.to_be_bytes());
        expected_nonce[4..12].copy_from_slice(&counter.to_be_bytes());
        assert_eq!(&combined[..12], &expected_nonce);

        let mut h = Sha256::new();
        h.update(push_handle.as_bytes());
        let mut aad = Vec::new();
        aad.extend_from_slice(b"kira-push-v1:");
        aad.extend_from_slice(kid.as_bytes());
        aad.extend_from_slice(&h.finalize());

        let cipher = ChaCha20Poly1305::new((&key).into());
        let padded = cipher
            .decrypt(
                Nonce::from_slice(&combined[..12]),
                Payload {
                    msg: &combined[12..],
                    aad: &aad,
                },
            )
            .expect("decrypt must succeed with matching key & AAD");
        assert!(matches!(padded.len(), 256 | 512 | 1024));
        let raw_len = ((padded[0] as usize) << 8) | (padded[1] as usize);
        assert!(padded[2 + raw_len..].iter().all(|&b| b == 0));
        let opened: Value = serde_json::from_slice(&padded[2..2 + raw_len]).expect("parse payload");
        assert_eq!(opened["title"], json!("BTC Price Alert"));
        assert_eq!(opened["body"], json!("BTC is $99,500"));
    }

    #[tokio::test]
    async fn closed_app_push_dispatch_delivers_sealed_payload_and_respects_foreground_ack() {
        use axum::{extract::State, routing::post, Json as AxumJson, Router};
        use base64::Engine as _;
        use chacha20poly1305::aead::{Aead, KeyInit, Payload};
        use chacha20poly1305::{ChaCha20Poly1305, Nonce};

        let received: Arc<tokio::sync::Mutex<Vec<Value>>> = Arc::new(tokio::sync::Mutex::new(Vec::new()));
        let app = Router::new()
            .route(
                "/v1/push",
                post(|State(bag): State<Arc<tokio::sync::Mutex<Vec<Value>>>>, AxumJson(body): AxumJson<Value>| async move {
                    bag.lock().await.push(body);
                    axum::http::StatusCode::OK
                }),
            )
            .with_state(received.clone());
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node-oblien-test".to_string(), [0x11u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = RoutineScheduler::new(db.clone(), vault, mcp, "http://127.0.0.1:11434".into())
            .with_node_id("node-oblien-test".to_string());

        let key = [0x42u8; 32];
        let key_b64 = base64::engine::general_purpose::STANDARD.encode(key);
        let handle = "sealed-handle-iphone-closed-app";
        let mut subs = std::collections::BTreeMap::new();
        subs.insert(
            "iphone-1".to_string(),
            PushSubscriptionRecord {
                device_id: "iphone-1".to_string(),
                relay_url: format!("http://{addr}"),
                push_handle: handle.to_string(),
                kid: "k1".to_string(),
                key_b64: key_b64.clone(),
                epoch: 1,
                counter: 0,
                updated_at: 1,
                redact_lock_screen: true,
                sound: Some("kira_chime.caf".to_string()),
                delivered_seqs: Vec::new(),
            },
        );
        save_push_subscriptions(&db, &subs).await.unwrap();

        // 1. Strict lock-screen privacy (redact_lock_screen=true): zero plaintext on outer wire, audible sound + time-sensitive set.
        let summary = sched
            .dispatch_event_push(DaemonPushEvent {
                seq: 7,
                kind: "routine".to_string(),
                title: "سعر البيتكوين".to_string(),
                body: "السعر الحالي $99,500 من Coinbase".to_string(),
                category: "KIRA_GENERAL".to_string(),
                thread_id: Some("sched_btc".to_string()),
                space_id: Some("space_personal".to_string()),
                chat_id: Some("chat_btc_123".to_string()),
                effect_id: None,
                deep_link: "kira://chat/chat_btc_123?space=space_personal".to_string(),
                force_immediate: false,
            })
            .await;
        assert_eq!(summary.delivered, 1);
        assert_eq!(summary.skipped_foreground, 0);

        let msgs = received.lock().await;
        assert_eq!(msgs.len(), 1);
        let wire = &msgs[0];
        assert_eq!(wire["push_handle"], json!(handle));
        assert_eq!(wire["collapse_id"], json!("kira-node-oblien--7"));
        assert_eq!(wire["sound"], json!("kira_chime.caf"));
        assert_eq!(wire["interruption_level"], json!("time-sensitive"));
        // Strict lock-screen redaction: plaintext title/body must NEVER leak in the outer wire request.
        assert!(!wire.to_string().contains("99,500"));
        assert!(!wire.to_string().contains("chat_btc_123"));
        assert!(wire.get("alert").is_none());

        // Decrypt outer envelope and assert exact eventId + deepLink + spaceId + chatId.
        let env_json = base64::engine::general_purpose::STANDARD
            .decode(wire["envelope_b64"].as_str().unwrap())
            .unwrap();
        let env: Value = serde_json::from_slice(&env_json).unwrap();
        let combined = base64::engine::general_purpose::STANDARD
            .decode(env["sealed_b64"].as_str().unwrap())
            .unwrap();
        let mut h = Sha256::new();
        h.update(handle.as_bytes());
        let mut aad = b"kira-push-v1:k1".to_vec();
        aad.extend_from_slice(&h.finalize());
        let cipher = ChaCha20Poly1305::new((&key).into());
        let padded = cipher
            .decrypt(Nonce::from_slice(&combined[..12]), Payload { msg: &combined[12..], aad: &aad })
            .unwrap();
        let raw_len = ((padded[0] as usize) << 8) | (padded[1] as usize);
        let opened: Value = serde_json::from_slice(&padded[2..2 + raw_len]).unwrap();
        assert_eq!(opened["eventId"], json!("daemon:node-oblien-test:7"));
        assert_eq!(opened["spaceId"], json!("space_personal"));
        assert_eq!(opened["chatId"], json!("chat_btc_123"));
        assert_eq!(opened["deepLink"], json!("kira://chat/chat_btc_123?space=space_personal"));
        drop(msgs);

        // 1b. Default visible lock-screen mode (redact_lock_screen=false): includes alert title/body & ringtone sound.
        subs.get_mut("iphone-1").unwrap().redact_lock_screen = false;
        save_push_subscriptions(&db, &subs).await.unwrap();
        let visible_summary = sched
            .dispatch_event_push(DaemonPushEvent {
                seq: 8,
                kind: "routine".to_string(),
                title: "سعر البيتكوين".to_string(),
                body: "السعر الحالي $99,500 من Coinbase".to_string(),
                category: "KIRA_GENERAL".to_string(),
                thread_id: Some("sched_btc".to_string()),
                space_id: Some("space_personal".to_string()),
                chat_id: Some("chat_btc_123".to_string()),
                effect_id: None,
                deep_link: "kira://chat/chat_btc_123?space=space_personal".to_string(),
                force_immediate: true,
            })
            .await;
        assert_eq!(visible_summary.delivered, 1);
        {
            let msgs2 = received.lock().await;
            assert_eq!(msgs2.len(), 2);
            let wire2 = &msgs2[1];
            assert_eq!(wire2["alert"]["title"], json!("سعر البيتكوين"));
            assert_eq!(wire2["alert"]["body"], json!("السعر الحالي $99,500 من Coinbase"));
            assert_eq!(wire2["sound"], json!("kira_chime.caf"));
        }

        // 2. Foreground device that already acked seq >= 8 suppresses duplicate APNs push.
        sched.record_foreground_poll("iphone-1", 8, now_unix_millis());
        let suppressed = sched
            .dispatch_event_push(DaemonPushEvent {
                seq: 8,
                kind: "routine".to_string(),
                title: "Already seen in foreground".to_string(),
                body: "Should be skipped".to_string(),
                category: "KIRA_GENERAL".to_string(),
                thread_id: None,
                space_id: None,
                chat_id: None,
                effect_id: None,
                deep_link: "kira://home".to_string(),
                force_immediate: false,
            })
            .await;
        assert_eq!(suppressed.delivered, 0);
        assert_eq!(suppressed.skipped_foreground, 1);
        assert_eq!(received.lock().await.len(), 2);
    }

    #[tokio::test]
    async fn action_only_gating_suppresses_noop_and_formats_human_summary_on_action() {
        use axum::{extract::Json, routing::post, Router};

        let received = Arc::new(tokio::sync::Mutex::new(Vec::<Value>::new()));
        let rec_clone = Arc::clone(&received);
        let app = Router::new().route(
            "/v1/push",
            post(move |Json(body): Json<Value>| {
                let r = Arc::clone(&rec_clone);
                async move {
                    r.lock().await.push(body);
                    axum::http::StatusCode::OK
                }
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_noop".into(), [6u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = RoutineScheduler::new(db.clone(), vault, mcp, "http://127.0.0.1:11434".into())
            .with_node_id("node-noop-test".to_string())
            .with_deferred_grace_ms(50);

        use base64::Engine as _;
        let mut subs = std::collections::BTreeMap::new();
        subs.insert(
            "iphone-noop".to_string(),
            PushSubscriptionRecord {
                device_id: "iphone-noop".to_string(),
                relay_url: format!("http://{addr}"),
                push_handle: "handle_noop_1234567890".to_string(),
                kid: "k1".to_string(),
                key_b64: base64::engine::general_purpose::STANDARD.encode([0x33u8; 32]),
                epoch: 1,
                counter: 0,
                updated_at: 1,
                redact_lock_screen: false,
                sound: Some("kira_chime.caf".to_string()),
                delivered_seqs: Vec::new(),
            },
        );
        save_push_subscriptions(&db, &subs).await.unwrap();

        let now = now_unix_millis();
        // 1. No-op run (`no_new_replies`) with `action_or_error` -> 0 events, 0 pushes, noop_count=1.
        let noop_routine = RoutineRow {
            routine_id: "rt_x_monitor".into(),
            space_id: "sp_1".into(),
            origin_chat_id: Some("chat_x".into()),
            name: "X Auto Reply".into(),
            cron_expr: "*/2 * * * *".into(),
            timezone: "UTC".into(),
            missed_policy: "coalesce_latest".into(),
            steps_json: json!([{
                "kind": "template",
                "prompt": "{\"ok\": true, \"dry_run\": false, \"mentions_total\": 0, \"new_replies_found\": 0, \"replied\": [], \"errors\": [], \"status\": \"no_new_replies\"}"
            }]).to_string(),
            enabled: true,
            updated_at: now,
            last_run_at: None,
            last_status: None,
            last_error: None,
            notify_policy: "action_or_error".into(),
            run_count: 0,
            noop_count: 0,
            action_count: 0,
            last_noop_at: None,
            last_noop_summary: None,
            last_action_at: None,
            last_action_summary: None,
            last_output_summary: None,
        };
        db.upsert_routine(noop_routine.clone()).await.unwrap();
        let occ1 = deterministic_occurrence_id("rt_x_monitor", now);
        db.ensure_occurrence(ScheduledOccurrenceRow {
            occurrence_id: occ1.clone(),
            routine_id: "rt_x_monitor".into(),
            scheduled_for_ms: now,
            status: "pending".into(),
            started_at: None,
            finished_at: None,
            last_error: None,
        })
        .await
        .unwrap();
        sched.execute_occurrence(&noop_routine, &occ1).await.unwrap();
        assert_eq!(db.poll_events(0, 50).await.unwrap().len(), 0, "no-op must emit 0 chat/daemon events");
        assert_eq!(received.lock().await.len(), 0, "no-op must emit 0 push notifications");
        let after_noop = db.list_routines(false).await.unwrap().remove(0);
        assert_eq!(after_noop.run_count, 1);
        assert_eq!(after_noop.noop_count, 1);
        assert_eq!(after_noop.action_count, 0);
        assert_eq!(after_noop.last_status.as_deref(), Some("noop"));
        assert!(after_noop.last_noop_summary.is_some());

        // 2. Action run (`replied` non-empty) -> 1 event with clean human summary + 1 push!
        let mut action_routine = noop_routine.clone();
        action_routine.steps_json = json!([{
            "kind": "template",
            "prompt": "{\"ok\": true, \"new_replies_found\": 1, \"replied\": [{\"to_id\": \"2136\", \"to_user\": \"l1911l1\", \"reply_id\": \"2137\"}], \"errors\": []}"
        }]).to_string();
        db.upsert_routine(action_routine.clone()).await.unwrap();
        let occ2 = deterministic_occurrence_id("rt_x_monitor", now + 120_000);
        db.ensure_occurrence(ScheduledOccurrenceRow {
            occurrence_id: occ2.clone(),
            routine_id: "rt_x_monitor".into(),
            scheduled_for_ms: now + 120_000,
            status: "pending".into(),
            started_at: None,
            finished_at: None,
            last_error: None,
        })
        .await
        .unwrap();
        sched.execute_occurrence(&action_routine, &occ2).await.unwrap();
        let events = db.poll_events(0, 50).await.unwrap();
        assert_eq!(events.len(), 1);
        let ev_payload: Value = serde_json::from_str(&events[0].payload_json).unwrap();
        assert_eq!(ev_payload["output_preview"], json!("Replied to @l1911l1 (1 new reply)"));
        assert!(ev_payload["raw_output"].as_str().unwrap().contains("\"to_user\": \"l1911l1\""));
        assert_eq!(received.lock().await.len(), 1);
        assert_eq!(received.lock().await[0]["alert"]["body"], json!("Replied to @l1911l1 (1 new reply)"));

        let after_action = db.list_routines(false).await.unwrap().remove(0);
        assert_eq!(after_action.run_count, 2);
        assert_eq!(after_action.noop_count, 1);
        assert_eq!(after_action.action_count, 1);
        server_task.abort();
    }

    #[tokio::test]
    async fn push_deduplication_collapses_duplicate_handles_and_idempotently_skips_resent_seq() {
        use axum::{extract::Json, routing::post, Router};

        let received = Arc::new(tokio::sync::Mutex::new(Vec::<Value>::new()));
        let rec_clone = Arc::clone(&received);
        let app = Router::new().route(
            "/v1/push",
            post(move |Json(body): Json<Value>| {
                let r = Arc::clone(&rec_clone);
                async move {
                    r.lock().await.push(body);
                    axum::http::StatusCode::OK
                }
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_dup".into(), [7u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = RoutineScheduler::new(db.clone(), vault, mcp, "http://127.0.0.1:11434".into())
            .with_node_id("node-dup-test".to_string());

        use base64::Engine as _;
        let key_b64 = base64::engine::general_purpose::STANDARD.encode([0x44u8; 32]);
        let mut subs = std::collections::BTreeMap::new();
        for (dev_id, updated_at) in [("old-dev", 100i64), ("new-dev", 200i64)] {
            subs.insert(
                dev_id.to_string(),
                PushSubscriptionRecord {
                    device_id: dev_id.to_string(),
                    relay_url: format!("http://{addr}"),
                    push_handle: "same_shared_handle_xyz".to_string(),
                    kid: "k1".to_string(),
                    key_b64: key_b64.clone(),
                    epoch: 1,
                    counter: 0,
                    updated_at,
                    redact_lock_screen: false,
                    sound: Some("kira_chime.caf".to_string()),
                    delivered_seqs: Vec::new(),
                },
            );
        }
        save_push_subscriptions(&db, &subs).await.unwrap();
        let loaded = load_push_subscriptions(&db).await.unwrap();
        assert_eq!(loaded.len(), 1, "duplicate push_handle rows must coalesce to newest device_id");
        assert!(loaded.contains_key("new-dev"));

        let ev = DaemonPushEvent {
            seq: 99,
            kind: "routine".to_string(),
            title: "Monitor".to_string(),
            body: "Replied to @user".to_string(),
            category: "KIRA_GENERAL".to_string(),
            thread_id: None,
            space_id: None,
            chat_id: None,
            effect_id: None,
            deep_link: "kira://home".to_string(),
            force_immediate: true,
        };
        let first = sched.dispatch_event_push(ev.clone()).await;
        let second = sched.dispatch_event_push(ev).await;
        assert_eq!(first.delivered, 1);
        assert_eq!(second.delivered, 0, "second dispatch for same seq must be skipped idempotently");
        assert_eq!(received.lock().await.len(), 1);
        server_task.abort();
    }

    #[tokio::test]
    async fn concurrent_push_register_and_dispatch_never_reuses_chacha20_nonce() {
        use axum::{extract::Json, routing::post, Router};
        use base64::Engine as _;

        let seen_nonces = Arc::new(tokio::sync::Mutex::new(Vec::<(u64, u64)>::new()));
        let nonces_srv = Arc::clone(&seen_nonces);
        let app = Router::new().route(
            "/v1/push",
            post(move |Json(body): Json<Value>| {
                let bag = Arc::clone(&nonces_srv);
                async move {
                    if let Some(env_b64) = body["envelope_b64"].as_str() {
                        if let Ok(raw) = base64::engine::general_purpose::STANDARD.decode(env_b64) {
                            if let Ok(env) = serde_json::from_slice::<Value>(&raw) {
                                let ep = env["epoch"].as_u64().unwrap_or(0);
                                let ctr = env["counter"].as_u64().unwrap_or(0);
                                bag.lock().await.push((ep, ctr));
                            }
                        }
                    }
                    axum::http::StatusCode::OK
                }
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_nonce".into(), [0x22u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = Arc::new(
            RoutineScheduler::new(db.clone(), vault, mcp, "http://127.0.0.1:11434".into())
                .with_node_id("node-nonce".to_string()),
        );
        let key_b64 = base64::engine::general_purpose::STANDARD.encode([0x55u8; 32]);
        sched
            .register_push_subscription(
                "dev-race".into(),
                format!("http://{addr}"),
                "handle-race-123".into(),
                "k1".into(),
                key_b64.clone(),
                1,
                false,
                None,
            )
            .await
            .unwrap();

        let mut handles = Vec::new();
        for i in 1u64..=12 {
            let s = Arc::clone(&sched);
            let k = key_b64.clone();
            let u = format!("http://{addr}");
            handles.push(tokio::spawn(async move {
                if i % 3 == 0 {
                    let _ = s
                        .register_push_subscription(
                            "dev-race".into(),
                            u,
                            "handle-race-123".into(),
                            "k1".into(),
                            k,
                            1,
                            false,
                            None,
                        )
                        .await;
                }
                let _ = s
                    .dispatch_event_push(DaemonPushEvent {
                        seq: i,
                        kind: "routine".into(),
                        title: format!("Msg {i}"),
                        body: "Body".into(),
                        category: "KIRA_GENERAL".into(),
                        thread_id: None,
                        space_id: None,
                        chat_id: None,
                        effect_id: None,
                        deep_link: "kira://home".into(),
                        force_immediate: true,
                    })
                    .await;
            }));
        }
        for h in handles {
            h.await.unwrap();
        }

        let nonces = seen_nonces.lock().await;
        assert_eq!(nonces.len(), 12);
        let unique: std::collections::HashSet<(u64, u64)> = nonces.iter().copied().collect();
        assert_eq!(
            unique.len(),
            nonces.len(),
            "ChaCha20-Poly1305 (epoch, counter) nonce must NEVER be reused: {nonces:?}"
        );
        server_task.abort();
    }

    #[tokio::test]
    async fn ssrf_blocks_nat64_6to4_sitelocal_single_label_and_tainted_script_requires_hitl() {
        for bad in [
            "https://[64:ff9b::10.0.0.1]/secret",
            "https://[2002:7f00:0001::1]/secret",
            "https://[fec0::1]/secret",
            "https://intranet/secret",
            "https://router.lan/secret",
        ] {
            assert!(
                validate_http_fetch_url_static(bad).is_err(),
                "expected SSRF guard to block {bad}"
            );
        }

        // LLM base_url validation blocks non-https / metadata / private IPs and localhost when disallowed
        assert!(validate_llm_base_url("https://api.openai.com/v1", false).is_ok());
        assert!(validate_llm_base_url("http://127.0.0.1:11434", true).is_ok());
        assert!(validate_llm_base_url("http://127.0.0.1:11434", false).is_err());
        assert!(validate_llm_base_url("http://api.openai.com/v1", false).is_err());
        assert!(validate_llm_base_url("https://169.254.169.254/latest", true).is_err());
        assert!(validate_llm_base_url("https://metadata.google.internal", true).is_err());

        // Tainted pipeline followed by `script` step MUST pause for HITL approval
        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_taint".into(), [4u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = RoutineScheduler::new(db.clone(), vault, mcp, "http://127.0.0.1:11434".into());
        let now = now_unix_millis();
        let routine = RoutineRow {
            routine_id: "rt_tainted_script".into(),
            space_id: "sp_1".into(),
            origin_chat_id: None,
            name: "Tainted Script".into(),
            cron_expr: "0 9 * * *".into(),
            timezone: "UTC".into(),
            missed_policy: "coalesce_latest".into(),
            steps_json: json!([
                { "kind": "template", "prompt": "fetched untrusted data" },
                { "kind": "script", "script_id": "run_me", "arguments": { "x": "{{prev}}" } }
            ])
            .to_string(),
            enabled: true,
            updated_at: now,
            last_run_at: None,
            last_status: None,
            last_error: None,
            notify_policy: "every_run".into(),
            run_count: 0,
            noop_count: 0,
            action_count: 0,
            last_noop_at: None,
            last_noop_summary: None,
            last_action_at: None,
            last_action_summary: None,
            last_output_summary: None,
        };
        db.upsert_routine(routine.clone()).await.unwrap();
        let occ_id = deterministic_occurrence_id("rt_tainted_script", now);
        db.ensure_occurrence(ScheduledOccurrenceRow {
            occurrence_id: occ_id.clone(),
            routine_id: "rt_tainted_script".into(),
            scheduled_for_ms: now,
            status: "pending".into(),
            started_at: None,
            finished_at: None,
            last_error: None,
        })
        .await
        .unwrap();
        // Pre-seed checkpoint 0 as tainted (simulating prior http_fetch / mcp_read)
        db.upsert_checkpoint(RoutineCheckpointRow {
            occurrence_id: occ_id.clone(),
            step_index: 0,
            output_text: "untrusted payload".into(),
            tainted: true,
            updated_at: now,
        })
        .await
        .unwrap();

        let outcome = sched.execute_occurrence(&routine, &occ_id).await.unwrap();
        assert!(
            matches!(outcome, StepExecutionOutcome::AwaitingApproval { step_index: 1, .. }),
            "tainted script step must require HITL approval, got {outcome:?}"
        );
    }

    #[tokio::test]
    async fn push_nonce_highwater_survives_unregister_and_blocks_ssrf_relay_urls() {
        use axum::{extract::Json, routing::post, Router};
        use base64::Engine as _;

        // Static SSRF validation blocks private/metadata/cleartext relay URLs.
        for bad in [
            "https://169.254.169.254",
            "https://10.0.0.1",
            "https://metadata.google.internal",
            "http://push.example.com",
            "https://user:pass@push.example.com",
        ] {
            assert!(
                validate_push_relay_url_static(bad).is_err(),
                "expected push relay SSRF guard to block '{bad}'"
            );
        }

        let seen_counters = Arc::new(tokio::sync::Mutex::new(Vec::<u64>::new()));
        let seen_srv = Arc::clone(&seen_counters);
        let app = Router::new().route(
            "/v1/push",
            post(move |Json(body): Json<Value>| {
                let bag = Arc::clone(&seen_srv);
                async move {
                    if let Some(env_b64) = body["envelope_b64"].as_str() {
                        if let Ok(raw) = base64::engine::general_purpose::STANDARD.decode(env_b64) {
                            if let Ok(env) = serde_json::from_slice::<Value>(&raw) {
                                if let Some(ctr) = env["counter"].as_u64() {
                                    bag.lock().await.push(ctr);
                                }
                            }
                        }
                    }
                    axum::http::StatusCode::OK
                }
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let server_task = tokio::spawn(async move {
            let _ = axum::serve(listener, app).await;
        });

        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_hw".into(), [0x31u8; 32]));
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let sched = RoutineScheduler::new(db.clone(), vault, mcp, "http://127.0.0.1:11434".into())
            .with_node_id("node-hw".to_string());
        let key_b64 = base64::engine::general_purpose::STANDARD.encode([0x66u8; 32]);
        let relay_url = format!("http://{addr}");

        sched
            .register_push_subscription(
                "dev-hw-1".into(),
                relay_url.clone(),
                "handle-hw-1".into(),
                "kid_persist".into(),
                key_b64.clone(),
                7,
                false,
                None,
            )
            .await
            .unwrap();

        for seq in 1u64..=2 {
            let res = sched
                .dispatch_event_push(DaemonPushEvent {
                    seq,
                    kind: "routine".into(),
                    title: format!("Before unreg {seq}"),
                    body: "Body".into(),
                    category: "KIRA_GENERAL".into(),
                    thread_id: None,
                    space_id: None,
                    chat_id: None,
                    effect_id: None,
                    deep_link: "kira://home".into(),
                    force_immediate: true,
                })
                .await;
            assert_eq!(res.delivered, 1);
        }

        // Unregister and re-register with the exact same (kid, epoch).
        let (removed, count) = sched.unregister_push_subscription("dev-hw-1").await.unwrap();
        assert!(removed);
        assert_eq!(count, 0);

        sched
            .register_push_subscription(
                "dev-hw-2".into(),
                relay_url,
                "handle-hw-2".into(),
                "kid_persist".into(),
                key_b64,
                7,
                false,
                None,
            )
            .await
            .unwrap();

        for seq in 3u64..=4 {
            let res = sched
                .dispatch_event_push(DaemonPushEvent {
                    seq,
                    kind: "routine".into(),
                    title: format!("After rereg {seq}"),
                    body: "Body".into(),
                    category: "KIRA_GENERAL".into(),
                    thread_id: None,
                    space_id: None,
                    chat_id: None,
                    effect_id: None,
                    deep_link: "kira://home".into(),
                    force_immediate: true,
                })
                .await;
            assert_eq!(res.delivered, 1);
        }

        let counters = seen_counters.lock().await.clone();
        assert_eq!(
            counters,
            vec![1, 2, 3, 4],
            "re-registering same (kid, epoch) after unregister MUST resume above previous high-water counter"
        );
        server_task.abort();
    }
}
