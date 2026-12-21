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

/// 24/7 persistent routine scheduler & multi-step runner.
pub struct RoutineScheduler {
    db: DaemonDb,
    vault: Arc<DaemonVault>,
    mcp: Arc<McpSupervisor>,
    http: reqwest::Client,
    ollama_base_url: String,
    stale_grace_ms: i64,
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
            .build()
            .expect("reqwest rustls scheduler client");
        Self {
            db,
            vault,
            mcp,
            http,
            ollama_base_url,
            stale_grace_ms: DEFAULT_STALE_GRACE_MS,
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
            let since_ms = last_ms.unwrap_or(routine.updated_at.min(now_ms - 60_000));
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
                    let _ = self.execute_occurrence(&routine, &item.occurrence_id).await;
                    if routine.cron_expr.trim().starts_with("once:") {
                        let mut disabled = routine.clone();
                        disabled.enabled = false;
                        disabled.updated_at = now_ms;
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
        let steps: Vec<RoutineStep> = serde_json::from_str(&routine.steps_json)
            .map_err(|e| SchedulerError::InvalidSteps(e.to_string()))?;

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
            let requires_hitl = is_write_kind || step.consequential || (tainted && step.kind != "template" && step.kind != "llm" && step.kind != "http_fetch" && step.kind != "script");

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

                let _ = self
                    .db
                    .append_event(
                        "approval.requested",
                        Some(occurrence_id.to_string()),
                        None,
                        json!({
                            "effect_id": effect_id,
                            "routine_id": routine.routine_id,
                            "routine_name": routine.name,
                            "occurrence_id": occurrence_id,
                            "step_index": idx,
                            "target": target,
                            "tainted": tainted,
                        })
                        .to_string(),
                    )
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
                    self.run_http_fetch_step(&target_url)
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
                    self.db
                        .update_occurrence_status(
                            occurrence_id.to_string(),
                            "failed".to_string(),
                            None,
                            Some(now_unix_millis()),
                            Some(err.to_string()),
                        )
                        .await
                        .map_err(|e| SchedulerError::Db(e.to_string()))?;
                    let _ = self
                        .db
                        .append_event(
                            "routine.failed",
                            Some(occurrence_id.to_string()),
                            None,
                            json!({
                                "routine_id": routine.routine_id,
                                "occurrence_id": occurrence_id,
                                "error": err.to_string(),
                            })
                            .to_string(),
                        )
                        .await;
                    return Err(err);
                }
            }
        }

        self.db
            .update_occurrence_status(
                occurrence_id.to_string(),
                "completed".to_string(),
                None,
                Some(now_unix_millis()),
                None,
            )
            .await
            .map_err(|e| SchedulerError::Db(e.to_string()))?;

        let _ = self
            .db
            .append_event(
                "routine.completed",
                Some(occurrence_id.to_string()),
                None,
                json!({
                    "routine_id": routine.routine_id,
                    "routine_name": routine.name,
                    "space_id": routine.space_id,
                    "occurrence_id": occurrence_id,
                    "notify": true,
                    "output_preview": prev_output.chars().take(1_500).collect::<String>(),
                })
                .to_string(),
            )
            .await;

        Ok(StepExecutionOutcome::Completed {
            final_output: prev_output,
        })
    }

    async fn run_http_fetch_step(&self, raw_url: &str) -> Result<String, SchedulerError> {
        let parsed = reqwest::Url::parse(raw_url.trim())
            .map_err(|e| SchedulerError::Execution(format!("invalid url: {e}")))?;
        if parsed.scheme() != "https" {
            return Err(SchedulerError::Execution("http_fetch only permits https:// URLs".into()));
        }
        let host = parsed.host_str().unwrap_or_default().to_ascii_lowercase();
        if host.is_empty()
            || host == "localhost"
            || host.ends_with(".local")
            || host.ends_with(".internal")
            || host.starts_with("127.")
            || host.starts_with("10.")
            || host.starts_with("192.168.")
            || host.starts_with("169.254.")
            || host == "::1"
        {
            return Err(SchedulerError::Execution(format!("blocked private host '{host}'")));
        }
        let resp = self
            .http
            .get(parsed)
            .header("user-agent", "kira-daemon/1.0")
            .send()
            .await
            .map_err(|e| SchedulerError::Execution(format!("http_fetch failed: {e}")))?;
        if !resp.status().is_success() {
            return Err(SchedulerError::Execution(format!("http_fetch HTTP {}", resp.status())));
        }
        let text = resp
            .text()
            .await
            .map_err(|e| SchedulerError::Execution(format!("http_fetch body: {e}")))?;
        Ok(text.chars().take(8_192).collect())
    }

    async fn run_llm_step(&self, step: &RoutineStep, prompt: &str) -> Result<String, SchedulerError> {
        let provider = step.provider.as_deref().unwrap_or("ollama");
        let model = step.model.as_deref().unwrap_or("llama3.2");

        if provider.eq_ignore_ascii_case("ollama") {
            let base = step
                .base_url
                .as_deref()
                .unwrap_or(&self.ollama_base_url)
                .trim_end_matches('/');
            let url = format!("{base}/api/chat");
            let resp = self
                .http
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
            let base = step
                .base_url
                .as_deref()
                .unwrap_or("https://generativelanguage.googleapis.com")
                .trim_end_matches('/');
            let model_path = if model.starts_with("models/") {
                model.to_string()
            } else {
                format!("models/{model}")
            };
            let resp = self
                .http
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
            let base = step
                .base_url
                .as_deref()
                .unwrap_or("https://api.anthropic.com")
                .trim_end_matches('/');
            let resp = self
                .http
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
        let base = step
            .base_url
            .as_deref()
            .unwrap_or("https://api.openai.com/v1")
            .trim_end_matches('/');
        let resp = self
            .http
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

    /// Spawns the 24/7 background ticker loop checking due routines every 15 seconds.
    pub fn spawn_background(self: Arc<Self>) -> tokio::task::JoinHandle<()> {
        tokio::spawn(async move {
            let mut interval = tokio::time::interval(Duration::from_secs(15));
            loop {
                interval.tick().await;
                if let Err(err) = self.tick_at(now_unix_millis()).await {
                    tracing::warn!(error = %err, "scheduler tick error");
                }
            }
        })
    }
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
            name: "Daily Slack Brief".into(),
            cron_expr: "0 9 * * *".into(),
            timezone: "UTC".into(),
            missed_policy: "coalesce_latest".into(),
            steps_json: steps.to_string(),
            enabled: true,
            updated_at: now,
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
}
