use crate::browser_hook::{BrowserHookError, DaemonBrowserHandler, NoopBrowserHandler};
use crate::config::{
    detect_local_services, DaemonConfig, DAEMON_BUILD_ID, DAEMON_VERSION, MDNS_SERVICE_TYPE,
};
use crate::crypto::{
    approval_decision_message, canonical_http_signing_input, now_unix_millis, now_unix_secs,
    pairing_proof_message, random_hex, verify_ed25519_hex, ws_challenge_message, CryptoError,
    DaemonVault, HostIdentity, PairingNonceStore, RequestReplayGuard, TlsMaterial,
};
use crate::db::{
    DaemonDb, DaemonEventRecord, HostedMcpServerRow, PairedDevice, RoutineRow,
    ScheduledOccurrenceRow, VaultGrantRow,
};
use crate::mcp_supervisor::{McpSupervisor, McpSupervisorError};
use crate::ota::{
    execute_github_self_update, execute_ota_update, schedule_self_restart_with_cleanup,
    OtaUpdateRequest,
};
use crate::scheduler::{deterministic_occurrence_id, RoutineScheduler};
use axum::body::{to_bytes, Body};
use axum::extract::ws::{Message as WsMessage, WebSocket, WebSocketUpgrade};
use axum::extract::{Path, Query, State};
use axum::http::{HeaderMap, Method, Request, StatusCode, Uri};
use axum::response::{IntoResponse, Response};
use axum::routing::{delete, get, post};
use axum::{Json, Router};
use axum_server::tls_rustls::RustlsConfig;
use futures_util::{SinkExt, StreamExt};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::Arc;

const MAX_REQUEST_BODY_BYTES: usize = 4 * 1024 * 1024; // 4 MiB
const MAX_DEBUG_LOGS_BODY_BYTES: usize = 1024 * 1024; // 1 MiB
const MAX_DEBUG_LOG_LINE_BYTES: usize = 8 * 1024; // 8 KiB
const MAX_DEBUG_LOG_FILE_BYTES: u64 = 10 * 1024 * 1024; // 10 MiB per file (2 x 10 MiB rotation)

/// Shared daemon application state powering REST, WebSocket, scheduler, MCP supervisor, and Track D browser hook.
pub struct AppState {
    pub config: DaemonConfig,
    pub identity: Arc<HostIdentity>,
    pub tls: Arc<TlsMaterial>,
    pub vault: Arc<DaemonVault>,
    pub db: DaemonDb,
    pub pairing_nonces: Arc<PairingNonceStore>,
    pub replay_guard: Arc<RequestReplayGuard>,
    pub mcp: Arc<McpSupervisor>,
    pub scheduler: Arc<RoutineScheduler>,
    pub browser_handler: Arc<dyn DaemonBrowserHandler>,
    pub turn_runner: Arc<crate::turn_runner::TurnRunner>,
    pub debug_logs_lock: Arc<std::sync::Mutex<()>>,
    pub started_at_secs: i64,
}

impl AppState {
    pub fn new(
        config: DaemonConfig,
        identity: HostIdentity,
        tls: TlsMaterial,
        vault: Arc<DaemonVault>,
        db: DaemonDb,
        browser_handler: Option<Arc<dyn DaemonBrowserHandler>>,
    ) -> Arc<Self> {
        let mcp = Arc::new(McpSupervisor::new(db.clone(), vault.clone()));
        let scheduler = Arc::new(
            RoutineScheduler::new(
                db.clone(),
                vault.clone(),
                mcp.clone(),
                config.ollama_base_url.clone(),
            )
            .with_node_id(identity.node_id.clone()),
        );
        let browser_arc: Arc<dyn DaemonBrowserHandler> =
            browser_handler.unwrap_or_else(|| Arc::new(NoopBrowserHandler));
        let turn_runner = crate::turn_runner::TurnRunner::new(
            db.clone(),
            vault.clone(),
            mcp.clone(),
            scheduler.clone(),
            browser_arc.clone(),
        );
        Arc::new(Self {
            config,
            identity: Arc::new(identity),
            tls: Arc::new(tls),
            vault,
            db,
            pairing_nonces: Arc::new(PairingNonceStore::new()),
            replay_guard: Arc::new(RequestReplayGuard::new()),
            mcp,
            scheduler,
            browser_handler: browser_arc,
            turn_runner,
            debug_logs_lock: Arc::new(std::sync::Mutex::new(())),
            started_at_secs: now_unix_secs(),
        })
    }

    pub fn host_info(&self) -> HostInfoDto {
        let mut capabilities = vec![
            "routines.cron".to_string(),
            "schedules.once".to_string(),
            "routines.http_fetch".to_string(),
            "routines.validate".to_string(),
            "routines.noop_gating".to_string(),
            "routines.control".to_string(),
            "turns.long_horizon".to_string(),
            "mcp.stdio".to_string(),
            "mcp.http".to_string(),
            "vault.xchacha20".to_string(),
            "ota.ed25519".to_string(),
            "daemon.self_update".to_string(),
            "sync.hub".to_string(),
            "sync.chat_delta".to_string(),
            "turn.offload".to_string(),
            "ws.multiplex".to_string(),
            "workspace.fs".to_string(),
            "workspace.exec".to_string(),
            "workspace.scripts".to_string(),
            "link.relay".to_string(),
            "push.e2ee".to_string(),
            "push.notify".to_string(),
        ];
        capabilities.extend(self.browser_handler.capabilities());
        capabilities.sort();
        capabilities.dedup();

        HostInfoDto {
            node_id: self.identity.node_id.clone(),
            label: self.config.label.clone(),
            version: DAEMON_VERSION.to_string(),
            build_id: DAEMON_BUILD_ID.to_string(),
            os_arch: DaemonConfig::os_arch(),
            spki_sha256: self.tls.spki_sha256.clone(),
            host_pubkey_hex: self.identity.pubkey_hex.clone(),
            status: if self.vault.is_unlocked() {
                "online".to_string()
            } else {
                "locked".to_string()
            },
            capabilities,
            detected_services: detect_local_services(&self.config.ollama_base_url),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HostInfoDto {
    pub node_id: String,
    pub label: String,
    pub version: String,
    #[serde(default)]
    pub build_id: String,
    pub os_arch: String,
    pub spki_sha256: String,
    pub host_pubkey_hex: String,
    pub status: String,
    pub capabilities: Vec<String>,
    pub detected_services: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EventWireDto {
    pub seq: i64,
    pub kind: String,
    pub run_id: Option<String>,
    pub chat_id: Option<String>,
    pub payload_json: String,
    pub created_at: i64,
    #[serde(default)]
    pub push_delivered: bool,
}

impl From<DaemonEventRecord> for EventWireDto {
    fn from(r: DaemonEventRecord) -> Self {
        Self {
            seq: r.seq,
            kind: r.kind,
            run_id: r.run_id,
            chat_id: r.chat_id,
            payload_json: r.payload_json,
            created_at: r.created_at,
            push_delivered: false,
        }
    }
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairingClaimRequest {
    #[serde(alias = "pairing_nonce")]
    pub pairing_nonce: String,
    #[serde(alias = "device_id")]
    pub device_id: String,
    #[serde(alias = "device_label")]
    pub device_label: String,
    #[serde(alias = "device_pubkey_hex")]
    pub device_pubkey_hex: String,
    #[serde(alias = "proof_signature_hex")]
    pub proof_signature_hex: String,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairingClaimResponse {
    pub node_id: String,
    pub label: String,
    pub version: String,
    pub os_arch: String,
    pub spki_sha256: String,
    pub host_pubkey_hex: String,
    pub host_proof_hex: String,
}

#[derive(Debug, Deserialize)]
pub struct EventsQuery {
    #[serde(default)]
    pub after: i64,
    #[serde(default = "default_events_limit")]
    pub limit: i64,
}

fn default_events_limit() -> i64 {
    200
}

#[derive(Debug, Deserialize)]
pub struct RpcEnvelope {
    pub method: String,
    #[serde(default)]
    pub params: Value,
    #[serde(default)]
    pub id: Option<Value>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ApprovalDecisionRequest {
    pub decision: String, // "approve" | "deny"
    #[serde(alias = "timestamp_secs")]
    pub timestamp_secs: i64,
    #[serde(alias = "decision_signature_hex")]
    pub decision_signature_hex: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VaultGrantCreateRequest {
    #[serde(alias = "grant_id")]
    pub grant_id: Option<String>,
    pub scope: String, // "byok" | "mcp_env"
    pub label: String,
    #[serde(alias = "provider_or_server")]
    pub provider_or_server: String,
    #[serde(alias = "secret_value")]
    pub secret_value: String,
    #[serde(alias = "expires_at")]
    pub expires_at: Option<i64>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OtaHttpRequest {
    #[serde(alias = "target_version")]
    pub target_version: String,
    #[serde(alias = "artifact_url")]
    pub artifact_url: String,
    #[serde(alias = "expected_sha256")]
    pub expected_sha256: String,
    #[serde(alias = "release_signature_hex")]
    pub release_signature_hex: String,
    #[serde(default, alias = "sha256sums_url")]
    pub sha256sums_url: Option<String>,
    #[serde(default, alias = "sha256sums_text")]
    pub sha256sums_text: Option<String>,
}

/// Builds the complete `axum::Router` for `kira-daemon`.
pub fn build_router(state: Arc<AppState>) -> Router {
    Router::new()
        .route("/v1/host", get(handle_host))
        .route("/v1/pairing/claim", post(handle_pairing_claim))
        .route("/v1/events", get(handle_poll_events))
        .route("/v1/rpc", post(handle_rpc))
        .route("/v1/approvals/{id}/decision", post(handle_approval_decision))
        .route("/v1/vault/grants", get(handle_list_vault_grants).post(handle_create_vault_grant))
        .route("/v1/vault/grants/{id}", delete(handle_revoke_vault_grant))
        .route("/v1/ota/update", post(handle_ota_update))
        .route("/v1/debug-logs", post(handle_debug_logs))
        .route("/v1/ws", get(handle_ws_upgrade))
        .with_state(state)
}

/// Starts the TLS (`rustls` + `ring`) HTTPS + WebSocket server and optional mDNS `_kirad._tcp.local.` advertiser.
pub async fn serve(state: Arc<AppState>) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    // Install rustls ring crypto provider once (safe if already installed).
    #[allow(deprecated)]
    let _ = rustls::crypto::ring::default_provider().install_default();

    // Crash recovery: transition any in-flight `dispatching` effects to `outcome_unknown`
    // and mark any orphaned `running` daemon turns as `failed`.
    if let Ok(recovered) = state.db.recover_in_flight_effects().await {
        if !recovered.is_empty() {
            tracing::warn!(count = recovered.len(), "recovered in-flight effects to outcome_unknown");
        }
    }
    if let Ok(orphaned) = state.turn_runner.fail_orphaned_running_turns().await {
        if orphaned > 0 {
            tracing::warn!(count = orphaned, "marked orphaned running turns as failed on startup");
        }
    }

    // Load any unexpired persisted bootstrap pairing nonce so `init --bootstrap-json` followed by `serve` works seamlessly.
    if let Ok(Some(raw)) = state.db.get_meta("bootstrap_pairing_nonce".into()).await {
        if let Ok(v) = serde_json::from_str::<Value>(&raw) {
            if let (Some(nonce), Some(exp)) = (
                v.get("nonce").and_then(|s| s.as_str()),
                v.get("expires_at_secs").and_then(|n| n.as_i64()),
            ) {
                if exp >= now_unix_secs() {
                    state
                        .pairing_nonces
                        .insert_existing(nonce.to_string(), exp);
                }
            }
        }
    }

    let _mdns_guard = if state.config.enable_mdns {
        start_mdns_advertiser(&state)
    } else {
        None
    };

    let _scheduler_handle = state.scheduler.clone().spawn_background();

    let _relay_handle = state.config.relay_url.clone().map(|relay_url| {
        tracing::info!(relay_url = %relay_url, node_id = %state.identity.node_id, "starting outbound Kira Link E2EE relay connector");
        crate::relay::spawn_outbound_relay_connector(state.clone(), relay_url)
    });

    let addr = state.config.bind_addr;
    let router = build_router(state.clone());
    if state.config.behind_proxy {
        tracing::info!(
            node_id = %state.identity.node_id,
            bind = %addr,
            spki_sha256 = %state.tls.spki_sha256,
            "kira-daemon listening (HTTP behind TLS reverse proxy; Ed25519 auth enforced)"
        );
        axum_server::bind(addr)
            .serve(router.into_make_service())
            .await?;
    } else {
        let tls_config = RustlsConfig::from_pem(
            state.tls.cert_pem.as_bytes().to_vec(),
            state.tls.key_pem.as_bytes().to_vec(),
        )
        .await?;
        tracing::info!(
            node_id = %state.identity.node_id,
            bind = %addr,
            spki_sha256 = %state.tls.spki_sha256,
            "kira-daemon listening (TLS rustls+ring)"
        );
        axum_server::bind_rustls(addr, tls_config)
            .serve(router.into_make_service())
            .await?;
    }
    Ok(())
}

/// Advertises `_kirad._tcp.local.` over mDNS-SD with ZERO secrets in TXT records.
fn start_mdns_advertiser(state: &AppState) -> Option<mdns_sd::ServiceDaemon> {
    let mdns = match mdns_sd::ServiceDaemon::new() {
        Ok(d) => d,
        Err(e) => {
            tracing::warn!(error = %e, "mDNS unavailable; continuing without LAN advertisement");
            return None;
        }
    };
    let port = state.config.bind_addr.port();
    let instance = format!("kira-{}", &state.identity.node_id);
    let host_name = format!("{}.local.", state.config.label.replace([' ', '.'], "-"));
    let mut properties = HashMap::new();
    // Strictly non-secret discovery metadata ONLY.
    properties.insert("node_id".to_string(), state.identity.node_id.clone());
    properties.insert("version".to_string(), DAEMON_VERSION.to_string());
    properties.insert(
        "spki_prefix".to_string(),
        state.tls.spki_sha256.chars().take(16).collect(),
    );
    properties.insert("label".to_string(), state.config.label.clone());

    match mdns_sd::ServiceInfo::new(
        MDNS_SERVICE_TYPE,
        &instance,
        &host_name,
        "",
        port,
        Some(properties),
    ) {
        Ok(info) => {
            if let Err(e) = mdns.register(info.enable_addr_auto()) {
                tracing::warn!(error = %e, "mDNS registration failed");
                return None;
            }
            tracing::info!(service = MDNS_SERVICE_TYPE, instance = %instance, port, "mDNS advertised");
            Some(mdns)
        }
        Err(e) => {
            tracing::warn!(error = %e, "mDNS ServiceInfo build failed");
            None
        }
    }
}

async fn handle_host(State(state): State<Arc<AppState>>) -> Json<HostInfoDto> {
    Json(state.host_info())
}

async fn handle_pairing_claim(
    State(state): State<Arc<AppState>>,
    Json(req): Json<PairingClaimRequest>,
) -> Response {
    let now_s = now_unix_secs();
    if req.device_id.trim().is_empty() || req.device_pubkey_hex.trim().len() != 64 {
        return api_error(StatusCode::BAD_REQUEST, "invalid device_id or device_pubkey_hex");
    }

    // Verify device Ed25519 proof BEFORE consuming nonce so a malformed probe doesn't burn the nonce
    // unless the nonce itself is invalid/expired.
    let msg = pairing_proof_message(
        &state.identity.node_id,
        &req.pairing_nonce,
        &req.device_id,
    );
    if let Err(err) = verify_ed25519_hex(&req.device_pubkey_hex, &msg, &req.proof_signature_hex) {
        return api_error(
            StatusCode::UNAUTHORIZED,
            &format!("invalid device pairing signature: {err}"),
        );
    }

    if let Err(err) = state.pairing_nonces.consume(&req.pairing_nonce, now_s) {
        return api_error(StatusCode::UNAUTHORIZED, &err.to_string());
    }
    // Remove persisted bootstrap pairing nonce immediately on consumption so restarts cannot replay it.
    let _ = state.db.delete_meta("bootstrap_pairing_nonce".into()).await;

    let now_ms = now_unix_millis();
    let device = PairedDevice {
        device_id: req.device_id.clone(),
        label: if req.device_label.trim().is_empty() {
            req.device_id.clone()
        } else {
            req.device_label.trim().to_string()
        },
        pubkey_hex: req.device_pubkey_hex.trim().to_ascii_lowercase(),
        paired_at: now_ms,
        last_seen_at: Some(now_ms),
        revoked: false,
    };

    if let Err(err) = state.db.upsert_paired_device(device).await {
        return api_error(StatusCode::INTERNAL_SERVER_ERROR, &err.to_string());
    }

    // Host signs a mutual proof binding its identity + SPKI pin to the paired device.
    let host_proof_msg = format!(
        "kira-host-proof-v1\n{}\n{}\n{}\n{}",
        state.identity.node_id,
        state.tls.spki_sha256,
        req.device_id,
        req.device_pubkey_hex.trim().to_ascii_lowercase()
    );
    let host_proof_hex = state.identity.sign(host_proof_msg.as_bytes());

    let _ = state
        .db
        .append_event(
            "device.paired",
            None,
            None,
            json!({ "deviceId": req.device_id, "label": req.device_label }).to_string(),
        )
        .await;

    (
        StatusCode::OK,
        Json(PairingClaimResponse {
            node_id: state.identity.node_id.clone(),
            label: state.config.label.clone(),
            version: DAEMON_VERSION.to_string(),
            os_arch: DaemonConfig::os_arch(),
            spki_sha256: state.tls.spki_sha256.clone(),
            host_pubkey_hex: state.identity.pubkey_hex.clone(),
            host_proof_hex,
        }),
    )
        .into_response()
}

/// Verifies Ed25519 / RFC 9421 signed HTTP request headers against `paired_devices` + replay cache.
async fn authenticate_http(
    state: &AppState,
    method: &Method,
    uri: &Uri,
    headers: &HeaderMap,
    body: &[u8],
) -> Result<PairedDevice, Response> {
    let device_id = header_str(headers, "x-kira-device-id")
        .ok_or_else(|| api_error(StatusCode::UNAUTHORIZED, "missing X-Kira-Device-Id"))?;
    let ts_str = header_str(headers, "x-kira-timestamp")
        .ok_or_else(|| api_error(StatusCode::UNAUTHORIZED, "missing X-Kira-Timestamp"))?;
    let ts_secs: i64 = ts_str
        .parse()
        .map_err(|_| api_error(StatusCode::UNAUTHORIZED, "invalid X-Kira-Timestamp"))?;
    let nonce = header_str(headers, "x-kira-nonce")
        .ok_or_else(|| api_error(StatusCode::UNAUTHORIZED, "missing X-Kira-Nonce"))?;
    let sig_hex = header_str(headers, "x-kira-signature")
        .or_else(|| extract_rfc9421_signature(headers))
        .ok_or_else(|| api_error(StatusCode::UNAUTHORIZED, "missing X-Kira-Signature"))?;

    let device = state
        .db
        .get_paired_device(device_id.to_string())
        .await
        .map_err(|e| api_error(StatusCode::INTERNAL_SERVER_ERROR, &e.to_string()))?
        .ok_or_else(|| api_error(StatusCode::UNAUTHORIZED, "unknown paired device"))?;
    if device.revoked {
        return Err(api_error(StatusCode::FORBIDDEN, "paired device revoked"));
    }

    let path_and_query = uri
        .path_and_query()
        .map(|pq| pq.as_str())
        .unwrap_or(uri.path());
    let signing_input =
        canonical_http_signing_input(method.as_str(), path_and_query, ts_secs, nonce, body);

    verify_ed25519_hex(&device.pubkey_hex, &signing_input, sig_hex).map_err(|e| {
        api_error(
            StatusCode::UNAUTHORIZED,
            &format!("Ed25519 request verification failed: {e}"),
        )
    })?;

    state
        .replay_guard
        .check_and_record(&device.device_id, nonce, ts_secs, now_unix_secs())
        .map_err(|e| match e {
            CryptoError::ReplayDetected => api_error(StatusCode::CONFLICT, &e.to_string()),
            other => api_error(StatusCode::UNAUTHORIZED, &other.to_string()),
        })?;

    let _ = state
        .db
        .touch_paired_device(device.device_id.clone(), now_unix_millis())
        .await;

    Ok(device)
}

fn header_str<'a>(headers: &'a HeaderMap, name: &str) -> Option<&'a str> {
    headers.get(name)?.to_str().ok().map(str::trim).filter(|s| !s.is_empty())
}

/// Optional RFC 9421 `Signature: sig1=:<hex_or_b64>:` extractor fallback.
fn extract_rfc9421_signature(headers: &HeaderMap) -> Option<&str> {
    let raw = header_str(headers, "signature")?;
    let after_eq = raw.split_once('=')?.1.trim();
    Some(after_eq.trim_matches(':'))
}

async fn handle_poll_events(
    State(state): State<Arc<AppState>>,
    Query(query): Query<EventsQuery>,
    req: Request<Body>,
) -> Response {
    let device = match authenticate_http(&state, req.method(), req.uri(), req.headers(), b"").await {
        Ok(d) => d,
        Err(resp) => return resp,
    };
    state.scheduler.record_foreground_poll(
        &device.device_id,
        query.after.max(0) as u64,
        now_unix_millis(),
    );
    match state.db.poll_events(query.after, query.limit).await {
        Ok(events) => {
            let delivered_seqs: std::collections::HashSet<i64> = if events.is_empty() {
                std::collections::HashSet::new()
            } else {
                crate::scheduler::load_push_subscriptions(&state.db)
                    .await
                    .ok()
                    .and_then(|subs| subs.get(&device.device_id).map(|s| s.delivered_seqs.iter().copied().collect()))
                    .unwrap_or_default()
            };
            let wire: Vec<EventWireDto> = events
                .into_iter()
                .map(|ev| {
                    let mut dto = EventWireDto::from(ev);
                    dto.push_delivered = delivered_seqs.contains(&dto.seq);
                    dto
                })
                .collect();
            Json(json!({ "events": wire })).into_response()
        }
        Err(e) => api_error(StatusCode::INTERNAL_SERVER_ERROR, &e.to_string()),
    }
}

async fn handle_rpc(State(state): State<Arc<AppState>>, req: Request<Body>) -> Response {
    let (parts, body) = req.into_parts();
    let bytes = match to_bytes(body, MAX_REQUEST_BODY_BYTES).await {
        Ok(b) => b,
        Err(e) => return api_error(StatusCode::PAYLOAD_TOO_LARGE, &e.to_string()),
    };
    if let Err(resp) =
        authenticate_http(&state, &parts.method, &parts.uri, &parts.headers, &bytes).await
    {
        return resp;
    }
    let env: RpcEnvelope = match serde_json::from_slice(&bytes) {
        Ok(e) => e,
        Err(e) => return api_error(StatusCode::BAD_REQUEST, &format!("invalid RPC JSON: {e}")),
    };
    match dispatch_rpc(&state, &env.method, env.params).await {
        Ok(result) => Json(json!({
            "jsonrpc": "2.0",
            "id": env.id,
            "result": result,
        }))
        .into_response(),
        Err((status, code, message)) => (
            status,
            Json(json!({
                "jsonrpc": "2.0",
                "id": env.id,
                "error": {
                    "code": code,
                    "message": message,
                }
            })),
        )
            .into_response(),
    }
}

async fn dispatch_rpc(
    state: &AppState,
    method: &str,
    params: Value,
) -> Result<Value, (StatusCode, &'static str, String)> {
    // Route Track D (`kira-cdp`) browser RPC methods cleanly through the `DaemonBrowserHandler` seam!
    if state.browser_handler.handles_rpc_method(method) {
        return state
            .browser_handler
            .handle_rpc(method, params)
            .await
            .map_err(|e| match e {
                BrowserHookError::Unsupported => {
                    (StatusCode::NOT_IMPLEMENTED, "browser_unsupported", e.to_string())
                }
                BrowserHookError::InvalidRequest(m) => {
                    (StatusCode::BAD_REQUEST, "invalid_request", m)
                }
                BrowserHookError::Execution(m) => {
                    (StatusCode::INTERNAL_SERVER_ERROR, "browser_error", m)
                }
            });
    }

    match method {
        "host.info" => Ok(serde_json::to_value(state.host_info()).unwrap_or(Value::Null)),
        "host.status" => {
            let info = state.host_info();
            let routines = state.db.list_routines(false).await.unwrap_or_default();
            let enabled_routines = routines.iter().filter(|r| r.enabled).count();
            let mcp_servers = state.db.list_mcp_servers().await.unwrap_or_default();
            let pending_approvals = state
                .db
                .list_effects(Some("pending_approval".to_string()))
                .await
                .unwrap_or_default()
                .len();
            let workspace_root = default_workspace_root();
            Ok(json!({
                "host": info,
                "uptimeSecs": (now_unix_secs() - state.started_at_secs).max(0),
                "serverTimeMs": now_unix_millis(),
                "workspaceRoot": workspace_root.to_string_lossy(),
                "routinesCount": routines.len(),
                "enabledRoutinesCount": enabled_routines,
                "mcpServersCount": mcp_servers.len(),
                "pendingApprovalsCount": pending_approvals,
            }))
        }
        "fs.list" => {
            let requested = params.get("path").and_then(|v| v.as_str()).unwrap_or(".");
            let max_entries = params
                .get("limit")
                .and_then(|v| v.as_u64())
                .unwrap_or(80)
                .clamp(1, 200) as usize;
            let resolved = resolve_workspace_path(requested)?;
            if is_sensitive_daemon_file(&resolved, &state.config.data_dir) {
                return Err((
                    StatusCode::FORBIDDEN,
                    "forbidden_path",
                    "listing private keys, vault material, or daemon state directories is blocked".into(),
                ));
            }
            let mut rd = tokio::fs::read_dir(&resolved).await.map_err(|e| {
                (
                    StatusCode::BAD_REQUEST,
                    "fs_error",
                    format!("cannot read directory '{}': {e}", resolved.display()),
                )
            })?;
            let mut entries = Vec::new();
            let mut truncated = false;
            while let Ok(Some(entry)) = rd.next_entry().await {
                if entries.len() >= max_entries {
                    truncated = true;
                    break;
                }
                let name = entry.file_name().to_string_lossy().to_string();
                let meta = entry.metadata().await.ok();
                let is_dir = meta.as_ref().map(|m| m.is_dir()).unwrap_or(false);
                let size = meta.as_ref().map(|m| m.len()).unwrap_or(0);
                entries.push(json!({
                    "name": name,
                    "isDir": is_dir,
                    "size": size,
                }));
            }
            entries.sort_by(|a, b| {
                let ad = a["isDir"].as_bool().unwrap_or(false);
                let bd = b["isDir"].as_bool().unwrap_or(false);
                bd.cmp(&ad).then_with(|| {
                    a["name"]
                        .as_str()
                        .unwrap_or("")
                        .cmp(b["name"].as_str().unwrap_or(""))
                })
            });
            Ok(json!({
                "path": resolved.to_string_lossy(),
                "entries": entries,
                "truncated": truncated,
            }))
        }
        "fs.read" => {
            let requested = required_str(&params, "path", "path")?;
            let max_bytes = params
                .get("max_bytes")
                .or_else(|| params.get("maxBytes"))
                .and_then(|v| v.as_u64())
                .unwrap_or(32_768)
                .clamp(256, 131_072) as usize;
            let resolved = resolve_workspace_path(requested)?;
            if is_sensitive_daemon_file(&resolved, &state.config.data_dir) {
                return Err((
                    StatusCode::FORBIDDEN,
                    "forbidden_path",
                    "reading private keys, vault material, or daemon state files is blocked".into(),
                ));
            }
            let meta = tokio::fs::metadata(&resolved).await.map_err(|e| {
                (
                    StatusCode::BAD_REQUEST,
                    "fs_error",
                    format!("cannot stat '{}': {e}", resolved.display()),
                )
            })?;
            if !meta.is_file() {
                return Err((
                    StatusCode::BAD_REQUEST,
                    "not_a_regular_file",
                    format!("'{}' is not a regular file", resolved.display()),
                ));
            }
            let file = tokio::fs::File::open(&resolved).await.map_err(|e| {
                (
                    StatusCode::BAD_REQUEST,
                    "fs_error",
                    format!("cannot open '{}': {e}", resolved.display()),
                )
            })?;
            let fd_meta = file.metadata().await.map_err(|e| {
                (
                    StatusCode::BAD_REQUEST,
                    "fs_error",
                    format!("cannot stat opened file '{}': {e}", resolved.display()),
                )
            })?;
            if !fd_meta.is_file() {
                return Err((
                    StatusCode::BAD_REQUEST,
                    "not_a_regular_file",
                    format!("'{}' is not a regular file", resolved.display()),
                ));
            }
            let cap_hint = (max_bytes + 1)
                .min(usize::try_from(fd_meta.len().saturating_add(1)).unwrap_or(max_bytes + 1));
            let mut raw = Vec::with_capacity(cap_hint);
            {
                use tokio::io::AsyncReadExt;
                file.take((max_bytes + 1) as u64)
                    .read_to_end(&mut raw)
                    .await
                    .map_err(|e| {
                        (
                            StatusCode::BAD_REQUEST,
                            "fs_error",
                            format!("cannot read '{}': {e}", resolved.display()),
                        )
                    })?;
            }
            let truncated = raw.len() > max_bytes;
            let slice = &raw[..raw.len().min(max_bytes)];
            let content = String::from_utf8_lossy(slice).to_string();
            Ok(json!({
                "path": resolved.to_string_lossy(),
                "bytes": fd_meta.len(),
                "truncated": truncated,
                "content": content,
            }))
        }
        "workspace.exec" => {
            let command = required_str(&params, "command", "command")?;
            if command.trim().is_empty() || command.len() > 4_096 {
                return Err((
                    StatusCode::BAD_REQUEST,
                    "invalid_request",
                    "command must be 1..4096 characters".into(),
                ));
            }
            let cwd_raw = params.get("cwd").and_then(|v| v.as_str()).unwrap_or(".");
            let cwd = resolve_workspace_path(cwd_raw)?;
            let timeout_secs = params
                .get("timeout_secs")
                .or_else(|| params.get("timeoutSecs"))
                .and_then(|v| v.as_u64())
                .unwrap_or(30)
                .clamp(1, 120);
            let started = std::time::Instant::now();
            let mut cmd = tokio::process::Command::new("sh");
            cmd.arg("-c")
                .arg(command)
                .current_dir(&cwd)
                .stdin(std::process::Stdio::null())
                .stdout(std::process::Stdio::piped())
                .stderr(std::process::Stdio::piped())
                .kill_on_drop(true);
            scrub_child_env(&mut cmd);
            #[cfg(unix)]
            cmd.process_group(0);
            let mut child = cmd.spawn().map_err(|e| {
                (
                    StatusCode::INTERNAL_SERVER_ERROR,
                    "exec_failed",
                    format!("failed to spawn shell command: {e}"),
                )
            })?;
            match wait_child_bounded(&mut child, timeout_secs, 64 * 1024, 32 * 1024).await {
                Ok(BoundedExecOutput::Finished {
                    exit_code,
                    stdout,
                    stderr,
                }) => Ok(json!({
                    "cwd": cwd.to_string_lossy(),
                    "exitCode": exit_code,
                    "timedOut": false,
                    "durationMs": started.elapsed().as_millis() as u64,
                    "stdout": stdout.chars().take(16_384).collect::<String>(),
                    "stderr": stderr.chars().take(8_192).collect::<String>(),
                })),
                Ok(BoundedExecOutput::TimedOut) => Ok(json!({
                    "cwd": cwd.to_string_lossy(),
                    "exitCode": -1,
                    "timedOut": true,
                    "durationMs": started.elapsed().as_millis() as u64,
                    "stdout": "",
                    "stderr": format!("command timed out after {timeout_secs}s"),
                })),
                Err(e) => Err((
                    StatusCode::INTERNAL_SERVER_ERROR,
                    "exec_failed",
                    format!("command wait failed: {e}"),
                )),
            }
        }

        // --- Reusable Parameterized Daemon Scripts (`kira_script_*` remote backend) ---
        "scripts.list" => {
            let scripts = load_daemon_scripts(&state.db).await?;
            let list: Vec<Value> = scripts
                .values()
                .map(|s| {
                    json!({
                        "scriptId": s.script_id,
                        "name": s.name,
                        "description": s.description,
                        "runtime": s.runtime,
                        "source": s.source,
                        "defaultArgs": s.default_args,
                        "defaultCron": s.default_cron,
                        "defaultNotifyPolicy": s.default_notify_policy,
                        "runCount": s.run_count,
                        "lastRunAt": s.last_run_at,
                        "lastStatus": s.last_status,
                        "updatedAt": s.updated_at,
                    })
                })
                .collect();
            Ok(json!({ "scripts": list }))
        }
        "scripts.save" => {
            let script_id = validate_sync_segment(
                required_str(&params, "script_id", "scriptId")?,
                "script_id",
            )?;
            let name = params
                .get("name")
                .and_then(Value::as_str)
                .unwrap_or(&script_id)
                .trim()
                .to_string();
            let description = params
                .get("description")
                .and_then(Value::as_str)
                .unwrap_or("")
                .to_string();
            let runtime = params
                .get("runtime")
                .and_then(Value::as_str)
                .unwrap_or("sh")
                .trim()
                .to_ascii_lowercase();
            if !matches!(runtime.as_str(), "sh" | "bash" | "python3" | "node") {
                return Err((
                    StatusCode::BAD_REQUEST,
                    "invalid_runtime",
                    "runtime must be one of: sh, bash, python3, node".into(),
                ));
            }
            let source = required_str(&params, "source", "source")?.to_string();
            if source.len() > 64 * 1024 {
                return Err((
                    StatusCode::BAD_REQUEST,
                    "script_too_large",
                    "script source exceeds 64 KiB limit".into(),
                ));
            }
            let default_args = params
                .get("default_args")
                .or_else(|| params.get("defaultArgs"))
                .cloned();
            let default_cron = params
                .get("default_cron")
                .or_else(|| params.get("defaultCron"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string);
            let default_notify_policy = params
                .get("default_notify_policy")
                .or_else(|| params.get("defaultNotifyPolicy"))
                .or_else(|| params.get("notify_on"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| matches!(*s, "action_or_error" | "every_run" | "errors_only"))
                .map(ToString::to_string);
            let _guard = daemon_scripts_lock().lock().await;
            let mut scripts = load_daemon_scripts(&state.db).await?;
            let prev = scripts.get(&script_id).cloned();
            let now = now_unix_millis();
            scripts.insert(
                script_id.clone(),
                DaemonScriptRecord {
                    script_id: script_id.clone(),
                    name,
                    description,
                    runtime,
                    source,
                    default_args: default_args.or_else(|| prev.as_ref().and_then(|p| p.default_args.clone())),
                    default_cron: default_cron.or_else(|| prev.as_ref().and_then(|p| p.default_cron.clone())),
                    default_notify_policy: default_notify_policy
                        .or_else(|| prev.as_ref().and_then(|p| p.default_notify_policy.clone())),
                    run_count: prev.as_ref().map(|p| p.run_count).unwrap_or(0),
                    last_run_at: prev.as_ref().and_then(|p| p.last_run_at),
                    last_status: prev.as_ref().and_then(|p| p.last_status.clone()),
                    updated_at: now,
                },
            );
            save_daemon_scripts(&state.db, &scripts).await?;
            Ok(json!({ "scriptId": script_id, "saved": true }))
        }
        "scripts.delete" => {
            let script_id = validate_sync_segment(
                required_str(&params, "script_id", "scriptId")?,
                "script_id",
            )?;
            let _guard = daemon_scripts_lock().lock().await;
            let mut scripts = load_daemon_scripts(&state.db).await?;
            let deleted = scripts.remove(&script_id).is_some();
            save_daemon_scripts(&state.db, &scripts).await?;
            Ok(json!({ "deleted": deleted }))
        }
        "scripts.run" => {
            let script_id = validate_sync_segment(
                required_str(&params, "script_id", "scriptId")?,
                "script_id",
            )?;
            let args = params
                .get("args")
                .or_else(|| params.get("arguments"))
                .cloned()
                .unwrap_or_else(|| json!({}));
            let timeout_secs = params
                .get("timeout_secs")
                .or_else(|| params.get("timeoutSecs"))
                .and_then(Value::as_u64)
                .unwrap_or(30)
                .clamp(1, 120);
            run_saved_script_on_db(&state.db, &script_id, &args, timeout_secs).await
        }

        // --- Hosted MCP Management & Dispatch ---
        "mcp.list_servers" => {
            let rows = state
                .db
                .list_mcp_servers()
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "servers": rows }))
        }
        "mcp.upsert_server" => {
            let server_id = params
                .get("server_id")
                .or_else(|| params.get("serverId"))
                .and_then(|v| v.as_str())
                .filter(|s| !s.trim().is_empty())
                .ok_or_else(|| {
                    (
                        StatusCode::BAD_REQUEST,
                        "invalid_request",
                        "missing server_id".to_string(),
                    )
                })?
                .to_string();
            let label = params
                .get("label")
                .and_then(|v| v.as_str())
                .unwrap_or(&server_id)
                .to_string();
            let transport = params
                .get("transport")
                .and_then(|v| v.as_str())
                .unwrap_or("stdio")
                .to_string();
            let command = params
                .get("command")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            let args_json = params
                .get("args")
                .map(|v| v.to_string())
                .unwrap_or_else(|| "[]".to_string());
            let cwd = params
                .get("cwd")
                .and_then(|v| v.as_str())
                .unwrap_or(".")
                .to_string();
            let env_grant_id = params
                .get("env_grant_id")
                .or_else(|| params.get("envGrantId"))
                .and_then(|v| v.as_str())
                .map(ToString::to_string);
            let remote_url = params
                .get("remote_url")
                .or_else(|| params.get("remoteUrl"))
                .and_then(|v| v.as_str())
                .map(ToString::to_string);
            let enabled = params
                .get("enabled")
                .and_then(|v| v.as_bool())
                .unwrap_or(true);
            let now = now_unix_millis();
            state
                .db
                .upsert_mcp_server(HostedMcpServerRow {
                    server_id: server_id.clone(),
                    label,
                    transport,
                    command,
                    args_json,
                    cwd,
                    env_grant_id,
                    remote_url,
                    enabled,
                    consecutive_failures: 0,
                    circuit_open: false,
                    created_at: now,
                    updated_at: now,
                })
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            state.mcp.stop_server(&server_id).await;
            Ok(json!({ "serverId": server_id, "saved": true }))
        }
        "mcp.remove_server" => {
            let server_id = required_str(&params, "server_id", "serverId")?;
            state.mcp.stop_server(server_id).await;
            let deleted = state
                .db
                .delete_mcp_server(server_id.to_string())
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "deleted": deleted }))
        }
        "mcp.reset_circuit" => {
            let server_id = required_str(&params, "server_id", "serverId")?;
            let reset = state
                .db
                .reset_mcp_circuit(server_id.to_string())
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "reset": reset }))
        }
        "mcp.initialize" => {
            let server_id = required_str(&params, "server_id", "serverId")?;
            state
                .mcp
                .initialize(server_id)
                .await
                .map_err(map_mcp_err)
        }
        "mcp.list_tools" => {
            let server_id = required_str(&params, "server_id", "serverId")?;
            let tools = state
                .mcp
                .list_tools(server_id)
                .await
                .map_err(map_mcp_err)?;
            Ok(json!({ "tools": tools }))
        }
        "mcp.call_tool" => {
            let server_id = required_str(&params, "server_id", "serverId")?;
            let tool_name = required_str(&params, "tool_name", "toolName")?;
            let arguments = params
                .get("arguments")
                .cloned()
                .unwrap_or_else(|| json!({}));
            let expected_digest = params
                .get("expected_tool_digest")
                .or_else(|| params.get("expectedToolDigest"))
                .and_then(|v| v.as_str());
            let resp = state
                .mcp
                .call_tool(server_id, tool_name, arguments, expected_digest)
                .await
                .map_err(map_mcp_err)?;
            Ok(json!({
                "text": resp.text,
                "structured": resp.structured,
                "isError": resp.is_error,
            }))
        }
        "mcp.extension" => {
            let server_id = required_str(&params, "server_id", "serverId")?;
            let ext_method = required_str(&params, "method", "extMethod")?;
            let ext_params = params.get("params").cloned().unwrap_or_else(|| json!({}));
            state
                .mcp
                .call_extension(server_id, ext_method, ext_params)
                .await
                .map_err(map_mcp_err)
        }

        // --- Persistent Routines & Occurrences ---
        "routines.list" => {
            let rows = state
                .db
                .list_routines(false)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "routines": rows }))
        }
        "routines.upsert" => {
            let routine_id = required_str(&params, "routine_id", "routineId")?.to_string();
            let space_id = params
                .get("space_id")
                .or_else(|| params.get("spaceId"))
                .and_then(|v| v.as_str())
                .unwrap_or("default")
                .to_string();
            let origin_chat_id = params
                .get("origin_chat_id")
                .or_else(|| params.get("originChatId"))
                .or_else(|| params.get("chat_id"))
                .and_then(|v| v.as_str())
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string);
            let name = required_str(&params, "name", "name")?.to_string();
            let cron_expr = required_str(&params, "cron_expr", "cronExpr")?.to_string();
            let timezone = params
                .get("timezone")
                .and_then(|v| v.as_str())
                .unwrap_or("UTC")
                .to_string();
            let missed_policy = params
                .get("missed_policy")
                .or_else(|| params.get("missedPolicy"))
                .and_then(|v| v.as_str())
                .unwrap_or("coalesce_latest")
                .to_string();
            let steps_json = params
                .get("steps")
                .map(|v| v.to_string())
                .or_else(|| {
                    params
                        .get("steps_json")
                        .and_then(|v| v.as_str())
                        .map(ToString::to_string)
                })
                .unwrap_or_else(|| "[]".to_string());
            let enabled = params
                .get("enabled")
                .and_then(|v| v.as_bool())
                .unwrap_or(true);
            let parsed_steps = crate::scheduler::validate_routine_definition(
                &cron_expr,
                &timezone,
                &missed_policy,
                &steps_json,
            )
            .map_err(|e| (StatusCode::BAD_REQUEST, "invalid_routine", e.to_string()))?;
            let is_recurring_script = !cron_expr.trim().starts_with("once:")
                && parsed_steps.iter().any(|s| s.kind == "script");
            let raw_notify_policy = params
                .get("notify_policy")
                .or_else(|| params.get("notifyPolicy"))
                .or_else(|| params.get("notify_on"))
                .or_else(|| params.get("notifyOn"))
                .and_then(Value::as_str)
                .map(|s| s.trim().to_ascii_lowercase());
            let notify_policy = match raw_notify_policy.as_deref() {
                Some("action_or_error") | Some("action_only") => "action_or_error".to_string(),
                Some("errors_only") => "errors_only".to_string(),
                Some("every_run") => "every_run".to_string(),
                _ if is_recurring_script => "action_or_error".to_string(),
                _ => "every_run".to_string(),
            };
            state
                .db
                .upsert_routine(RoutineRow {
                    routine_id: routine_id.clone(),
                    space_id,
                    origin_chat_id: origin_chat_id.clone(),
                    name,
                    cron_expr,
                    timezone,
                    missed_policy,
                    steps_json,
                    enabled,
                    updated_at: now_unix_millis(),
                    last_run_at: None,
                    last_status: None,
                    last_error: None,
                    notify_policy: notify_policy.clone(),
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
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({
                "routineId": routine_id,
                "originChatId": origin_chat_id,
                "notifyPolicy": notify_policy,
                "saved": true
            }))
        }
        "routines.set_enabled" => {
            let routine_id = required_str(&params, "routine_id", "routineId")?;
            let enabled = params
                .get("enabled")
                .and_then(Value::as_bool)
                .ok_or_else(|| {
                    (
                        StatusCode::BAD_REQUEST,
                        "invalid_request",
                        "enabled boolean is required".into(),
                    )
                })?;
            let updated = state
                .db
                .set_routine_enabled(routine_id.to_string(), enabled, now_unix_millis())
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "routineId": routine_id, "enabled": enabled, "updated": updated }))
        }
        "routines.update_notify_policy" => {
            let routine_id = required_str(&params, "routine_id", "routineId")?;
            let raw = params
                .get("notify_policy")
                .or_else(|| params.get("notifyPolicy"))
                .or_else(|| params.get("notify_on"))
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim()
                .to_ascii_lowercase();
            let normalized = match raw.as_str() {
                "action_or_error" | "action_only" => "action_or_error",
                "every_run" => "every_run",
                "errors_only" => "errors_only",
                _ => {
                    return Err((
                        StatusCode::BAD_REQUEST,
                        "invalid_request",
                        "notify_policy must be action_or_error, every_run, or errors_only".into(),
                    ))
                }
            };
            let updated = state
                .db
                .set_routine_notify_policy(
                    routine_id.to_string(),
                    normalized.to_string(),
                    now_unix_millis(),
                )
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "routineId": routine_id, "notifyPolicy": normalized, "updated": updated }))
        }
        "routines.delete" => {
            let routine_id = required_str(&params, "routine_id", "routineId")?;
            let deleted = state
                .db
                .delete_routine(routine_id.to_string())
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "deleted": deleted }))
        }
        "routines.occurrences" => {
            let routine_id = required_str(&params, "routine_id", "routineId")?;
            let limit = params.get("limit").and_then(|v| v.as_i64()).unwrap_or(50);
            let rows = state
                .db
                .list_occurrences_for_routine(routine_id.to_string(), limit)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "occurrences": rows }))
        }
        "routines.trigger_now" => {
            let routine_id = required_str(&params, "routine_id", "routineId")?;
            let routines = state
                .db
                .list_routines(false)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            let routine = routines
                .into_iter()
                .find(|r| r.routine_id == routine_id)
                .ok_or_else(|| {
                    (
                        StatusCode::NOT_FOUND,
                        "not_found",
                        format!("unknown routine {routine_id}"),
                    )
                })?;
            let now = now_unix_millis();
            let occ_id = deterministic_occurrence_id(&routine.routine_id, now);
            state
                .db
                .ensure_occurrence(ScheduledOccurrenceRow {
                    occurrence_id: occ_id.clone(),
                    routine_id: routine.routine_id.clone(),
                    scheduled_for_ms: now,
                    status: "pending".to_string(),
                    started_at: None,
                    finished_at: None,
                    last_error: None,
                })
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            let outcome = state
                .scheduler
                .execute_occurrence(&routine, &occ_id)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "routine_error", e.to_string()))?;
            Ok(match outcome {
                crate::scheduler::StepExecutionOutcome::Completed { final_output } => json!({
                    "occurrenceId": occ_id,
                    "status": "completed",
                    "output": final_output,
                }),
                crate::scheduler::StepExecutionOutcome::AwaitingApproval {
                    effect_id,
                    step_index,
                } => json!({
                    "occurrenceId": occ_id,
                    "status": "awaiting_approval",
                    "effectId": effect_id,
                    "stepIndex": step_index,
                }),
            })
        }
        "approvals.list" => {
            let status = params
                .get("status")
                .and_then(|v| v.as_str())
                .map(ToString::to_string);
            let rows = state
                .db
                .list_effects(status)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "effects": rows }))
        }
        // --- Zero-knowledge E2EE multi-device sync hub (opaque ciphertext batches) ---
        "sync.list_peers" => {
            let hub_id = validate_sync_segment(required_str(&params, "hub_id", "hubId")?, "hub_id")?;
            let devices = state
                .db
                .list_sync_peers(hub_id)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "devices": devices }))
        }
        "sync.list_batches" => {
            let hub_id = validate_sync_segment(required_str(&params, "hub_id", "hubId")?, "hub_id")?;
            let device_dir =
                validate_sync_segment(required_str(&params, "device_dir", "deviceDir")?, "device_dir")?;
            let after_file = params
                .get("after_file")
                .or_else(|| params.get("afterFile"))
                .and_then(|v| v.as_str())
                .map(ToString::to_string);
            let files = state
                .db
                .list_sync_batches(hub_id, device_dir, after_file)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            let batches: Vec<Value> = files.into_iter().map(|f| json!({ "file_name": f })).collect();
            Ok(json!({ "batches": batches }))
        }
        "sync.push_batch" => {
            let hub_id = validate_sync_segment(required_str(&params, "hub_id", "hubId")?, "hub_id")?;
            let device_dir =
                validate_sync_segment(required_str(&params, "device_dir", "deviceDir")?, "device_dir")?;
            let file_name =
                validate_sync_segment(required_str(&params, "file_name", "fileName")?, "file_name")?;
            let envelope_b64 = required_str(&params, "envelope_b64", "envelopeB64")?.to_string();
            if envelope_b64.len() > 22 * 1024 * 1024 {
                return Err((
                    StatusCode::PAYLOAD_TOO_LARGE,
                    "batch_too_large",
                    "sync batch exceeds 16 MiB limit".into(),
                ));
            }
            state
                .db
                .put_sync_batch(hub_id, device_dir, file_name, envelope_b64)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "stored": true }))
        }
        "sync.pull_batch" => {
            let hub_id = validate_sync_segment(required_str(&params, "hub_id", "hubId")?, "hub_id")?;
            let device_dir =
                validate_sync_segment(required_str(&params, "device_dir", "deviceDir")?, "device_dir")?;
            let file_name =
                validate_sync_segment(required_str(&params, "file_name", "fileName")?, "file_name")?;
            let maybe = state
                .db
                .get_sync_batch(hub_id, device_dir, file_name)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            match maybe {
                Some(b64) => Ok(json!({ "envelope_b64": b64 })),
                None => Err((StatusCode::NOT_FOUND, "batch_not_found", "sync batch not found".into())),
            }
        }
        "push.register" => {
            let device_id = required_str(&params, "device_id", "deviceId")?.trim().to_string();
            let relay_url = required_str(&params, "relay_url", "relayUrl")?.trim().trim_end_matches('/').to_string();
            let push_handle = required_str(&params, "push_handle", "pushHandle")?.trim().to_string();
            let kid = required_str(&params, "kid", "kid")?.trim().to_string();
            let key_b64 = required_str(&params, "key_b64", "keyB64")?.trim().to_string();
            let epoch = params.get("epoch").and_then(Value::as_u64).unwrap_or(1) as u32;
            let redact_lock_screen = params
                .get("redact_lock_screen")
                .or_else(|| params.get("redactLockScreen"))
                .and_then(Value::as_bool)
                .unwrap_or(false);
            let sound = params
                .get("sound")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty() && s.len() <= 64)
                .map(ToString::to_string)
                .or_else(|| Some("kira_chime.caf".to_string()));
            crate::scheduler::validate_push_relay_url_static(&relay_url)
                .map_err(|msg| (StatusCode::BAD_REQUEST, "invalid_params", msg))?;
            use base64::Engine as _;
            let decoded_key = base64::engine::general_purpose::STANDARD
                .decode(&key_b64)
                .map_err(|_| (StatusCode::BAD_REQUEST, "invalid_params", "key_b64 must be valid base64".into()))?;
            if decoded_key.len() != 32 {
                return Err((
                    StatusCode::BAD_REQUEST,
                    "invalid_params",
                    "key_b64 must decode to exactly 32 bytes".into(),
                ));
            }
            let count = state
                .scheduler
                .register_push_subscription(
                    device_id.clone(),
                    relay_url,
                    push_handle,
                    kid,
                    key_b64,
                    epoch,
                    redact_lock_screen,
                    sound,
                )
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e))?;
            Ok(json!({ "registered": true, "deviceId": device_id, "count": count }))
        }
        "push.unregister" => {
            let device_id = required_str(&params, "device_id", "deviceId")?.trim().to_string();
            let (removed, count) = state
                .scheduler
                .unregister_push_subscription(&device_id)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e))?;
            Ok(json!({ "removed": removed, "count": count }))
        }
        "push.status" => {
            let subs = crate::scheduler::load_push_subscriptions(&state.db)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e))?;
            let devices: Vec<Value> = subs
                .values()
                .map(|s| {
                    json!({
                        "deviceId": s.device_id,
                        "kid": s.kid,
                        "epoch": s.epoch,
                        "counter": s.counter,
                        "updatedAt": s.updated_at,
                    })
                })
                .collect();
            Ok(json!({ "enabled": !subs.is_empty(), "count": subs.len(), "devices": devices }))
        }
        "turn.start" => {
            let req: crate::turn_runner::TurnStartRequest =
                serde_json::from_value(params).map_err(|e| {
                    (StatusCode::BAD_REQUEST, "invalid_request", format!("invalid turn.start params: {e}"))
                })?;
            state.turn_runner.start_turn(req).await
        }
        "turn.poll" => {
            let turn_id = required_str(&params, "turn_id", "turnId")?;
            let after_seq = params
                .get("afterDeltaSeq")
                .or_else(|| params.get("after_delta_seq"))
                .and_then(Value::as_u64)
                .unwrap_or(0);
            let wait_ms = params
                .get("waitMs")
                .or_else(|| params.get("wait_ms"))
                .and_then(Value::as_u64)
                .unwrap_or(0)
                .min(15_000);
            state.turn_runner.poll_turn(turn_id, after_seq, wait_ms).await
        }
        "turn.cancel" => {
            let turn_id = required_str(&params, "turn_id", "turnId")?;
            state.turn_runner.cancel_turn(turn_id).await
        }
        "turn.bridge_result" => {
            let turn_id = required_str(&params, "turn_id", "turnId")?;
            let call_id = required_str(&params, "call_id", "callId")?;
            let result_json = params
                .get("resultJson")
                .or_else(|| params.get("result_json"))
                .and_then(Value::as_str)
                .unwrap_or("{}")
                .to_string();
            let is_error = params
                .get("isError")
                .or_else(|| params.get("is_error"))
                .and_then(Value::as_bool)
                .unwrap_or(false);
            state
                .turn_runner
                .submit_bridge_result(turn_id, call_id, result_json, is_error)
                .await
        }
        "turn.provision_auth" => {
            let provider_key = required_str(&params, "provider_key", "providerKey")?.trim().to_string();
            let label = params
                .get("label")
                .and_then(Value::as_str)
                .unwrap_or(&provider_key)
                .to_string();
            let secret_value = required_str(&params, "secret_value", "secretValue")?;
            let expires_at = params
                .get("expiresAt")
                .or_else(|| params.get("expires_at"))
                .and_then(Value::as_i64);
            let grant_id = format!("llm_{}", random_hex(8));
            let sealed = state
                .vault
                .seal_grant(
                    &grant_id,
                    crate::turn_runner::LLM_PROVIDER_GRANT_SCOPE,
                    secret_value.as_bytes(),
                )
                .map_err(|e| (StatusCode::LOCKED, "vault_error", e.to_string()))?;
            // Revoke any older grant for this exact provider_key so only the newest rotated key stays active.
            if let Ok(existing) = state.db.list_vault_grant_summaries().await {
                for g in existing {
                    if !g.revoked
                        && g.scope == crate::turn_runner::LLM_PROVIDER_GRANT_SCOPE
                        && g.provider_or_server == provider_key
                    {
                        let _ = state.db.revoke_vault_grant(g.grant_id).await;
                    }
                }
            }
            state
                .db
                .upsert_vault_grant(VaultGrantRow {
                    grant_id: grant_id.clone(),
                    scope: crate::turn_runner::LLM_PROVIDER_GRANT_SCOPE.to_string(),
                    label,
                    provider_or_server: provider_key.clone(),
                    nonce_hex: sealed.nonce_hex,
                    ciphertext_b64: sealed.ciphertext_b64,
                    expires_at,
                    created_at: now_unix_millis(),
                    revoked: false,
                })
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "ok": true, "grantId": grant_id, "providerKey": provider_key }))
        }
        "turn.revoke_auth" => {
            let target_key = params
                .get("providerKey")
                .or_else(|| params.get("provider_key"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty());
            let grants = state
                .db
                .list_vault_grant_summaries()
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            let mut revoked_count = 0usize;
            for g in grants {
                if !g.revoked
                    && g.scope == crate::turn_runner::LLM_PROVIDER_GRANT_SCOPE
                    && target_key.map(|k| g.provider_or_server == k).unwrap_or(true)
                {
                    if state.db.revoke_vault_grant(g.grant_id).await.unwrap_or(false) {
                        revoked_count += 1;
                    }
                }
            }
            Ok(json!({ "ok": true, "revokedCount": revoked_count }))
        }
        "turn.auth_status" => {
            let grants = state
                .db
                .list_vault_grant_summaries()
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            let active: Vec<Value> = grants
                .into_iter()
                .filter(|g| !g.revoked && g.scope == crate::turn_runner::LLM_PROVIDER_GRANT_SCOPE)
                .map(|g| {
                    json!({
                        "grantId": g.grant_id,
                        "label": g.label,
                        "providerKey": g.provider_or_server,
                        "createdAt": g.created_at,
                        "expiresAt": g.expires_at,
                    })
                })
                .collect();
            Ok(json!({ "count": active.len(), "providers": active }))
        }
        "sync.chat_push" => {
            let events_arr = params
                .get("events")
                .and_then(Value::as_array)
                .cloned()
                .unwrap_or_else(|| vec![params.clone()]);
            let mut last_cursor = 0i64;
            let mut count = 0usize;
            for item in events_arr {
                let row: crate::db::ChatSyncEventRow = serde_json::from_value(item).map_err(|e| {
                    (StatusCode::BAD_REQUEST, "invalid_request", format!("invalid chat sync item: {e}"))
                })?;
                let c = state
                    .db
                    .upsert_chat_sync_event(row)
                    .await
                    .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
                if c > last_cursor {
                    last_cursor = c;
                }
                count += 1;
            }
            Ok(json!({ "ok": true, "synced": count, "lastCursor": last_cursor }))
        }
        "sync.chat_pull" => {
            let after_cursor = params
                .get("afterCursor")
                .or_else(|| params.get("after_cursor"))
                .and_then(Value::as_i64)
                .unwrap_or(0);
            let chat_id = params
                .get("chatId")
                .or_else(|| params.get("chat_id"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string);
            let limit = params.get("limit").and_then(Value::as_i64).unwrap_or(200);
            let events = state
                .db
                .pull_chat_sync_events(after_cursor, chat_id, limit)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            let next_cursor = events.last().map(|e| e.cursor).unwrap_or(after_cursor);
            Ok(json!({
                "events": events,
                "nextCursor": next_cursor,
            }))
        }
        "sync.chat_ack_purge" => {
            let turn_id = params
                .get("turnId")
                .or_else(|| params.get("turn_id"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string);
            let chat_id = params
                .get("chatId")
                .or_else(|| params.get("chat_id"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string);
            let message_id = params
                .get("messageId")
                .or_else(|| params.get("message_id"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string);
            let purged = state
                .db
                .purge_chat_sync_data(turn_id, chat_id, message_id)
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            Ok(json!({ "ok": true, "purged": purged }))
        }
        "push.notify" => {
            let kind = params
                .get("kind")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("turn.completed")
                .to_string();
            let title = params
                .get("title")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("Kira update")
                .to_string();
            let body = params
                .get("body")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("Background update ready.")
                .to_string();
            let space_id = params
                .get("space_id")
                .or_else(|| params.get("spaceId"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string);
            let chat_id = params
                .get("chat_id")
                .or_else(|| params.get("chatId"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .map(ToString::to_string);
            let category = params
                .get("category")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("KIRA_GENERAL")
                .to_string();
            let deep_link = params
                .get("deep_link")
                .or_else(|| params.get("deepLink"))
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| s.starts_with("kira://"))
                .map(ToString::to_string)
                .unwrap_or_else(|| match (space_id.as_deref(), chat_id.as_deref()) {
                    (Some(sid), Some(cid)) => format!("kira://chat/{cid}?space={sid}"),
                    (None, Some(cid)) => format!("kira://chat/{cid}"),
                    _ => "kira://home".to_string(),
                });
            let force_immediate = params
                .get("force_immediate")
                .or_else(|| params.get("forceImmediate"))
                .and_then(Value::as_bool)
                .unwrap_or(true);
            let record = state
                .db
                .append_event(
                    kind.clone(),
                    None,
                    chat_id.clone(),
                    json!({
                        "title": title,
                        "body": body,
                        "space_id": space_id,
                        "origin_chat_id": chat_id,
                        "deep_link": deep_link,
                        "notify": true,
                        "finished_at": now_unix_millis(),
                    })
                    .to_string(),
                )
                .await
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
            let seq = record.seq.max(0) as u64;
            let event_id = state.scheduler.canonical_event_id(seq);
            let summary = state
                .scheduler
                .dispatch_event_push(crate::scheduler::DaemonPushEvent {
                    seq,
                    kind,
                    title,
                    body,
                    category,
                    thread_id: chat_id.clone(),
                    space_id,
                    chat_id,
                    effect_id: None,
                    deep_link,
                    force_immediate,
                })
                .await;
            Ok(json!({
                "ok": true,
                "eventId": event_id,
                "eventSeq": seq,
                "subscriptions": summary.subscriptions,
                "delivered": summary.delivered,
                "failed": summary.failed,
                "skippedForeground": summary.skipped_foreground,
                "deferredGrace": summary.deferred_grace,
            }))
        }
        "daemon.self_update" => {
            let Some(release_pk) = state
                .config
                .release_pubkey_hex
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty())
            else {
                return Err((
                    StatusCode::PRECONDITION_FAILED,
                    "release_key_missing",
                    "OTA release_pubkey_hex is not configured".into(),
                ));
            };
            let requested_tag = params
                .get("tag")
                .and_then(|v| v.as_str())
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty());
            let should_restart = params
                .get("restart")
                .and_then(|v| v.as_bool())
                .unwrap_or(true);
            let current_bin = std::env::current_exe().map_err(|e| {
                (
                    StatusCode::INTERNAL_SERVER_ERROR,
                    "self_update_exe_error",
                    format!("cannot locate current executable: {e}"),
                )
            })?;
            let report = execute_github_self_update(
                release_pk,
                &current_bin,
                DAEMON_VERSION,
                requested_tag.as_deref(),
                None,
                None,
            )
            .await
            .map_err(|e| {
                (
                    StatusCode::BAD_GATEWAY,
                    "self_update_failed",
                    e.to_string(),
                )
            })?;
            let _ = state
                .db
                .append_event(
                    "daemon.self_update",
                    None,
                    None,
                    json!({
                        "from": report.from_version,
                        "to": report.to_version,
                        "tag": report.tag,
                        "alreadyLatest": report.already_latest,
                        "sha256": report.sha256,
                    })
                    .to_string(),
                )
                .await;
            let restarting = !report.already_latest && should_restart;
            if restarting {
                let mcp = state.mcp.clone();
                let browser = state.browser_handler.clone();
                let db = state.db.clone();
                schedule_self_restart_with_cleanup(current_bin, move || async move {
                    tracing::info!(
                        "OTA restart: shutting down MCP servers, hibernating browser sessions, and checkpointing SQLite WAL"
                    );
                    mcp.shutdown_all().await;
                    browser.shutdown_all().await;
                    if let Err(err) = db.checkpoint_wal().await {
                        tracing::warn!(error = %err, "SQLite WAL checkpoint before OTA exec failed");
                    }
                });
            }
            Ok(json!({
                "ok": true,
                "updated": !report.already_latest,
                "alreadyLatest": report.already_latest,
                "from": report.from_version,
                "to": report.to_version,
                "tag": report.tag,
                "sha256": report.sha256,
                "restarting": restarting,
            }))
        }
        _ => Err((
            StatusCode::NOT_FOUND,
            "method_not_found",
            format!("unknown RPC method '{method}'"),
        )),
    }
}

const DAEMON_SCRIPTS_META_KEY: &str = "daemon_scripts_v1";
const CHILD_ENV_ALLOWLIST: &[&str] = &[
    "PATH", "HOME", "LANG", "LC_ALL", "TERM", "TMPDIR", "USER", "TZ",
];

fn daemon_scripts_lock() -> &'static tokio::sync::Mutex<()> {
    static LOCK: std::sync::OnceLock<tokio::sync::Mutex<()>> = std::sync::OnceLock::new();
    LOCK.get_or_init(|| tokio::sync::Mutex::new(()))
}

fn scrub_child_env(cmd: &mut tokio::process::Command) {
    cmd.env_clear();
    for key in CHILD_ENV_ALLOWLIST {
        if let Ok(val) = std::env::var(key) {
            cmd.env(key, val);
        }
    }
}

pub(crate) enum BoundedExecOutput {
    Finished {
        exit_code: i32,
        stdout: String,
        stderr: String,
    },
    TimedOut,
}

async fn drain_pipe_bounded<R>(mut reader: R, cap: usize, kept: Arc<std::sync::Mutex<Vec<u8>>>)
where
    R: tokio::io::AsyncRead + Unpin,
{
    use tokio::io::AsyncReadExt;
    let mut scratch = [0u8; 8192];
    loop {
        match reader.read(&mut scratch).await {
            Ok(0) | Err(_) => break,
            Ok(n) => {
                let mut guard = kept.lock().unwrap_or_else(|e| e.into_inner());
                let rem = cap.saturating_sub(guard.len());
                if rem > 0 {
                    let take = n.min(rem);
                    guard.extend_from_slice(&scratch[..take]);
                }
                // Keep draining excess bytes until EOF without closing the pipe so the child
                // never receives SIGPIPE when producing output larger than the cap.
            }
        }
    }
}

pub(crate) async fn wait_child_bounded(
    child: &mut tokio::process::Child,
    timeout_secs: u64,
    max_stdout: u64,
    max_stderr: u64,
) -> Result<BoundedExecOutput, std::io::Error> {
    #[cfg(unix)]
    let pgid = child.id().map(|id| id as i32);

    let stdout_pipe = child.stdout.take();
    let stderr_pipe = child.stderr.take();
    let stdout_buf = Arc::new(std::sync::Mutex::new(Vec::new()));
    let stderr_buf = Arc::new(std::sync::Mutex::new(Vec::new()));
    let stdout_buf_task = Arc::clone(&stdout_buf);
    let stderr_buf_task = Arc::clone(&stderr_buf);
    let mut stdout_task = tokio::spawn(async move {
        if let Some(out) = stdout_pipe {
            drain_pipe_bounded(out, max_stdout as usize, stdout_buf_task).await;
        }
    });
    let mut stderr_task = tokio::spawn(async move {
        if let Some(err) = stderr_pipe {
            drain_pipe_bounded(err, max_stderr as usize, stderr_buf_task).await;
        }
    });

    match tokio::time::timeout(std::time::Duration::from_secs(timeout_secs), child.wait()).await {
        Ok(Ok(status)) => {
            // Bound post-exit pipe drain so detached background grandchildren inheriting
            // stdout/stderr cannot hang the handler indefinitely.
            let drain_timeout = std::time::Duration::from_secs(2);
            if tokio::time::timeout(drain_timeout, &mut stdout_task)
                .await
                .is_err()
            {
                stdout_task.abort();
            }
            if tokio::time::timeout(drain_timeout, &mut stderr_task)
                .await
                .is_err()
            {
                stderr_task.abort();
            }
            let out_bytes = std::mem::take(&mut *stdout_buf.lock().unwrap_or_else(|e| e.into_inner()));
            let err_bytes = std::mem::take(&mut *stderr_buf.lock().unwrap_or_else(|e| e.into_inner()));
            Ok(BoundedExecOutput::Finished {
                exit_code: status.code().unwrap_or(-1),
                stdout: String::from_utf8_lossy(&out_bytes).into_owned(),
                stderr: String::from_utf8_lossy(&err_bytes).into_owned(),
            })
        }
        Ok(Err(e)) => {
            stdout_task.abort();
            stderr_task.abort();
            Err(e)
        }
        Err(_) => {
            #[cfg(unix)]
            if let Some(pg) = pgid {
                // SAFETY: pg is a positive process group ID created by process_group(0).
                unsafe {
                    libc::killpg(pg, libc::SIGKILL);
                }
            }
            let _ = child.start_kill();
            let _ = tokio::time::timeout(std::time::Duration::from_secs(2), child.wait()).await;
            stdout_task.abort();
            stderr_task.abort();
            Ok(BoundedExecOutput::TimedOut)
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct DaemonScriptRecord {
    pub script_id: String,
    pub name: String,
    pub description: String,
    pub runtime: String,
    pub source: String,
    #[serde(default)]
    pub default_args: Option<Value>,
    #[serde(default)]
    pub default_cron: Option<String>,
    #[serde(default)]
    pub default_notify_policy: Option<String>,
    #[serde(default)]
    pub run_count: u64,
    #[serde(default)]
    pub last_run_at: Option<i64>,
    #[serde(default)]
    pub last_status: Option<String>,
    pub updated_at: i64,
}

async fn load_daemon_scripts(
    db: &DaemonDb,
) -> Result<std::collections::BTreeMap<String, DaemonScriptRecord>, (StatusCode, &'static str, String)> {
    let raw = db
        .get_meta(DAEMON_SCRIPTS_META_KEY.to_string())
        .await
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))?;
    match raw {
        Some(text) if !text.trim().is_empty() => serde_json::from_str(&text)
            .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", format!("corrupt scripts store: {e}"))),
        _ => Ok(std::collections::BTreeMap::new()),
    }
}

async fn save_daemon_scripts(
    db: &DaemonDb,
    scripts: &std::collections::BTreeMap<String, DaemonScriptRecord>,
) -> Result<(), (StatusCode, &'static str, String)> {
    let json_text = serde_json::to_string(scripts)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "serialize_error", e.to_string()))?;
    db.upsert_meta(DAEMON_SCRIPTS_META_KEY.to_string(), json_text)
        .await
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, "db_error", e.to_string()))
}

pub(crate) async fn run_saved_script_on_db(
    db: &DaemonDb,
    script_id: &str,
    args: &Value,
    timeout_secs: u64,
) -> Result<Value, (StatusCode, &'static str, String)> {
    let scripts = load_daemon_scripts(db).await?;
    let script = scripts.get(script_id).ok_or_else(|| {
        (
            StatusCode::NOT_FOUND,
            "script_not_found",
            format!("saved script '{script_id}' not found on daemon"),
        )
    })?;
    let cwd = default_workspace_root();
    let started = std::time::Instant::now();
    let mut cmd = match script.runtime.as_str() {
        "bash" => {
            let mut c = tokio::process::Command::new("bash");
            c.arg("-c").arg(&script.source);
            c
        }
        "python3" => {
            let mut c = tokio::process::Command::new("python3");
            c.arg("-c").arg(&script.source);
            c
        }
        "node" => {
            let mut c = tokio::process::Command::new("node");
            c.arg("-e").arg(&script.source);
            c
        }
        _ => {
            let mut c = tokio::process::Command::new("sh");
            c.arg("-c").arg(&script.source);
            c
        }
    };
    scrub_child_env(&mut cmd);
    cmd.current_dir(&cwd)
        .env("KIRA_SCRIPT_ID", &script.script_id)
        .env("KIRA_ARGS_JSON", args.to_string())
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::piped())
        .kill_on_drop(true);
    #[cfg(unix)]
    cmd.process_group(0);
    if let Some(obj) = args.as_object() {
        for (k, v) in obj {
            let sanitized_key: String = k
                .chars()
                .filter(|c| c.is_ascii_alphanumeric() || *c == '_')
                .collect::<String>()
                .to_ascii_uppercase();
            if !sanitized_key.is_empty() && sanitized_key.len() <= 48 {
                let val_str = match v {
                    Value::String(s) => s.clone(),
                    other => other.to_string(),
                };
                cmd.env(format!("KIRA_ARG_{sanitized_key}"), val_str);
            }
        }
    }

    let mut child = cmd.spawn().map_err(|e| {
        (
            StatusCode::INTERNAL_SERVER_ERROR,
            "script_spawn_failed",
            format!("failed to spawn {} script: {e}", script.runtime),
        )
    })?;
    if let Some(mut stdin) = child.stdin.take() {
        use tokio::io::AsyncWriteExt;
        let _ = stdin.write_all(args.to_string().as_bytes()).await;
    }

    match wait_child_bounded(&mut child, timeout_secs, 64 * 1024, 32 * 1024).await {
        Ok(BoundedExecOutput::Finished {
            exit_code,
            stdout,
            stderr,
        }) => {
            let run_now = now_unix_millis();
            {
                let _guard = daemon_scripts_lock().lock().await;
                if let Ok(mut all_scripts) = load_daemon_scripts(db).await {
                    if let Some(rec) = all_scripts.get_mut(&script.script_id) {
                        rec.run_count = rec.run_count.saturating_add(1);
                        rec.last_run_at = Some(run_now);
                        rec.last_status = Some(if exit_code == 0 {
                            "ok".to_string()
                        } else {
                            format!("exit_{exit_code}")
                        });
                        let _ = save_daemon_scripts(db, &all_scripts).await;
                    }
                }
            }
            Ok(json!({
                "scriptId": script.script_id,
                "runtime": script.runtime,
                "exitCode": exit_code,
                "timedOut": false,
                "durationMs": started.elapsed().as_millis() as u64,
                "stdout": stdout.chars().take(16_384).collect::<String>(),
                "stderr": stderr.chars().take(8_192).collect::<String>(),
            }))
        }
        Ok(BoundedExecOutput::TimedOut) => Ok(json!({
            "scriptId": script.script_id,
            "runtime": script.runtime,
            "exitCode": -1,
            "timedOut": true,
            "durationMs": started.elapsed().as_millis() as u64,
            "stdout": "",
            "stderr": format!("script timed out after {timeout_secs}s"),
        })),
        Err(e) => Err((
            StatusCode::INTERNAL_SERVER_ERROR,
            "script_exec_failed",
            format!("script wait failed: {e}"),
        )),
    }
}

fn default_workspace_root() -> std::path::PathBuf {
    if let Ok(raw) = std::env::var("KIRA_WORKSPACE_ROOT") {
        let trimmed = raw.trim();
        if !trimmed.is_empty() {
            let p = std::path::PathBuf::from(trimmed);
            if p.exists() {
                return p.canonicalize().unwrap_or(p);
            }
        }
    }
    if let Ok(cwd) = std::env::current_dir() {
        return cwd.canonicalize().unwrap_or(cwd);
    }
    std::env::var("HOME")
        .map(std::path::PathBuf::from)
        .unwrap_or_else(|_| std::path::PathBuf::from("."))
}

fn resolve_workspace_path(
    raw: &str,
) -> Result<std::path::PathBuf, (StatusCode, &'static str, String)> {
    let root = default_workspace_root();
    let trimmed = raw.trim();
    let candidate = if trimmed.is_empty() || trimmed == "." {
        root.clone()
    } else if let Some(stripped) = trimmed.strip_prefix("~/") {
        let home = std::env::var("HOME")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|_| root.clone());
        home.join(stripped)
    } else {
        let p = std::path::PathBuf::from(trimmed);
        if p.is_absolute() {
            p
        } else {
            root.join(p)
        }
    };
    let canonical = candidate.canonicalize().map_err(|e| {
        (
            StatusCode::BAD_REQUEST,
            "invalid_path",
            format!("path '{}' does not exist: {e}", candidate.display()),
        )
    })?;
    let home_canonical = std::env::var("HOME")
        .ok()
        .map(std::path::PathBuf::from)
        .and_then(|p| p.canonicalize().ok());
    let in_root = canonical.starts_with(&root);
    let in_home = home_canonical
        .as_ref()
        .map(|h| canonical.starts_with(h))
        .unwrap_or(false);
    let in_tmp = canonical.starts_with("/tmp");
    if !in_root && !in_home && !in_tmp {
        return Err((
            StatusCode::FORBIDDEN,
            "path_outside_workspace",
            format!(
                "path '{}' is outside workspace root '{}'",
                canonical.display(),
                root.display()
            ),
        ));
    }
    Ok(canonical)
}

fn is_sensitive_daemon_file(path: &std::path::Path, data_dir: &std::path::Path) -> bool {
    let canonical_data_dir = data_dir
        .canonicalize()
        .unwrap_or_else(|_| data_dir.to_path_buf());
    if path.starts_with(&canonical_data_dir) {
        return true;
    }
    let lower = path.to_string_lossy().to_ascii_lowercase();
    let file_name = path
        .file_name()
        .and_then(|n| n.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();
    lower.contains("/.ssh/")
        || lower.ends_with("/.ssh")
        || lower.contains("/.gnupg/")
        || lower.ends_with("/.gnupg")
        || lower.contains("/.aws/credentials")
        || lower.contains("/.kube/config")
        || lower.contains("/browser_runtime")
        || lower.contains("/browser_profiles")
        || lower.contains("/debug-logs")
        || lower.ends_with(".pem")
        || lower.ends_with(".key")
        || lower.ends_with("daemon.sqlite")
        || lower.ends_with("daemon.sqlite-wal")
        || lower.ends_with("daemon.sqlite-shm")
        || lower.ends_with("kira-daemon.sqlite-shm")
        || lower.contains("vault.key")
        || file_name == "vault.json"
        || file_name == "vault_local.key"
        || file_name == "host_identity.key"
        || file_name == ".env"
        || file_name.starts_with(".env.")
        || file_name == ".netrc"
        || file_name == ".git-credentials"
}

fn validate_sync_segment(
    raw: &str,
    field: &str,
) -> Result<String, (StatusCode, &'static str, String)> {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || trimmed == "."
        || trimmed.len() > 160
        || trimmed.contains("..")
        || trimmed.contains('/')
        || trimmed.contains('\\')
        || trimmed.chars().any(|c| c.is_control())
    {
        return Err((
            StatusCode::BAD_REQUEST,
            "invalid_sync_segment",
            format!("invalid {field}"),
        ));
    }
    Ok(trimmed.to_string())
}

fn constant_time_token_eq(a: &str, b: &str) -> bool {
    use sha2::{Digest, Sha256};
    let ha = Sha256::digest(a.as_bytes());
    let hb = Sha256::digest(b.as_bytes());
    let mut diff: u8 = 0;
    for (x, y) in ha.iter().zip(hb.iter()) {
        diff |= x ^ y;
    }
    diff |= u8::from(a.len() != b.len());
    diff == 0
}

fn extract_bearer_token(headers: &HeaderMap) -> Option<&str> {
    let raw = header_str(headers, "authorization")?;
    let (scheme, token) = raw.split_once(' ')?;
    if !scheme.eq_ignore_ascii_case("bearer") {
        return None;
    }
    let clean = token.trim();
    if clean.is_empty() {
        None
    } else {
        Some(clean)
    }
}

async fn handle_debug_logs(State(state): State<Arc<AppState>>, req: Request<Body>) -> Response {
    let (parts, body) = req.into_parts();
    let bytes = match to_bytes(body, MAX_DEBUG_LOGS_BODY_BYTES).await {
        Ok(b) => b,
        Err(e) => return api_error(StatusCode::PAYLOAD_TOO_LARGE, &e.to_string()),
    };

    // Dual fail-closed auth: constant-time Bearer token OR paired-device Ed25519 signature.
    let bearer_ok = match (
        extract_bearer_token(&parts.headers),
        state
            .config
            .debug_logs_token
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty()),
    ) {
        (Some(provided), Some(expected)) => constant_time_token_eq(provided, expected),
        _ => false,
    };

    let authed_device = if bearer_ok {
        None
    } else {
        match authenticate_http(&state, &parts.method, &parts.uri, &parts.headers, &bytes).await {
            Ok(device) => Some(device),
            Err(_) => return api_error(StatusCode::UNAUTHORIZED, "unauthorized"),
        }
    };

    let raw_device_id = header_str(&parts.headers, "x-kira-device-id")
        .or_else(|| authed_device.as_ref().map(|d| d.device_id.as_str()));
    let device_id = match raw_device_id {
        Some(raw) => match validate_sync_segment(raw, "X-Kira-Device-Id") {
            Ok(seg) => seg,
            Err((status, _, msg)) => return api_error(status, &msg),
        },
        None => "unknown".to_string(),
    };

    let text = match std::str::from_utf8(&bytes) {
        Ok(s) => s,
        Err(_) => return api_error(StatusCode::BAD_REQUEST, "request body must be valid UTF-8"),
    };

    let mut validated_buf = String::new();
    let mut accepted: usize = 0;
    for raw_line in text.split('\n') {
        let line = raw_line.trim_end_matches('\r').trim();
        if line.is_empty() {
            continue;
        }
        if line.len() > MAX_DEBUG_LOG_LINE_BYTES {
            return api_error(
                StatusCode::BAD_REQUEST,
                "debug log line exceeds 8 KiB limit",
            );
        }
        if serde_json::from_str::<Value>(line).is_err() {
            return api_error(StatusCode::BAD_REQUEST, "debug log line is not valid JSON");
        }
        validated_buf.push_str(line);
        validated_buf.push('\n');
        accepted += 1;
    }

    if accepted > 0 {
        let log_dir = state.config.data_dir.join("debug-logs");
        let lock = state.debug_logs_lock.clone();
        let payload = validated_buf.into_bytes();
        let dev = device_id.clone();
        let write_res = tokio::task::spawn_blocking(move || {
            append_rotating_debug_log(&log_dir, &dev, &payload, &lock)
        })
        .await;
        match write_res {
            Ok(Ok(())) => {}
            Ok(Err(e)) => {
                return api_error(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    &format!("failed to write debug logs: {e}"),
                );
            }
            Err(e) => {
                return api_error(
                    StatusCode::INTERNAL_SERVER_ERROR,
                    &format!("debug logs worker failed: {e}"),
                );
            }
        }
    }

    (StatusCode::ACCEPTED, Json(json!({ "accepted": accepted }))).into_response()
}

fn append_rotating_debug_log(
    log_dir: &std::path::Path,
    device_id: &str,
    payload: &[u8],
    lock: &std::sync::Mutex<()>,
) -> std::io::Result<()> {
    use std::io::Write;
    let _guard = lock.lock().unwrap_or_else(|e| e.into_inner());
    std::fs::create_dir_all(log_dir)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(log_dir, std::fs::Permissions::from_mode(0o700));
    }
    let active_path = log_dir.join(format!("{device_id}.jsonl"));
    let backup_path = log_dir.join(format!("{device_id}.jsonl.1"));

    let current_size = std::fs::metadata(&active_path).map(|m| m.len()).unwrap_or(0);
    if current_size > 0 && current_size.saturating_add(payload.len() as u64) > MAX_DEBUG_LOG_FILE_BYTES
    {
        let _ = std::fs::rename(&active_path, &backup_path);
    }

    let mut open_opts = std::fs::OpenOptions::new();
    open_opts.create(true).append(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        open_opts.mode(0o600);
    }
    let mut file = open_opts.open(&active_path)?;
    file.write_all(payload)?;
    file.flush()?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&active_path, std::fs::Permissions::from_mode(0o600))?;
    }
    Ok(())
}

async fn handle_approval_decision(
    State(state): State<Arc<AppState>>,
    Path(effect_id): Path<String>,
    req: Request<Body>,
) -> Response {
    let (parts, body) = req.into_parts();
    let bytes = match to_bytes(body, MAX_REQUEST_BODY_BYTES).await {
        Ok(b) => b,
        Err(e) => return api_error(StatusCode::PAYLOAD_TOO_LARGE, &e.to_string()),
    };
    let device = match authenticate_http(&state, &parts.method, &parts.uri, &parts.headers, &bytes)
        .await
    {
        Ok(d) => d,
        Err(resp) => return resp,
    };

    let decision_req: ApprovalDecisionRequest = match serde_json::from_slice(&bytes) {
        Ok(r) => r,
        Err(e) => return api_error(StatusCode::BAD_REQUEST, &format!("invalid JSON: {e}")),
    };

    let approved = match decision_req.decision.as_str() {
        "approve" | "approved" => true,
        "deny" | "denied" => false,
        _ => return api_error(StatusCode::BAD_REQUEST, "decision must be 'approve' or 'deny'"),
    };

    if (now_unix_secs() - decision_req.timestamp_secs).abs() > crate::crypto::REQUEST_CLOCK_SKEW_SECS {
        return api_error(
            StatusCode::UNAUTHORIZED,
            "approval decision timestamp outside allowed clock skew window",
        );
    }

    // Verify dedicated Ed25519 approval signature bound to (node_id, effect_id, decision, timestamp).
    let sig_msg = approval_decision_message(
        &state.identity.node_id,
        &effect_id,
        &decision_req.decision,
        decision_req.timestamp_secs,
    );
    if let Err(err) = verify_ed25519_hex(
        &device.pubkey_hex,
        &sig_msg,
        &decision_req.decision_signature_hex,
    ) {
        return api_error(
            StatusCode::UNAUTHORIZED,
            &format!("invalid approval decision signature: {err}"),
        );
    }

    let decided = match state
        .db
        .decide_effect(
            effect_id.clone(),
            approved,
            device.device_id.clone(),
            decision_req.decision_signature_hex.clone(),
        )
        .await
    {
        Ok(e) => e,
        Err(e) => return api_error(StatusCode::CONFLICT, &e.to_string()),
    };

    if !approved {
        let _ = state
            .db
            .append_event(
                "effect.denied",
                Some(effect_id.clone()),
                None,
                json!({ "effectId": effect_id, "by": device.device_id }).to_string(),
            )
            .await;
        return Json(json!({ "effect": decided })).into_response();
    }

    // TX5 durability barrier: commit `approved -> dispatching` under PRAGMA synchronous=FULL
    // BEFORE invoking the external MCP tool or webhook.
    let dispatching = match state.db.begin_effect_dispatch_tx5(effect_id.clone()).await {
        Ok(e) => e,
        Err(e) => return api_error(StatusCode::CONFLICT, &e.to_string()),
    };

    let (final_status, result_json, last_error) = execute_approved_effect(&state, &dispatching).await;
    let settled = match state
        .db
        .complete_effect(
            effect_id.clone(),
            final_status.to_string(),
            result_json,
            last_error,
        )
        .await
    {
        Ok(e) => e,
        Err(e) => return api_error(StatusCode::INTERNAL_SERVER_ERROR, &e.to_string()),
    };

    let ev_seq = state
        .db
        .append_event(
            format!("effect.{}", settled.status),
            Some(effect_id.clone()),
            None,
            json!({
                "effectId": settled.effect_id,
                "status": settled.status,
                "error": settled.last_error,
            })
            .to_string(),
        )
        .await
        .map(|row| row.seq.max(0) as u64)
        .unwrap_or(0);
    if matches!(
        settled.status.as_str(),
        "succeeded" | "completed" | "failed" | "outcome_unknown"
    ) {
        let is_failed = matches!(settled.status.as_str(), "failed" | "outcome_unknown");
        let _ = state
            .scheduler
            .dispatch_event_push(crate::scheduler::DaemonPushEvent {
                seq: ev_seq,
                kind: if is_failed { "effect_failed" } else { "effect_completed" }.to_string(),
                title: if is_failed {
                    format!("Action failed: {}", settled.target)
                } else {
                    format!("Action completed: {}", settled.target)
                },
                body: settled
                    .last_error
                    .clone()
                    .filter(|s| !s.trim().is_empty())
                    .unwrap_or_else(|| format!("Approved action {} finished.", settled.target)),
                category: "KIRA_GENERAL".to_string(),
                thread_id: settled.occurrence_id.clone(),
                space_id: None,
                chat_id: None,
                effect_id: Some(settled.effect_id.clone()),
                deep_link: "kira://inbox".to_string(),
                force_immediate: false,
            })
            .await;
    }

    Json(json!({ "effect": settled })).into_response()
}

async fn execute_approved_effect(
    state: &AppState,
    effect: &crate::db::DaemonEffectRow,
) -> (&'static str, Option<String>, Option<String>) {
    let payload: Value = serde_json::from_str(&effect.payload_json).unwrap_or(Value::Null);
    if effect.kind == "mcp.call" || effect.kind == "mcp_write" {
        let Some(server_id) = payload.get("server_id").and_then(|v| v.as_str()) else {
            return ("failed", None, Some("missing server_id".into()));
        };
        let Some(tool_name) = payload.get("tool_name").and_then(|v| v.as_str()) else {
            return ("failed", None, Some("missing tool_name".into()));
        };
        let arguments = payload
            .get("arguments")
            .cloned()
            .unwrap_or_else(|| json!({}));
        match state
            .mcp
            .call_tool(
                server_id,
                tool_name,
                arguments,
                effect.expected_tool_digest.as_deref(),
            )
            .await
        {
            Ok(resp) if !resp.is_error => (
                "succeeded",
                Some(json!({ "text": resp.text, "structured": resp.structured }).to_string()),
                None,
            ),
            Ok(resp) => ("failed", None, Some(resp.text)),
            Err(McpSupervisorError::OutcomeUnknown(msg)) => ("outcome_unknown", None, Some(msg)),
            Err(McpSupervisorError::Timeout(d)) => {
                ("outcome_unknown", None, Some(format!("timeout after {d:?}")))
            }
            Err(err) => ("failed", None, Some(err.to_string())),
        }
    } else {
        (
            "succeeded",
            Some(json!({ "acknowledged": true, "kind": effect.kind }).to_string()),
            None,
        )
    }
}

async fn handle_list_vault_grants(
    State(state): State<Arc<AppState>>,
    req: Request<Body>,
) -> Response {
    if let Err(resp) = authenticate_http(&state, req.method(), req.uri(), req.headers(), b"").await {
        return resp;
    }
    match state.db.list_vault_grant_summaries().await {
        Ok(grants) => Json(json!({ "grants": grants })).into_response(),
        Err(e) => api_error(StatusCode::INTERNAL_SERVER_ERROR, &e.to_string()),
    }
}

async fn handle_create_vault_grant(
    State(state): State<Arc<AppState>>,
    req: Request<Body>,
) -> Response {
    let (parts, body) = req.into_parts();
    let bytes = match to_bytes(body, MAX_REQUEST_BODY_BYTES).await {
        Ok(b) => b,
        Err(e) => return api_error(StatusCode::PAYLOAD_TOO_LARGE, &e.to_string()),
    };
    if let Err(resp) =
        authenticate_http(&state, &parts.method, &parts.uri, &parts.headers, &bytes).await
    {
        return resp;
    }
    let grant_req: VaultGrantCreateRequest = match serde_json::from_slice(&bytes) {
        Ok(r) => r,
        Err(e) => return api_error(StatusCode::BAD_REQUEST, &format!("invalid JSON: {e}")),
    };
    let grant_id = grant_req
        .grant_id
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("grant_{}", random_hex(8)));

    let sealed = match state.vault.seal_grant(
        &grant_id,
        &grant_req.scope,
        grant_req.secret_value.as_bytes(),
    ) {
        Ok(s) => s,
        Err(CryptoError::PresenceKeyForbidden) => {
            return api_error(
                StatusCode::FORBIDDEN,
                "K_presence custody is strictly forbidden on kira-daemon",
            );
        }
        Err(CryptoError::VaultLocked) => {
            return api_error(StatusCode::LOCKED, "daemon vault is locked");
        }
        Err(e) => return api_error(StatusCode::INTERNAL_SERVER_ERROR, &e.to_string()),
    };

    let row = VaultGrantRow {
        grant_id: grant_id.clone(),
        scope: grant_req.scope,
        label: grant_req.label,
        provider_or_server: grant_req.provider_or_server,
        nonce_hex: sealed.nonce_hex,
        ciphertext_b64: sealed.ciphertext_b64,
        expires_at: grant_req.expires_at,
        created_at: now_unix_millis(),
        revoked: false,
    };

    if let Err(e) = state.db.upsert_vault_grant(row).await {
        return api_error(StatusCode::INTERNAL_SERVER_ERROR, &e.to_string());
    }

    (StatusCode::CREATED, Json(json!({ "grantId": grant_id }))).into_response()
}

async fn handle_revoke_vault_grant(
    State(state): State<Arc<AppState>>,
    Path(grant_id): Path<String>,
    req: Request<Body>,
) -> Response {
    if let Err(resp) = authenticate_http(&state, req.method(), req.uri(), req.headers(), b"").await {
        return resp;
    }
    match state.db.revoke_vault_grant(grant_id).await {
        Ok(revoked) => Json(json!({ "revoked": revoked })).into_response(),
        Err(e) => api_error(StatusCode::INTERNAL_SERVER_ERROR, &e.to_string()),
    }
}

async fn handle_ota_update(State(state): State<Arc<AppState>>, req: Request<Body>) -> Response {
    let (parts, body) = req.into_parts();
    let bytes = match to_bytes(body, MAX_REQUEST_BODY_BYTES).await {
        Ok(b) => b,
        Err(e) => return api_error(StatusCode::PAYLOAD_TOO_LARGE, &e.to_string()),
    };
    if let Err(resp) =
        authenticate_http(&state, &parts.method, &parts.uri, &parts.headers, &bytes).await
    {
        return resp;
    }
    let ota_req: OtaHttpRequest = match serde_json::from_slice(&bytes) {
        Ok(r) => r,
        Err(e) => return api_error(StatusCode::BAD_REQUEST, &format!("invalid OTA JSON: {e}")),
    };
    let Some(release_pk) = state.config.release_pubkey_hex.as_deref() else {
        return api_error(
            StatusCode::PRECONDITION_FAILED,
            "OTA release_pubkey_hex is not configured",
        );
    };
    let current_bin = match std::env::current_exe() {
        Ok(p) => p,
        Err(e) => return api_error(StatusCode::INTERNAL_SERVER_ERROR, &e.to_string()),
    };
    let internal_req = OtaUpdateRequest {
        target_version: ota_req.target_version,
        artifact_url: ota_req.artifact_url,
        expected_sha256: ota_req.expected_sha256,
        release_signature_hex: ota_req.release_signature_hex,
        sha256sums_url: ota_req.sha256sums_url,
        sha256sums_text: ota_req.sha256sums_text,
    };
    match execute_ota_update(release_pk, &current_bin, &internal_req).await {
        Ok(report) => {
            let _ = state
                .db
                .append_event(
                    "ota.swapped",
                    None,
                    None,
                    json!({
                        "targetVersion": report.target_version,
                        "sha256": report.sha256,
                    })
                    .to_string(),
                )
                .await;
            Json(json!({
                "status": "swapped",
                "targetVersion": report.target_version,
                "sha256": report.sha256,
            }))
            .into_response()
        }
        Err(err) => api_error(StatusCode::BAD_REQUEST, &err.to_string()),
    }
}

async fn handle_ws_upgrade(
    State(state): State<Arc<AppState>>,
    ws: WebSocketUpgrade,
) -> Response {
    ws.on_upgrade(move |socket| handle_ws_connection(state, socket))
}

async fn is_device_revoked(state: &AppState, device_id: &str) -> bool {
    state
        .db
        .get_paired_device(device_id.to_string())
        .await
        .ok()
        .flatten()
        .map(|d| d.revoked)
        .unwrap_or(true)
}

async fn handle_ws_connection(state: Arc<AppState>, socket: WebSocket) {
    let session_id = format!("ws_{}", random_hex(8));
    let challenge_nonce = random_hex(32);
    let (mut sender, mut receiver) = socket.split();

    // Send Ed25519 WebSocket auth challenge first.
    let challenge = json!({
        "type": "auth.challenge",
        "nonce": challenge_nonce,
        "nodeId": state.identity.node_id,
        "ts": now_unix_secs(),
    });
    if sender
        .send(WsMessage::Text(challenge.to_string().into()))
        .await
        .is_err()
    {
        return;
    }

    // Require valid Ed25519 challenge response within 15 seconds.
    let authed_device = match tokio::time::timeout(
        std::time::Duration::from_secs(15),
        wait_for_ws_auth(&state, &challenge_nonce, &mut receiver),
    )
    .await
    {
        Ok(Ok(device)) => {
            let _ = sender
                .send(WsMessage::Text(
                    json!({ "type": "auth.ok", "sessionId": session_id, "deviceId": device.device_id })
                        .to_string()
                        .into(),
                ))
                .await;
            device
        }
        Ok(Err(reason)) => {
            let _ = sender
                .send(WsMessage::Text(
                    json!({ "type": "auth.error", "error": reason })
                        .to_string()
                        .into(),
                ))
                .await;
            return;
        }
        Err(_) => {
            let _ = sender
                .send(WsMessage::Text(
                    json!({ "type": "auth.error", "error": "auth challenge timeout" })
                        .to_string()
                        .into(),
                ))
                .await;
            return;
        }
    };

    let _ = state
        .db
        .touch_paired_device(authed_device.device_id.clone(), now_unix_millis())
        .await;

    let mut event_rx = state.db.subscribe_events();
    let mut subscribed = false;

    loop {
        tokio::select! {
            maybe_msg = receiver.next() => {
                let Some(Ok(msg)) = maybe_msg else { break; };
                match msg {
                    WsMessage::Text(text) => {
                        let Ok(val) = serde_json::from_str::<Value>(&text) else { continue; };
                        let msg_type = val.get("type").and_then(|v| v.as_str()).unwrap_or("");
                        match msg_type {
                            "ping" => {
                                let _ = sender.send(WsMessage::Text(json!({ "type": "pong", "ts": now_unix_millis() }).to_string().into())).await;
                            }
                            "events.subscribe" => {
                                if is_device_revoked(&state, &authed_device.device_id).await {
                                    let _ = sender
                                        .send(WsMessage::Text(
                                            json!({
                                                "type": "auth.error",
                                                "code": "device_revoked",
                                                "error": "paired device has been revoked"
                                            })
                                            .to_string()
                                            .into(),
                                        ))
                                        .await;
                                    let _ = sender.send(WsMessage::Close(None)).await;
                                    break;
                                }
                                subscribed = true;
                                if let Some(after) = val.get("after").and_then(|v| v.as_i64()) {
                                    if let Ok(backlog) = state.db.poll_events(after, 200).await {
                                        for ev in backlog {
                                            let frame = json!({ "type": "event", "event": EventWireDto::from(ev) });
                                            if sender.send(WsMessage::Text(frame.to_string().into())).await.is_err() {
                                                return;
                                            }
                                        }
                                    }
                                }
                            }
                            "rpc" => {
                                let req_id = val.get("id").cloned();
                                if is_device_revoked(&state, &authed_device.device_id).await {
                                    let _ = sender
                                        .send(WsMessage::Text(
                                            json!({
                                                "type": "rpc.error",
                                                "id": req_id,
                                                "code": "device_revoked",
                                                "message": "paired device has been revoked"
                                            })
                                            .to_string()
                                            .into(),
                                        ))
                                        .await;
                                    let _ = sender.send(WsMessage::Close(None)).await;
                                    break;
                                }
                                let method = val.get("method").and_then(|v| v.as_str()).unwrap_or("");
                                let params = val.get("params").cloned().unwrap_or_else(|| json!({}));
                                let reply = match dispatch_rpc(&state, method, params).await {
                                    Ok(result) => json!({ "type": "rpc.result", "id": req_id, "result": result }),
                                    Err((_, code, message)) => json!({ "type": "rpc.error", "id": req_id, "code": code, "message": message }),
                                };
                                if sender.send(WsMessage::Text(reply.to_string().into())).await.is_err() {
                                    break;
                                }
                            }
                            _ => {}
                        }
                    }
                    WsMessage::Binary(bin) => {
                        if is_device_revoked(&state, &authed_device.device_id).await {
                            let _ = sender
                                .send(WsMessage::Text(
                                    json!({
                                        "type": "auth.error",
                                        "code": "device_revoked",
                                        "error": "paired device has been revoked"
                                    })
                                    .to_string()
                                    .into(),
                                ))
                                .await;
                            let _ = sender.send(WsMessage::Close(None)).await;
                            break;
                        }
                        // Forward binary frames cleanly to the Track D (`kira-cdp`) browser hook seam!
                        match state.browser_handler.handle_ws_binary(&session_id, bin.to_vec()).await {
                            Ok(Some(reply_bytes)) => {
                                if sender.send(WsMessage::Binary(reply_bytes.into())).await.is_err() {
                                    break;
                                }
                            }
                            Ok(None) => {}
                            Err(err) => {
                                let _ = sender.send(WsMessage::Text(json!({
                                    "type": "browser.error",
                                    "error": err.to_string()
                                }).to_string().into())).await;
                            }
                        }
                    }
                    WsMessage::Close(_) => break,
                    _ => {}
                }
            }
            ev = event_rx.recv(), if subscribed => {
                if is_device_revoked(&state, &authed_device.device_id).await {
                    let _ = sender
                        .send(WsMessage::Text(
                            json!({
                                "type": "auth.error",
                                "code": "device_revoked",
                                "error": "paired device has been revoked"
                            })
                            .to_string()
                            .into(),
                        ))
                        .await;
                    let _ = sender.send(WsMessage::Close(None)).await;
                    break;
                }
                match ev {
                    Ok(record) => {
                        let frame = json!({ "type": "event", "event": EventWireDto::from(record) });
                        if sender.send(WsMessage::Text(frame.to_string().into())).await.is_err() {
                            break;
                        }
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Lagged(skipped)) => {
                        let lag_frame = json!({ "type": "events.lagged", "skipped": skipped });
                        if sender.send(WsMessage::Text(lag_frame.to_string().into())).await.is_err() {
                            break;
                        }
                    }
                    Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                }
            }
        }
    }
}

async fn wait_for_ws_auth(
    state: &AppState,
    challenge_nonce: &str,
    receiver: &mut futures_util::stream::SplitStream<WebSocket>,
) -> Result<PairedDevice, String> {
    while let Some(msg) = receiver.next().await {
        let msg = msg.map_err(|e| e.to_string())?;
        if let WsMessage::Text(text) = msg {
            let val: Value = serde_json::from_str(&text).map_err(|e| e.to_string())?;
            if val.get("type").and_then(|v| v.as_str()) != Some("auth.response") {
                continue;
            }
            let device_id = val
                .get("deviceId")
                .or_else(|| val.get("device_id"))
                .and_then(|v| v.as_str())
                .ok_or_else(|| "missing deviceId".to_string())?;
            let sig_hex = val
                .get("signature")
                .or_else(|| val.get("signatureHex"))
                .and_then(|v| v.as_str())
                .ok_or_else(|| "missing signature".to_string())?;
            let device = state
                .db
                .get_paired_device(device_id.to_string())
                .await
                .map_err(|e| e.to_string())?
                .ok_or_else(|| "unknown paired device".to_string())?;
            if device.revoked {
                return Err("device revoked".to_string());
            }
            let challenge_msg =
                ws_challenge_message(&state.identity.node_id, challenge_nonce, device_id);
            verify_ed25519_hex(&device.pubkey_hex, &challenge_msg, sig_hex)
                .map_err(|e| e.to_string())?;
            return Ok(device);
        }
    }
    Err("connection closed before auth".to_string())
}

fn required_str<'a>(
    params: &'a Value,
    snake: &str,
    camel: &str,
) -> Result<&'a str, (StatusCode, &'static str, String)> {
    params
        .get(snake)
        .or_else(|| params.get(camel))
        .and_then(|v| v.as_str())
        .filter(|s| !s.trim().is_empty())
        .ok_or_else(|| {
            (
                StatusCode::BAD_REQUEST,
                "invalid_request",
                format!("missing required field '{snake}'"),
            )
        })
}

fn map_mcp_err(err: McpSupervisorError) -> (StatusCode, &'static str, String) {
    match err {
        McpSupervisorError::ServerNotFound(m) => (StatusCode::NOT_FOUND, "server_not_found", m),
        McpSupervisorError::CircuitOpen(m) => (StatusCode::SERVICE_UNAVAILABLE, "circuit_open", m),
        McpSupervisorError::InvalidConfig(m) => (StatusCode::BAD_REQUEST, "invalid_config", m),
        McpSupervisorError::DigestMismatch { .. } => {
            (StatusCode::PRECONDITION_FAILED, "digest_mismatch", err.to_string())
        }
        McpSupervisorError::OutcomeUnknown(m) => {
            (StatusCode::BAD_GATEWAY, "outcome_unknown", m)
        }
        McpSupervisorError::Timeout(_) => {
            (StatusCode::GATEWAY_TIMEOUT, "outcome_unknown", err.to_string())
        }
        McpSupervisorError::LineLimitExceeded => {
            (StatusCode::BAD_GATEWAY, "line_limit_exceeded", err.to_string())
        }
        McpSupervisorError::Vault(m) => (StatusCode::LOCKED, "vault_error", m),
        McpSupervisorError::Protocol(m) => (StatusCode::BAD_GATEWAY, "mcp_protocol", m),
        McpSupervisorError::Io(m) => (StatusCode::BAD_GATEWAY, "mcp_io", m),
    }
}

fn api_error(status: StatusCode, message: &str) -> Response {
    (status, Json(json!({ "error": message }))).into_response()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::PAIRING_NONCE_TTL_SECS;
    use ed25519_dalek::{Signer, SigningKey};
    use tower::ServiceExt;

    fn test_state() -> Arc<AppState> {
        let dir = tempfile::tempdir().unwrap();
        let cfg = DaemonConfig {
            bind_addr: "127.0.0.1:0".parse().unwrap(),
            data_dir: dir.keep(),
            label: "test-host".into(),
            enable_mdns: false,
            extra_sans: vec![],
            public_host: None,
            behind_proxy: false,
            relay_url: None,
            debug_logs_token: None,
            ollama_base_url: "http://127.0.0.1:11434".into(),
            browser_proxy: None,
            release_pubkey_hex: None,
            db_encryption_key_hex: None,
        };
        let id = HostIdentity::from_seed([5u8; 32]);
        let tls = TlsMaterial::generate(&id.node_id, &["localhost".into(), "127.0.0.1".into()]).unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked(id.node_id.clone(), [3u8; 32]));
        let db = DaemonDb::open_in_memory().unwrap();
        AppState::new(cfg, id, tls, vault, db, None)
    }

    #[tokio::test]
    async fn pairing_claim_replay_rejected_and_signed_rpc_authorized() {
        let state = test_state();
        let app = build_router(state.clone());

        // 1. GET /v1/host works unauthenticated and exposes SPKI fingerprint.
        let host_resp = app
            .clone()
            .oneshot(Request::builder().uri("/v1/host").body(Body::empty()).unwrap())
            .await
            .unwrap();
        assert_eq!(host_resp.status(), StatusCode::OK);
        let host_bytes = to_bytes(host_resp.into_body(), 1024 * 1024).await.unwrap();
        let host_info: HostInfoDto = serde_json::from_slice(&host_bytes).unwrap();
        assert_eq!(host_info.node_id, state.identity.node_id);

        // 2. Mint 5-min single-use pairing nonce and claim with Ed25519 proof.
        let minted = state
            .pairing_nonces
            .mint(now_unix_secs(), PAIRING_NONCE_TTL_SECS);
        let dev_key = SigningKey::from_bytes(&[8u8; 32]);
        let dev_pk_hex = hex::encode(dev_key.verifying_key().to_bytes());
        let proof_msg = pairing_proof_message(&state.identity.node_id, &minted.nonce, "ios-phone-1");
        let proof_sig = hex::encode(dev_key.sign(&proof_msg).to_bytes());

        let claim_body = json!({
            "pairingNonce": minted.nonce,
            "deviceId": "ios-phone-1",
            "deviceLabel": "iPhone",
            "devicePubkeyHex": dev_pk_hex,
            "proofSignatureHex": proof_sig,
        })
        .to_string();

        let claim_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/pairing/claim")
                    .header("content-type", "application/json")
                    .body(Body::from(claim_body.clone()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(claim_resp.status(), StatusCode::OK);

        // Replay of the exact same pairing nonce MUST be rejected!
        let replay_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/pairing/claim")
                    .header("content-type", "application/json")
                    .body(Body::from(claim_body))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(replay_resp.status(), StatusCode::UNAUTHORIZED);

        // 3. Authenticated signed POST /v1/rpc succeeds; replaying same request nonce fails with 409.
        let rpc_body = json!({ "method": "host.info", "params": {} }).to_string();
        let ts = now_unix_secs();
        let req_nonce = "req-nonce-abcdef01";
        let sign_in = canonical_http_signing_input("POST", "/v1/rpc", ts, req_nonce, rpc_body.as_bytes());
        let sig = hex::encode(dev_key.sign(&sign_in).to_bytes());

        let make_rpc_req = || {
            Request::builder()
                .method("POST")
                .uri("/v1/rpc")
                .header("content-type", "application/json")
                .header("x-kira-device-id", "ios-phone-1")
                .header("x-kira-timestamp", ts.to_string())
                .header("x-kira-nonce", req_nonce)
                .header("x-kira-signature", sig.clone())
                .body(Body::from(rpc_body.clone()))
                .unwrap()
        };

        let rpc_ok = app.clone().oneshot(make_rpc_req()).await.unwrap();
        assert_eq!(rpc_ok.status(), StatusCode::OK);

        let rpc_replay = app.clone().oneshot(make_rpc_req()).await.unwrap();
        assert_eq!(rpc_replay.status(), StatusCode::CONFLICT);

        // 4. Vault grant rejects K_presence (403) and accepts scoped BYOK grant (201).
        let presence_body = json!({
            "scope": "K_presence",
            "label": "Forbidden",
            "providerOrServer": "device",
            "secretValue": "never-allowed"
        })
        .to_string();
        let ts2 = now_unix_secs();
        let n2 = "req-nonce-vault-0001";
        let sig2 = hex::encode(
            dev_key
                .sign(&canonical_http_signing_input(
                    "POST",
                    "/v1/vault/grants",
                    ts2,
                    n2,
                    presence_body.as_bytes(),
                ))
                .to_bytes(),
        );
        let presence_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/vault/grants")
                    .header("content-type", "application/json")
                    .header("x-kira-device-id", "ios-phone-1")
                    .header("x-kira-timestamp", ts2.to_string())
                    .header("x-kira-nonce", n2)
                    .header("x-kira-signature", sig2)
                    .body(Body::from(presence_body))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(presence_resp.status(), StatusCode::FORBIDDEN);
    }

    struct MockBrowserHook;

    #[async_trait::async_trait]
    impl DaemonBrowserHandler for MockBrowserHook {
        fn capabilities(&self) -> Vec<String> {
            vec!["browser.cdp".into()]
        }
        async fn handle_rpc(
            &self,
            method: &str,
            params: Value,
        ) -> Result<Value, BrowserHookError> {
            Ok(json!({ "handledBy": "track-d", "method": method, "params": params }))
        }
        async fn handle_ws_binary(
            &self,
            _session_id: &str,
            frame: Vec<u8>,
        ) -> Result<Option<Vec<u8>>, BrowserHookError> {
            Ok(Some(frame))
        }
    }

    #[tokio::test]
    async fn browser_hook_seam_routes_browser_rpc_and_advertises_capability() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = DaemonConfig {
            bind_addr: "127.0.0.1:0".parse().unwrap(),
            data_dir: dir.keep(),
            label: "browser-host".into(),
            enable_mdns: false,
            extra_sans: vec![],
            public_host: None,
            behind_proxy: false,
            relay_url: None,
            debug_logs_token: None,
            ollama_base_url: "http://127.0.0.1:11434".into(),
            browser_proxy: None,
            release_pubkey_hex: None,
            db_encryption_key_hex: None,
        };
        let id = HostIdentity::from_seed([12u8; 32]);
        let tls = TlsMaterial::generate(&id.node_id, &["localhost".into()]).unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked(id.node_id.clone(), [13u8; 32]));
        let db = DaemonDb::open_in_memory().unwrap();
        let state = AppState::new(cfg, id, tls, vault, db, Some(Arc::new(MockBrowserHook)));

        assert!(state.host_info().capabilities.contains(&"browser.cdp".to_string()));
        let res = dispatch_rpc(&state, "browser.open", json!({ "url": "https://example.com" }))
            .await
            .expect("browser hook");
        assert_eq!(res["handledBy"], json!("track-d"));
        assert_eq!(res["method"], json!("browser.open"));
    }

    #[tokio::test]
    async fn debug_logs_dual_auth_ndjson_validation_and_traversal_rejection() {
        let dir = tempfile::tempdir().unwrap();
        let data_dir = dir.path().to_path_buf();
        let cfg = DaemonConfig {
            bind_addr: "127.0.0.1:0".parse().unwrap(),
            data_dir: data_dir.clone(),
            label: "logs-host".into(),
            enable_mdns: false,
            extra_sans: vec![],
            public_host: None,
            behind_proxy: false,
            relay_url: None,
            debug_logs_token: Some("s3cr3t-debug-token".into()),
            ollama_base_url: "http://127.0.0.1:11434".into(),
            browser_proxy: None,
            release_pubkey_hex: None,
            db_encryption_key_hex: None,
        };
        let id = HostIdentity::from_seed([21u8; 32]);
        let tls = TlsMaterial::generate(&id.node_id, &["localhost".into()]).unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked(id.node_id.clone(), [22u8; 32]));
        let db = DaemonDb::open_in_memory().unwrap();
        let state = AppState::new(cfg, id, tls, vault, db, None);
        let app = build_router(state.clone());

        let ndjson = "{\"level\":\"INFO\",\"cat\":\"net\",\"msg\":\"hello\"}\n{\"level\":\"WARN\",\"cat\":\"tls\",\"msg\":\"retry\"}\n";

        // 1. Unauthenticated -> 401
        let unauth = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/debug-logs")
                    .body(Body::from(ndjson))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(unauth.status(), StatusCode::UNAUTHORIZED);

        // Wrong bearer token -> 401
        let wrong_bearer = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/debug-logs")
                    .header("authorization", "Bearer wrong-token")
                    .body(Body::from(ndjson))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(wrong_bearer.status(), StatusCode::UNAUTHORIZED);

        // 2. Valid bearer token -> 202 Accepted {"accepted": 2}
        let bearer_ok = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/debug-logs")
                    .header("authorization", "Bearer s3cr3t-debug-token")
                    .header("x-kira-device-id", "iphone-16-pro")
                    .body(Body::from(ndjson))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(bearer_ok.status(), StatusCode::ACCEPTED);
        let body_bytes = to_bytes(bearer_ok.into_body(), 64 * 1024).await.unwrap();
        let parsed: Value = serde_json::from_slice(&body_bytes).unwrap();
        assert_eq!(parsed["accepted"], json!(2));

        let log_file = data_dir.join("debug-logs").join("iphone-16-pro.jsonl");
        assert!(log_file.exists());
        let saved = std::fs::read_to_string(&log_file).unwrap();
        assert_eq!(saved.lines().count(), 2);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let mode = std::fs::metadata(&log_file).unwrap().permissions().mode() & 0o777;
            assert_eq!(mode, 0o600);
        }

        // 3. Path traversal in X-Kira-Device-Id -> 400 Bad Request
        let traversal = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/debug-logs")
                    .header("authorization", "Bearer s3cr3t-debug-token")
                    .header("x-kira-device-id", "../escaped")
                    .body(Body::from("{\"msg\":\"nope\"}\n"))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(traversal.status(), StatusCode::BAD_REQUEST);
        assert!(!data_dir.join("escaped.jsonl").exists());

        // 4. Valid paired-device Ed25519 auth -> 202 Accepted {"accepted": 1}
        let dev_key = SigningKey::from_bytes(&[33u8; 32]);
        let dev_pk_hex = hex::encode(dev_key.verifying_key().to_bytes());
        state
            .db
            .upsert_paired_device(PairedDevice {
                device_id: "paired-pixel-1".into(),
                label: "Pixel".into(),
                pubkey_hex: dev_pk_hex,
                paired_at: now_unix_millis(),
                last_seen_at: None,
                revoked: false,
            })
            .await
            .unwrap();
        let ed_body = "{\"level\":\"ERROR\",\"msg\":\"spki ok\"}\n";
        let ts = now_unix_secs();
        let nonce = "debug-log-nonce-0001";
        let sign_in = canonical_http_signing_input(
            "POST",
            "/v1/debug-logs",
            ts,
            nonce,
            ed_body.as_bytes(),
        );
        let sig = hex::encode(dev_key.sign(&sign_in).to_bytes());
        let ed_ok = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/debug-logs")
                    .header("x-kira-device-id", "paired-pixel-1")
                    .header("x-kira-timestamp", ts.to_string())
                    .header("x-kira-nonce", nonce)
                    .header("x-kira-signature", sig)
                    .body(Body::from(ed_body))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(ed_ok.status(), StatusCode::ACCEPTED);
        let ed_bytes = to_bytes(ed_ok.into_body(), 64 * 1024).await.unwrap();
        let ed_parsed: Value = serde_json::from_slice(&ed_bytes).unwrap();
        assert_eq!(ed_parsed["accepted"], json!(1));
        assert!(data_dir.join("debug-logs").join("paired-pixel-1.jsonl").exists());
    }

    #[tokio::test]
    async fn rpc_contract_routines_validation_and_workspace_fs_list_read() {
        let dir = tempfile::tempdir().unwrap();
        let data_dir = dir.path().join("daemon-data");
        std::fs::create_dir_all(&data_dir).unwrap();
        let cfg = DaemonConfig {
            bind_addr: "127.0.0.1:0".parse().unwrap(),
            data_dir: data_dir.clone(),
            label: "contract-host".into(),
            enable_mdns: false,
            extra_sans: vec![],
            public_host: None,
            behind_proxy: false,
            relay_url: None,
            debug_logs_token: None,
            ollama_base_url: "http://127.0.0.1:11434".into(),
            browser_proxy: None,
            release_pubkey_hex: None,
            db_encryption_key_hex: None,
        };
        let id = HostIdentity::from_seed([41u8; 32]);
        let tls = TlsMaterial::generate(&id.node_id, &["localhost".into()]).unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked(id.node_id.clone(), [42u8; 32]));
        let db = DaemonDb::open_in_memory().unwrap();
        let state = AppState::new(cfg, id, tls, vault, db, None);

        // 1. routines.upsert rejects unsupported step kind immediately (HTTP 400 invalid_routine).
        let bad_res = dispatch_rpc(
            &state,
            "routines.upsert",
            json!({
                "routine_id": "sched_bad",
                "name": "Bad Step",
                "cron_expr": "once:1797877564545",
                "timezone": "UTC",
                "steps": [{ "kind": "unknown_kind", "prompt": "x" }]
            }),
        )
        .await;
        let (status, code, msg) = bad_res.expect_err("must reject invalid step kind");
        assert_eq!(status, StatusCode::BAD_REQUEST);
        assert_eq!(code, "invalid_routine");
        assert!(msg.contains("unsupported routine step kind 'unknown_kind'"));

        // 2. routines.upsert accepts http_fetch + template with {{prev}} and returns saved=true.
        let ok_res = dispatch_rpc(
            &state,
            "routines.upsert",
            json!({
                "routine_id": "sched_btc",
                "space_id": "space_1",
                "name": "BTC Check",
                "cron_expr": "once:1797877564545",
                "timezone": "Africa/Cairo",
                "steps": [
                    { "kind": "http_fetch", "url": "https://api.coinbase.com/v2/prices/BTC-USD/spot" },
                    { "kind": "template", "prompt": "BTC: {{prev}}" }
                ]
            }),
        )
        .await
        .expect("valid http_fetch + template routine must save");
        assert_eq!(ok_res["saved"], json!(true));

        // 3. host.info advertises workspace.fs, schedules.once, routines.http_fetch, routines.validate, push.e2ee, build_id, and current crate version.
        let info = state.host_info();
        assert_eq!(info.version, env!("CARGO_PKG_VERSION"));
        assert!(!info.build_id.is_empty(), "build_id must be embedded");
        for cap in ["workspace.fs", "workspace.exec", "schedules.once", "routines.http_fetch", "routines.validate", "push.e2ee"] {
            assert!(info.capabilities.iter().any(|c| c == cap), "missing cap {cap}: {:?}", info.capabilities);
        }

        // 4. fs.list and fs.read are wired and return workspace entries.
        let list = dispatch_rpc(&state, "fs.list", json!({ "path": ".", "limit": 10 }))
            .await
            .expect("fs.list must succeed");
        assert!(list["entries"].is_array());

        // 5. push.register / push.status / push.unregister work and never leak keys.
        use base64::Engine as _;
        let key_b64 = base64::engine::general_purpose::STANDARD.encode([0x11u8; 32]);
        let reg = dispatch_rpc(
            &state,
            "push.register",
            json!({
                "device_id": "iphone-17",
                "relay_url": "https://push.kira.example",
                "push_handle": "opaque_handle_1234567890",
                "kid": "k1",
                "key_b64": key_b64,
                "epoch": 1
            }),
        )
        .await
        .expect("push.register must succeed");
        assert_eq!(reg["registered"], json!(true));
        let st = dispatch_rpc(&state, "push.status", json!({})).await.expect("push.status");
        assert_eq!(st["count"], json!(1));
        assert!(!st.to_string().contains(&key_b64), "push.status must never expose push key");
        let unreg = dispatch_rpc(&state, "push.unregister", json!({ "device_id": "iphone-17" }))
            .await
            .expect("push.unregister");
        assert_eq!(unreg["removed"], json!(true));

        // 6. push.register deduplicates by push_handle when device_id rotates, and routines.set_enabled / update_notify_policy work.
        dispatch_rpc(
            &state,
            "push.register",
            json!({
                "device_id": "dev-old",
                "relay_url": "https://push.kira.example",
                "push_handle": "shared_apns_handle_123",
                "kid": "k1",
                "key_b64": key_b64,
                "epoch": 1
            }),
        )
        .await
        .expect("register old");
        let reg_new = dispatch_rpc(
            &state,
            "push.register",
            json!({
                "device_id": "dev-new",
                "relay_url": "https://push.kira.example",
                "push_handle": "shared_apns_handle_123",
                "kid": "k1",
                "key_b64": key_b64,
                "epoch": 1
            }),
        )
        .await
        .expect("register new");
        assert_eq!(reg_new["count"], json!(1), "same push_handle under new device_id must collapse to 1 row");

        let paused = dispatch_rpc(
            &state,
            "routines.set_enabled",
            json!({ "routine_id": "sched_btc", "enabled": false }),
        )
        .await
        .expect("routines.set_enabled");
        assert_eq!(paused["updated"], json!(true));
        let policy = dispatch_rpc(
            &state,
            "routines.update_notify_policy",
            json!({ "routine_id": "sched_btc", "notify_policy": "action_or_error" }),
        )
        .await
        .expect("routines.update_notify_policy");
        assert_eq!(policy["updated"], json!(true));
        let listed = dispatch_rpc(&state, "routines.list", json!({})).await.expect("routines.list");
        let r0 = listed["routines"].as_array().unwrap().iter().find(|r| r["routine_id"] == "sched_btc").unwrap();
        assert_eq!(r0["enabled"], json!(false));
        assert_eq!(r0["notify_policy"], json!("action_or_error"));
    }

    #[tokio::test]
    async fn pairing_claim_deletes_bootstrap_nonce_approval_pushes_on_succeeded_and_fs_blocks_sensitive_paths() {
        use base64::Engine as _;

        let state = test_state();
        let app = build_router(state.clone());

        // 1. Persisted bootstrap_pairing_nonce in SQLite must be deleted when claimed.
        let minted = state
            .pairing_nonces
            .mint(now_unix_secs(), PAIRING_NONCE_TTL_SECS);
        state
            .db
            .upsert_meta(
                "bootstrap_pairing_nonce".into(),
                json!({ "nonce": minted.nonce, "expires_at_secs": minted.expires_at_secs }).to_string(),
            )
            .await
            .unwrap();
        let dev_key = SigningKey::from_bytes(&[55u8; 32]);
        let dev_pk_hex = hex::encode(dev_key.verifying_key().to_bytes());
        let proof_msg = pairing_proof_message(&state.identity.node_id, &minted.nonce, "dev-audit-1");
        let proof_sig = hex::encode(dev_key.sign(&proof_msg).to_bytes());
        let claim_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/pairing/claim")
                    .header("content-type", "application/json")
                    .body(Body::from(
                        json!({
                            "pairingNonce": minted.nonce,
                            "deviceId": "dev-audit-1",
                            "deviceLabel": "AuditPhone",
                            "devicePubkeyHex": dev_pk_hex,
                            "proofSignatureHex": proof_sig,
                        })
                        .to_string(),
                    ))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(claim_resp.status(), StatusCode::OK);
        assert!(
            state
                .db
                .get_meta("bootstrap_pairing_nonce".into())
                .await
                .unwrap()
                .is_none(),
            "bootstrap_pairing_nonce must be deleted from SQLite upon consumption"
        );

        // 2. Approved effect settling to "succeeded" fires a completion push; skewed timestamp is rejected.
        let push_hits = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let hits_srv = Arc::clone(&push_hits);
        let push_app = Router::new().route(
            "/v1/push",
            post(move || {
                let h = Arc::clone(&hits_srv);
                async move {
                    h.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                    StatusCode::OK
                }
            }),
        );
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let push_addr = listener.local_addr().unwrap();
        let push_srv = tokio::spawn(async move {
            let _ = axum::serve(listener, push_app).await;
        });

        let key_b64 = base64::engine::general_purpose::STANDARD.encode([0x77u8; 32]);
        state
            .scheduler
            .register_push_subscription(
                "dev-audit-1".into(),
                format!("http://{push_addr}"),
                "handle-approval-push".into(),
                "k1".into(),
                key_b64,
                1,
                false,
                None,
            )
            .await
            .unwrap();

        let now_ms = now_unix_millis();
        state
            .db
            .create_effect(crate::db::DaemonEffectRow {
                effect_id: "eff_push_1".into(),
                occurrence_id: None,
                kind: "webhook".into(),
                target: "notify_user".into(),
                payload_json: "{}".into(),
                expected_tool_digest: None,
                status: "pending_approval".into(),
                decision_by: None,
                decision_sig_hex: None,
                result_json: None,
                last_error: None,
                created_at: now_ms,
                updated_at: now_ms,
            })
            .await
            .unwrap();

        // Skewed decision timestamp -> 401
        let stale_ts = now_unix_secs() - 3600;
        let stale_sig = hex::encode(
            dev_key
                .sign(&approval_decision_message(
                    &state.identity.node_id,
                    "eff_push_1",
                    "approve",
                    stale_ts,
                ))
                .to_bytes(),
        );
        let stale_body = json!({
            "decision": "approve",
            "timestampSecs": stale_ts,
            "decisionSignatureHex": stale_sig,
        })
        .to_string();
        let ts_req = now_unix_secs();
        let n_stale = "nonce-approval-stale-01";
        let req_sig_stale = hex::encode(
            dev_key
                .sign(&canonical_http_signing_input(
                    "POST",
                    "/v1/approvals/eff_push_1/decision",
                    ts_req,
                    n_stale,
                    stale_body.as_bytes(),
                ))
                .to_bytes(),
        );
        let stale_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/approvals/eff_push_1/decision")
                    .header("content-type", "application/json")
                    .header("x-kira-device-id", "dev-audit-1")
                    .header("x-kira-timestamp", ts_req.to_string())
                    .header("x-kira-nonce", n_stale)
                    .header("x-kira-signature", req_sig_stale)
                    .body(Body::from(stale_body))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(stale_resp.status(), StatusCode::UNAUTHORIZED);

        // Fresh decision timestamp -> 200 OK, effect settles to "succeeded", push fires!
        let fresh_ts = now_unix_secs();
        let fresh_sig = hex::encode(
            dev_key
                .sign(&approval_decision_message(
                    &state.identity.node_id,
                    "eff_push_1",
                    "approve",
                    fresh_ts,
                ))
                .to_bytes(),
        );
        let fresh_body = json!({
            "decision": "approve",
            "timestampSecs": fresh_ts,
            "decisionSignatureHex": fresh_sig,
        })
        .to_string();
        let n_fresh = "nonce-approval-fresh-01";
        let req_sig_fresh = hex::encode(
            dev_key
                .sign(&canonical_http_signing_input(
                    "POST",
                    "/v1/approvals/eff_push_1/decision",
                    fresh_ts,
                    n_fresh,
                    fresh_body.as_bytes(),
                ))
                .to_bytes(),
        );
        let ok_resp = app
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri("/v1/approvals/eff_push_1/decision")
                    .header("content-type", "application/json")
                    .header("x-kira-device-id", "dev-audit-1")
                    .header("x-kira-timestamp", fresh_ts.to_string())
                    .header("x-kira-nonce", n_fresh)
                    .header("x-kira-signature", req_sig_fresh)
                    .body(Body::from(fresh_body))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(ok_resp.status(), StatusCode::OK);
        assert_eq!(
            push_hits.load(std::sync::atomic::Ordering::SeqCst),
            1,
            "approved effect settling to succeeded must fire completion push"
        );
        push_srv.abort();

        // 3. Sensitive daemon paths are blocked in both fs.list and fs.read
        assert!(is_sensitive_daemon_file(
            &state.config.data_dir.join("vault.json"),
            &state.config.data_dir
        ));
        assert!(is_sensitive_daemon_file(
            std::path::Path::new("/tmp/project/.env.production"),
            &state.config.data_dir
        ));
        assert!(is_sensitive_daemon_file(
            std::path::Path::new("/home/u/.aws/credentials"),
            &state.config.data_dir
        ));
        assert!(is_sensitive_daemon_file(
            std::path::Path::new("/home/u/.kube/config"),
            &state.config.data_dir
        ));
        assert!(is_sensitive_daemon_file(
            std::path::Path::new("/home/u/.netrc"),
            &state.config.data_dir
        ));
        assert!(is_sensitive_daemon_file(
            std::path::Path::new("/home/u/.git-credentials"),
            &state.config.data_dir
        ));
    }
}
