//! Kira Link (`kira-link-v1`): Zero-Knowledge E2EE Relay Server (`kira-daemon relay`) AND
//! Outbound Relay Connector for `kira-daemon`.
//!
//! Wire-compatible with `relay/daemon-relay` (Cloudflare Worker + Hibernatable Durable Object).
//! - Daemons prove ownership of `node_id` via Ed25519 challenge-response (`kira-relay-bind-v1`).
//! - Clients seal every HTTP/RPC/event/pairing request end-to-end with ephemeral X25519 ECDH +
//!   XChaCha20-Poly1305 (`kira-link-v1-c2d` / `kira-link-v1-d2c`) and sign with their Ed25519 key.
//! - The relay sees ONLY opaque ciphertext envelopes and never has access to keys, RPCs, or files.

use crate::crypto::{
    ed25519_pk_to_x25519, now_unix_secs, random_hex, verify_ed25519_hex, x25519_public_key,
    x25519_shared_secret, CryptoError, HostIdentity,
};
use crate::server::{build_router, AppState};
use axum::body::{to_bytes, Body};
use axum::extract::ws::{Message as WsMessage, WebSocket, WebSocketUpgrade};
use axum::extract::{Path, State};
use axum::http::{HeaderName, HeaderValue, Method, Request, StatusCode};
use axum::response::{IntoResponse, Response};
use axum::routing::{get, post};
use axum::{Json, Router};
use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{Key, XChaCha20Poly1305, XNonce};
use futures_util::{SinkExt, StreamExt};
use rand::rngs::OsRng;
use rand::RngCore;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;
use tokio::sync::{mpsc, oneshot, Mutex, Semaphore};
use tokio_tungstenite::tungstenite::Message as ClientWsMsg;
use tower::ServiceExt;
use zeroize::Zeroizing;

const MAX_RELAY_BODY_BYTES: usize = 4 * 1024 * 1024;
const RELAY_CLOCK_SKEW_SECS: i64 = 120;
const RELAY_REQUEST_TIMEOUT_SECS: u64 = 35;
const RELAY_IDLE_TIMEOUT_SECS: u64 = 70;
const MAX_RELAY_PENDING_REQUESTS: usize = 1024;
const MAX_CONCURRENT_RELAY_DISPATCHES: usize = 32;

/// Inner plaintext HTTP-like request tunneled inside E2EE `sealedB64`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InnerHttpRequest {
    pub method: String,
    pub path: String,
    #[serde(default)]
    pub headers: HashMap<String, String>,
    #[serde(default)]
    pub body: String,
}

/// Inner plaintext HTTP-like response returned inside E2EE `sealedB64`.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InnerHttpResponse {
    pub status: u16,
    pub body: String,
}

/// Opaque client→relay→daemon envelope (zero plaintext visible to relay).
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RelayClientEnvelope {
    pub req_id: String,
    pub node_id: String,
    pub device_id: String,
    pub device_pubkey_hex: String,
    pub timestamp_secs: i64,
    pub eph_pub_hex: String,
    pub sealed_b64: String,
    pub signature_hex: String,
}

/// Opaque daemon→relay→client response frame (zero plaintext visible to relay).
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RelayDaemonResponse {
    #[serde(rename = "type", default = "default_relay_resp_type")]
    pub kind: String,
    pub req_id: String,
    pub node_id: String,
    pub sealed_b64: String,
    pub signature_hex: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

fn default_relay_resp_type() -> String {
    "relay_resp".to_string()
}

pub fn derive_link_keys(
    shared: &[u8; 32],
    eph_pub: &[u8; 32],
    host_pub: &[u8; 32],
) -> (Zeroizing<[u8; 32]>, Zeroizing<[u8; 32]>) {
    let mut h_req = Sha256::new();
    h_req.update(b"kira-link-v1-c2d");
    h_req.update(shared);
    h_req.update(eph_pub);
    h_req.update(host_pub);
    let mut req_key = Zeroizing::new([0u8; 32]);
    req_key.copy_from_slice(&h_req.finalize());

    let mut h_resp = Sha256::new();
    h_resp.update(b"kira-link-v1-d2c");
    h_resp.update(shared);
    h_resp.update(eph_pub);
    h_resp.update(host_pub);
    let mut resp_key = Zeroizing::new([0u8; 32]);
    resp_key.copy_from_slice(&h_resp.finalize());
    (req_key, resp_key)
}

fn link_aad(node_id: &str, req_id: &str) -> Vec<u8> {
    format!("kira-link-v1:{node_id}:{req_id}").into_bytes()
}

pub fn seal_xchacha(key: &[u8; 32], plaintext: &[u8], aad: &[u8]) -> Result<Vec<u8>, CryptoError> {
    let cipher = XChaCha20Poly1305::new(Key::from_slice(key));
    let mut nonce = [0u8; 24];
    OsRng.fill_bytes(&mut nonce);
    let ct = cipher
        .encrypt(
            XNonce::from_slice(&nonce),
            Payload {
                msg: plaintext,
                aad,
            },
        )
        .map_err(|_| CryptoError::AeadFailed)?;
    let mut out = Vec::with_capacity(24 + ct.len());
    out.extend_from_slice(&nonce);
    out.extend_from_slice(&ct);
    Ok(out)
}

pub fn open_xchacha(key: &[u8; 32], sealed: &[u8], aad: &[u8]) -> Result<Vec<u8>, CryptoError> {
    if sealed.len() < 24 + 16 {
        return Err(CryptoError::AeadFailed);
    }
    let cipher = XChaCha20Poly1305::new(Key::from_slice(key));
    cipher
        .decrypt(
            XNonce::from_slice(&sealed[..24]),
            Payload {
                msg: &sealed[24..],
                aad,
            },
        )
        .map_err(|_| CryptoError::AeadFailed)
}

pub fn client_envelope_sig_input(
    node_id: &str,
    req_id: &str,
    timestamp_secs: i64,
    eph_pub_hex: &str,
    sealed_bytes: &[u8],
) -> Vec<u8> {
    let sealed_sha = hex::encode(Sha256::digest(sealed_bytes));
    format!("kira-link-v1\n{node_id}\n{req_id}\n{timestamp_secs}\n{eph_pub_hex}\n{sealed_sha}")
        .into_bytes()
}

pub fn daemon_response_sig_input(node_id: &str, req_id: &str, sealed_bytes: &[u8]) -> Vec<u8> {
    let sealed_sha = hex::encode(Sha256::digest(sealed_bytes));
    format!("kira-link-v1-resp\n{node_id}\n{req_id}\n{sealed_sha}").into_bytes()
}

pub fn relay_bind_sig_input(node_id: &str, nonce: &str, timestamp_secs: i64) -> Vec<u8> {
    format!("kira-relay-bind-v1\n{node_id}\n{nonce}\n{timestamp_secs}").into_bytes()
}

/// Helper used in tests and Rust clients to seal a request envelope for `host_pubkey_hex`.
pub fn seal_client_envelope(
    node_id: &str,
    host_pubkey_hex: &str,
    device_id: &str,
    device_identity: &HostIdentity,
    req_id: &str,
    inner: &InnerHttpRequest,
) -> Result<(RelayClientEnvelope, Zeroizing<[u8; 32]>), CryptoError> {
    let host_pk_vec = hex::decode(host_pubkey_hex.trim())
        .map_err(|e| CryptoError::InvalidKey(format!("host pubkey hex: {e}")))?;
    if host_pk_vec.len() != 32 {
        return Err(CryptoError::InvalidKey("host pubkey must be 32 bytes".into()));
    }
    let mut host_pk = [0u8; 32];
    host_pk.copy_from_slice(&host_pk_vec);
    let host_x25519 = ed25519_pk_to_x25519(&host_pk)?;

    let mut eph_sk = Zeroizing::new([0u8; 32]);
    OsRng.fill_bytes(&mut *eph_sk);
    let eph_pub = x25519_public_key(&eph_sk);
    let eph_pub_hex = hex::encode(eph_pub);
    let shared = Zeroizing::new(x25519_shared_secret(&eph_sk, &host_x25519)?);
    let (req_key, resp_key) = derive_link_keys(&shared, &eph_pub, &host_pk);

    let plaintext = serde_json::to_vec(inner).map_err(|_| CryptoError::AeadFailed)?;
    let aad = link_aad(node_id, req_id);
    let sealed_bytes = seal_xchacha(&req_key, &plaintext, &aad)?;
    let ts = now_unix_secs();
    let sig_msg = client_envelope_sig_input(node_id, req_id, ts, &eph_pub_hex, &sealed_bytes);
    let signature_hex = device_identity.sign(&sig_msg);

    let env = RelayClientEnvelope {
        req_id: req_id.to_string(),
        node_id: node_id.to_string(),
        device_id: device_id.to_string(),
        device_pubkey_hex: device_identity.pubkey_hex.clone(),
        timestamp_secs: ts,
        eph_pub_hex,
        sealed_b64: B64.encode(&sealed_bytes),
        signature_hex,
    };
    Ok((env, resp_key))
}

/// Processes one E2EE `RelayClientEnvelope` inside `kira-daemon`:
/// verifies signature, clock skew, & replay guard, decrypts with X25519 + XChaCha20-Poly1305,
/// dispatches through the exact same Axum router as direct HTTPS, and seals + signs the response!
pub async fn handle_relayed_envelope(
    state: Arc<AppState>,
    env: RelayClientEnvelope,
) -> RelayDaemonResponse {
    let router = build_router(state.clone());
    handle_relayed_envelope_with_router(state, router, env).await
}

async fn handle_relayed_envelope_with_router(
    state: Arc<AppState>,
    router: Router,
    env: RelayClientEnvelope,
) -> RelayDaemonResponse {
    match process_relayed_envelope_inner(state.clone(), router, &env).await {
        Ok(resp) => resp,
        Err(err_msg) => RelayDaemonResponse {
            kind: "relay_resp".to_string(),
            req_id: env.req_id,
            node_id: state.identity.node_id.clone(),
            sealed_b64: String::new(),
            signature_hex: String::new(),
            error: Some(err_msg),
        },
    }
}

async fn process_relayed_envelope_inner(
    state: Arc<AppState>,
    router: Router,
    env: &RelayClientEnvelope,
) -> Result<RelayDaemonResponse, String> {
    if env.node_id != state.identity.node_id {
        return Err("node_id_mismatch".into());
    }
    let now = now_unix_secs();
    if (now - env.timestamp_secs).abs() > RELAY_CLOCK_SKEW_SECS {
        return Err("timestamp_skew".into());
    }
    let sealed_bytes = B64
        .decode(env.sealed_b64.trim().as_bytes())
        .map_err(|_| "invalid_sealed_b64".to_string())?;
    let eph_pub_vec = hex::decode(env.eph_pub_hex.trim())
        .map_err(|_| "invalid_eph_pub_hex".to_string())?;
    if eph_pub_vec.len() != 32 {
        return Err("invalid_eph_pub_len".into());
    }
    let mut eph_pub = [0u8; 32];
    eph_pub.copy_from_slice(&eph_pub_vec);

    // Verify client signature using paired device pubkey when paired, or provided pubkey (restricted
    // below to /v1/pairing/claim and /v1/host only if unpaired!).
    let paired_device = state
        .db
        .get_paired_device(env.device_id.clone())
        .await
        .ok()
        .flatten();
    if paired_device.as_ref().is_some_and(|d| d.revoked) {
        return Err("device_revoked".into());
    }
    let signer_pubkey = paired_device
        .as_ref()
        .map(|d| d.pubkey_hex.as_str())
        .unwrap_or(env.device_pubkey_hex.as_str());
    let sig_msg = client_envelope_sig_input(
        &env.node_id,
        &env.req_id,
        env.timestamp_secs,
        &env.eph_pub_hex.to_lowercase(),
        &sealed_bytes,
    );
    verify_ed25519_hex(signer_pubkey, &sig_msg, &env.signature_hex)
        .map_err(|_| "invalid_client_signature".to_string())?;

    // Deduplicate outer (device_id, req_id) envelopes via RequestReplayGuard.
    let replay_nonce = format!("relay-v1:{}", env.req_id.trim());
    state
        .replay_guard
        .check_and_record(&env.device_id, &replay_nonce, env.timestamp_secs, now)
        .map_err(|e| match e {
            CryptoError::ReplayDetected => "replay_detected".to_string(),
            CryptoError::TimestampSkew => "timestamp_skew".to_string(),
            _ => "invalid_req_id".to_string(),
        })?;

    // Derive X25519 shared secret with our permanent host key + client ephemeral key.
    let host_x25519_sk = state.identity.x25519_secret_bytes();
    let shared = Zeroizing::new(
        x25519_shared_secret(&host_x25519_sk, &eph_pub)
            .map_err(|_| "invalid_x25519_key".to_string())?,
    );
    let host_pk = state.identity.verifying_key().to_bytes();
    let (req_key, resp_key) = derive_link_keys(&shared, &eph_pub, &host_pk);

    let aad = link_aad(&env.node_id, &env.req_id);
    let plaintext = open_xchacha(&req_key, &sealed_bytes, &aad)
        .map_err(|_| "aead_decrypt_failed".to_string())?;
    let inner: InnerHttpRequest =
        serde_json::from_slice(&plaintext).map_err(|_| "invalid_inner_request".to_string())?;

    // Unpaired devices may ONLY hit `/v1/pairing/claim` or `/v1/host` over the relay.
    let path_only = inner.path.split('?').next().unwrap_or("");
    if paired_device.is_none() && path_only != "/v1/pairing/claim" && path_only != "/v1/host" {
        return Err("unpaired_device_forbidden".into());
    }

    // Dispatch into the exact same Axum router used for direct HTTPS requests.
    let method = Method::from_bytes(inner.method.to_uppercase().as_bytes())
        .map_err(|_| "invalid_http_method".to_string())?;
    let mut builder = Request::builder().method(method).uri(&inner.path);
    for (k, v) in &inner.headers {
        if let (Ok(hn), Ok(hv)) = (
            HeaderName::from_bytes(k.as_bytes()),
            HeaderValue::from_str(v),
        ) {
            builder = builder.header(hn, hv);
        }
    }
    let req = builder
        .body(Body::from(inner.body.into_bytes()))
        .map_err(|_| "build_inner_http_request".to_string())?;

    let resp = router
        .oneshot(req)
        .await
        .map_err(|_| "router_dispatch_failed".to_string())?;
    let status = resp.status().as_u16();
    let resp_body = to_bytes(resp.into_body(), MAX_RELAY_BODY_BYTES)
        .await
        .map_err(|_| "read_inner_resp_failed".to_string())?;
    let inner_resp = InnerHttpResponse {
        status,
        body: String::from_utf8_lossy(&resp_body).to_string(),
    };
    let resp_plain = serde_json::to_vec(&inner_resp).map_err(|_| "encode_inner_resp".to_string())?;
    let resp_sealed =
        seal_xchacha(&resp_key, &resp_plain, &aad).map_err(|_| "seal_resp_failed".to_string())?;
    let resp_sig_msg = daemon_response_sig_input(&env.node_id, &env.req_id, &resp_sealed);
    let resp_sig_hex = state.identity.sign(&resp_sig_msg);

    Ok(RelayDaemonResponse {
        kind: "relay_resp".to_string(),
        req_id: env.req_id.clone(),
        node_id: state.identity.node_id.clone(),
        sealed_b64: B64.encode(&resp_sealed),
        signature_hex: resp_sig_hex,
        error: None,
    })
}

/// Converts an HTTP(S) relay base URL into the daemon's outbound WebSocket endpoint `/v1/node/<node_id>`.
pub fn daemon_relay_ws_url(relay_base_url: &str, node_id: &str) -> String {
    let trimmed = relay_base_url.trim().trim_end_matches('/');
    let ws_base = if let Some(rest) = trimmed.strip_prefix("https://") {
        format!("wss://{rest}")
    } else if let Some(rest) = trimmed.strip_prefix("http://") {
        format!("ws://{rest}")
    } else {
        trimmed.to_string()
    };
    format!("{ws_base}/v1/node/{node_id}")
}

/// Spawns the persistent outbound Kira Link relay connector with automatic exponential backoff.
pub fn spawn_outbound_relay_connector(
    state: Arc<AppState>,
    relay_base_url: String,
) -> tokio::task::JoinHandle<()> {
    tokio::spawn(async move {
        let mut backoff_secs = 1u64;
        loop {
            let ws_url = daemon_relay_ws_url(&relay_base_url, &state.identity.node_id);
            let started_at = std::time::Instant::now();
            match run_outbound_relay_session(state.clone(), &ws_url).await {
                Ok(()) => {
                    backoff_secs = 1;
                    tracing::info!(relay = %relay_base_url, "kira-link relay session closed cleanly; reconnecting");
                }
                Err(err) => {
                    // Reset backoff after a healthy established session so routine periodic edge resets
                    // reconnect in 1s instead of escalating to 30s outage windows.
                    if started_at.elapsed() >= Duration::from_secs(15) {
                        backoff_secs = 1;
                    }
                    tracing::warn!(
                        relay = %relay_base_url,
                        backoff_secs,
                        error = %err,
                        "kira-link relay disconnected; retrying"
                    );
                }
            }
            tokio::time::sleep(Duration::from_secs(backoff_secs)).await;
            backoff_secs = (backoff_secs * 2).min(30);
        }
    })
}

async fn run_outbound_relay_session(state: Arc<AppState>, ws_url: &str) -> Result<(), String> {
    let (ws_stream, _) = tokio_tungstenite::connect_async(ws_url)
        .await
        .map_err(|e| format!("ws connect: {e}"))?;
    let (mut write, mut read) = ws_stream.split();

    // 1. Wait for server challenge frame.
    let first = tokio::time::timeout(Duration::from_secs(15), read.next())
        .await
        .map_err(|_| "challenge timeout".to_string())?
        .ok_or_else(|| "socket closed before challenge".to_string())?
        .map_err(|e| format!("challenge read: {e}"))?;
    let challenge_text = first.into_text().map_err(|e| format!("challenge text: {e}"))?;
    let challenge_val: Value =
        serde_json::from_str(&challenge_text).map_err(|e| format!("challenge json: {e}"))?;
    let nonce = challenge_val
        .get("nonce")
        .and_then(Value::as_str)
        .ok_or_else(|| "missing challenge nonce".to_string())?;

    // 2. Sign bind challenge with our permanent Ed25519 host identity.
    let ts = now_unix_secs();
    let bind_msg = relay_bind_sig_input(&state.identity.node_id, nonce, ts);
    let sig_hex = state.identity.sign(&bind_msg);
    let reg = json!({
        "type": "register",
        "nodeId": state.identity.node_id,
        "hostPubkeyHex": state.identity.pubkey_hex,
        "nonce": nonce,
        "timestampSecs": ts,
        "signatureHex": sig_hex,
    });
    write
        .send(ClientWsMsg::Text(reg.to_string().into()))
        .await
        .map_err(|e| format!("send register: {e}"))?;

    // 3. Await `registered` confirmation.
    let ack = tokio::time::timeout(Duration::from_secs(15), read.next())
        .await
        .map_err(|_| "register ack timeout".to_string())?
        .ok_or_else(|| "closed before register ack".to_string())?
        .map_err(|e| format!("ack read: {e}"))?;
    let ack_text = ack.into_text().map_err(|e| format!("ack text: {e}"))?;
    let ack_val: Value = serde_json::from_str(&ack_text).map_err(|e| format!("ack json: {e}"))?;
    if ack_val.get("type").and_then(Value::as_str) != Some("registered") {
        return Err(format!("relay rejected registration: {ack_text}"));
    }
    tracing::info!(node_id = %state.identity.node_id, ws_url = %ws_url, "kira-link outbound relay connected");

    // 4. Process incoming opaque E2EE client envelopes concurrently with periodic keepalive pings,
    //    enforcing a liveness/pong idle timeout, bounded concurrency, and immediate reconnect if the writer task exits.
    let shared_router = build_router(state.clone());
    let dispatch_sem = Arc::new(Semaphore::new(MAX_CONCURRENT_RELAY_DISPATCHES));
    let (tx, mut rx) = mpsc::channel::<String>(64);
    let mut writer_task = tokio::spawn(async move {
        let mut ping_interval = tokio::time::interval(Duration::from_secs(25));
        loop {
            tokio::select! {
                Some(payload) = rx.recv() => {
                    if write.send(ClientWsMsg::Text(payload.into())).await.is_err() {
                        break;
                    }
                }
                _ = ping_interval.tick() => {
                    let ping = json!({ "type": "ping" }).to_string();
                    if write.send(ClientWsMsg::Text(ping.into())).await.is_err() {
                        break;
                    }
                }
                else => break,
            }
        }
    });

    let idle_timeout = Duration::from_secs(RELAY_IDLE_TIMEOUT_SECS);
    let idle_sleep = tokio::time::sleep(idle_timeout);
    tokio::pin!(idle_sleep);

    loop {
        tokio::select! {
            _ = &mut writer_task => {
                return Err("relay ws writer exited".to_string());
            }
            _ = &mut idle_sleep => {
                writer_task.abort();
                return Err("relay pong/liveness idle timeout".to_string());
            }
            frame_opt = read.next() => {
                let Some(frame_res) = frame_opt else {
                    writer_task.abort();
                    return Ok(());
                };
                let frame = match frame_res {
                    Ok(f) => f,
                    Err(e) => {
                        writer_task.abort();
                        return Err(format!("ws read: {e}"));
                    }
                };
                // Any received WebSocket frame (including pong or relay_req) proves peer liveness.
                idle_sleep.as_mut().reset(tokio::time::Instant::now() + idle_timeout);
                if matches!(frame, ClientWsMsg::Close(_)) {
                    writer_task.abort();
                    return Ok(());
                }
                let Ok(text) = frame.into_text() else {
                    continue;
                };
                let Ok(val) = serde_json::from_str::<Value>(&text) else {
                    continue;
                };
                if val.get("type").and_then(Value::as_str) == Some("relay_req") {
                    if let Ok(env) = serde_json::from_value::<RelayClientEnvelope>(val) {
                        match dispatch_sem.clone().try_acquire_owned() {
                            Ok(permit) => {
                                let st = state.clone();
                                let router = shared_router.clone();
                                let reply_tx = tx.clone();
                                tokio::spawn(async move {
                                    let _permit = permit;
                                    let resp =
                                        handle_relayed_envelope_with_router(st, router, env).await;
                                    if let Ok(encoded) = serde_json::to_string(&resp) {
                                        let _ = reply_tx.send(encoded).await;
                                    }
                                });
                            }
                            Err(_) => {
                                let overloaded = RelayDaemonResponse {
                                    kind: "relay_resp".to_string(),
                                    req_id: env.req_id,
                                    node_id: state.identity.node_id.clone(),
                                    sealed_b64: String::new(),
                                    signature_hex: String::new(),
                                    error: Some("daemon_overloaded".to_string()),
                                };
                                if let Ok(encoded) = serde_json::to_string(&overloaded) {
                                    let _ = tx.try_send(encoded);
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// Built-in Self-Hosted Zero-Knowledge Relay Server (`kira-daemon relay`)
// ============================================================================

struct RelayServerState {
    /// Active bound daemon outbound WebSocket senders keyed by `node_id`.
    nodes: Mutex<HashMap<String, mpsc::Sender<String>>>,
    /// In-flight client requests awaiting daemon response keyed by `(node_id, req_id)`.
    pending: Mutex<HashMap<(String, String), oneshot::Sender<RelayDaemonResponse>>>,
}

impl RelayServerState {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            nodes: Mutex::new(HashMap::new()),
            pending: Mutex::new(HashMap::new()),
        })
    }
}

pub fn build_relay_router() -> Router {
    let state = RelayServerState::new();
    Router::new()
        .route("/health", get(relay_health))
        .route("/v1/status/{node_id}", get(relay_node_status))
        .route("/v1/node/{node_id}", get(relay_node_ws_upgrade))
        .route("/v1/relay/{node_id}", post(relay_client_post))
        .with_state(state)
}

pub async fn serve_relay(bind_addr: SocketAddr) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    let router = build_relay_router();
    tracing::info!(bind = %bind_addr, "kira-daemon self-hosted zero-knowledge relay listening (kira-link-v1)");
    let listener = tokio::net::TcpListener::bind(bind_addr).await?;
    axum::serve(listener, router).await?;
    Ok(())
}

async fn relay_health() -> impl IntoResponse {
    Json(json!({ "status": "ok", "protocol": "kira-link-v1" }))
}

async fn relay_node_status(
    State(state): State<Arc<RelayServerState>>,
    Path(node_id): Path<String>,
) -> impl IntoResponse {
    let online = state.nodes.lock().await.contains_key(&node_id);
    Json(json!({ "nodeId": node_id, "online": online }))
}

async fn relay_node_ws_upgrade(
    State(state): State<Arc<RelayServerState>>,
    Path(node_id): Path<String>,
    ws: WebSocketUpgrade,
) -> Response {
    if !is_valid_node_id(&node_id) {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": "invalid_node_id" }))).into_response();
    }
    ws.on_upgrade(move |socket| handle_relay_daemon_ws(state, node_id, socket))
}

async fn handle_relay_daemon_ws(state: Arc<RelayServerState>, node_id: String, mut socket: WebSocket) {
    let nonce = random_hex(32);
    let challenge = json!({ "type": "challenge", "nodeId": node_id, "nonce": nonce }).to_string();
    if socket.send(WsMessage::Text(challenge.into())).await.is_err() {
        return;
    }

    // Await Ed25519 bind proof within 15s.
    let reg_msg = match tokio::time::timeout(Duration::from_secs(15), socket.recv()).await {
        Ok(Some(Ok(WsMessage::Text(t)))) => t.to_string(),
        _ => return,
    };
    let Ok(val) = serde_json::from_str::<Value>(&reg_msg) else {
        return;
    };
    if val.get("type").and_then(Value::as_str) != Some("register") {
        return;
    }
    let reg_node = val.get("nodeId").and_then(Value::as_str).unwrap_or("");
    let pubkey_hex = val.get("hostPubkeyHex").and_then(Value::as_str).unwrap_or("");
    let reg_nonce = val.get("nonce").and_then(Value::as_str).unwrap_or("");
    let ts = val.get("timestampSecs").and_then(Value::as_i64).unwrap_or(0);
    let sig_hex = val.get("signatureHex").and_then(Value::as_str).unwrap_or("");

    let now = now_unix_secs();
    let derived_ok = hex::decode(pubkey_hex)
        .ok()
        .filter(|b| b.len() == 32)
        .map(|b| format!("node_{}", &hex::encode(Sha256::digest(&b))[..16]) == node_id)
        .unwrap_or(false);
    let bind_msg = relay_bind_sig_input(&node_id, &nonce, ts);
    let sig_ok = reg_node == node_id
        && reg_nonce == nonce
        && (now - ts).abs() <= RELAY_CLOCK_SKEW_SECS
        && derived_ok
        && verify_ed25519_hex(pubkey_hex, &bind_msg, sig_hex).is_ok();

    if !sig_ok {
        let _ = socket
            .send(WsMessage::Text(
                json!({ "type": "error", "code": "auth_failed" }).to_string().into(),
            ))
            .await;
        return;
    }

    let ack = json!({ "type": "registered", "nodeId": node_id, "protocol": "kira-link-v1" }).to_string();
    if socket.send(WsMessage::Text(ack.into())).await.is_err() {
        return;
    }

    let (tx, mut rx) = mpsc::channel::<String>(64);
    state.nodes.lock().await.insert(node_id.clone(), tx.clone());
    tracing::info!(node_id = %node_id, "daemon registered on self-hosted relay");

    let (mut ws_sink, mut ws_stream) = socket.split();
    let writer = tokio::spawn(async move {
        while let Some(msg) = rx.recv().await {
            if ws_sink.send(WsMessage::Text(msg.into())).await.is_err() {
                break;
            }
        }
    });

    let idle_timeout = Duration::from_secs(RELAY_IDLE_TIMEOUT_SECS);
    loop {
        let frame = match tokio::time::timeout(idle_timeout, ws_stream.next()).await {
            Ok(Some(Ok(f))) => f,
            Ok(Some(Err(_))) | Ok(None) => break,
            Err(_) => {
                tracing::warn!(node_id = %node_id, "daemon relay websocket idle timeout; closing");
                break;
            }
        };
        match frame {
            WsMessage::Text(text) => {
                let Ok(v) = serde_json::from_str::<Value>(&text) else {
                    continue;
                };
                match v.get("type").and_then(Value::as_str) {
                    Some("ping") => {
                        let _ = tx.try_send(json!({ "type": "pong" }).to_string());
                    }
                    Some("relay_resp") => {
                        if let Ok(resp) = serde_json::from_value::<RelayDaemonResponse>(v) {
                            if resp.node_id == node_id {
                                let key = (node_id.clone(), resp.req_id.clone());
                                if let Some(waiter) = state.pending.lock().await.remove(&key) {
                                    let _ = waiter.send(resp);
                                }
                            }
                        }
                    }
                    _ => {}
                }
            }
            WsMessage::Close(_) => break,
            _ => {}
        }
    }

    writer.abort();
    let mut nodes = state.nodes.lock().await;
    let is_current = nodes.get(&node_id).is_some_and(|cur| cur.same_channel(&tx));
    if is_current {
        nodes.remove(&node_id);
    }
    drop(nodes);
    if is_current {
        state.pending.lock().await.retain(|(nid, _), _| nid != &node_id);
    }
    tracing::info!(node_id = %node_id, "daemon disconnected from self-hosted relay");
}

async fn relay_client_post(
    State(state): State<Arc<RelayServerState>>,
    Path(node_id): Path<String>,
    req: Request<Body>,
) -> Response {
    if !is_valid_node_id(&node_id) {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": "invalid_node_id" }))).into_response();
    }
    let daemon_tx = match state.nodes.lock().await.get(&node_id).cloned() {
        Some(tx) => tx,
        None => {
            return (
                StatusCode::SERVICE_UNAVAILABLE,
                Json(json!({ "error": "daemon_offline", "nodeId": node_id })),
            )
                .into_response();
        }
    };
    let bytes = match to_bytes(req.into_body(), MAX_RELAY_BODY_BYTES).await {
        Ok(b) => b,
        Err(_) => {
            return (StatusCode::PAYLOAD_TOO_LARGE, Json(json!({ "error": "payload_too_large" })))
                .into_response();
        }
    };
    let env: RelayClientEnvelope = match serde_json::from_slice(&bytes) {
        Ok(e) => e,
        Err(_) => {
            return (StatusCode::BAD_REQUEST, Json(json!({ "error": "invalid_envelope" })))
                .into_response();
        }
    };
    if env.node_id != node_id || env.req_id.trim().is_empty() {
        return (StatusCode::BAD_REQUEST, Json(json!({ "error": "node_id_mismatch" }))).into_response();
    }

    let pending_key = (node_id.clone(), env.req_id.clone());
    let (resp_tx, resp_rx) = oneshot::channel();
    {
        let mut pending = state.pending.lock().await;
        if pending.contains_key(&pending_key) {
            return (
                StatusCode::CONFLICT,
                Json(json!({ "error": "duplicate_req_id" })),
            )
                .into_response();
        }
        if pending.len() >= MAX_RELAY_PENDING_REQUESTS {
            return (
                StatusCode::TOO_MANY_REQUESTS,
                Json(json!({ "error": "relay_overloaded" })),
            )
                .into_response();
        }
        pending.insert(pending_key.clone(), resp_tx);
    }
    let forward = json!({
        "type": "relay_req",
        "reqId": env.req_id,
        "nodeId": env.node_id,
        "deviceId": env.device_id,
        "devicePubkeyHex": env.device_pubkey_hex,
        "timestampSecs": env.timestamp_secs,
        "ephPubHex": env.eph_pub_hex,
        "sealedB64": env.sealed_b64,
        "signatureHex": env.signature_hex,
    })
    .to_string();

    if daemon_tx.send(forward).await.is_err() {
        state.pending.lock().await.remove(&pending_key);
        return (
            StatusCode::SERVICE_UNAVAILABLE,
            Json(json!({ "error": "daemon_disconnected" })),
        )
            .into_response();
    }

    match tokio::time::timeout(Duration::from_secs(RELAY_REQUEST_TIMEOUT_SECS), resp_rx).await {
        Ok(Ok(resp)) => Json(resp).into_response(),
        Ok(Err(_)) => (StatusCode::BAD_GATEWAY, Json(json!({ "error": "daemon_dropped" }))).into_response(),
        Err(_) => {
            state.pending.lock().await.remove(&pending_key);
            (StatusCode::GATEWAY_TIMEOUT, Json(json!({ "error": "relay_timeout" }))).into_response()
        }
    }
}

fn is_valid_node_id(id: &str) -> bool {
    id.len() == 21
        && id.starts_with("node_")
        && id[5..].bytes().all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::{DaemonConfig, DEFAULT_OLLAMA_URL};
    use crate::crypto::{DaemonVault, TlsMaterial};
    use crate::db::DaemonDb;

    #[tokio::test]
    async fn full_e2ee_roundtrip_over_self_hosted_relay_works_with_zero_plaintext() {
        // 1. Start built-in self-hosted relay on an ephemeral loopback port.
        let relay_listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let relay_addr = relay_listener.local_addr().unwrap();
        let relay_router = build_relay_router();
        let relay_task = tokio::spawn(async move {
            let _ = axum::serve(relay_listener, relay_router).await;
        });
        let relay_url = format!("http://{relay_addr}");

        // 2. Start kira-daemon AppState + outbound relay connector (zero inbound daemon port opened!).
        let tmp = tempfile::tempdir().unwrap();
        let identity = HostIdentity::load_or_generate(&tmp.path().join("host.key")).unwrap();
        let tls = TlsMaterial::load_or_generate(
            &tmp.path().join("c.pem"),
            &tmp.path().join("k.pem"),
            &identity.node_id,
            &["localhost".into()],
            true,
        )
        .unwrap();
        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked(identity.node_id.clone(), [7u8; 32]));
        let cfg = DaemonConfig {
            bind_addr: "127.0.0.1:0".parse().unwrap(),
            data_dir: tmp.path().to_path_buf(),
            label: "nat-dark-box".into(),
            enable_mdns: false,
            extra_sans: vec![],
            public_host: None,
            relay_url: Some(relay_url.clone()),
            behind_proxy: false,
            debug_logs_token: None,
            ollama_base_url: DEFAULT_OLLAMA_URL.into(),
            browser_proxy: None,
            release_pubkey_hex: None,
            db_encryption_key_hex: None,
        };
        let state = AppState::new(cfg, identity, tls, vault, db, None);
        let connector = spawn_outbound_relay_connector(state.clone(), relay_url.clone());

        // Wait until relay reports node online.
        let http = reqwest::Client::new();
        let mut online = false;
        for _ in 0..40 {
            if let Ok(r) = http
                .get(format!("{relay_url}/v1/status/{}", state.identity.node_id))
                .send()
                .await
            {
                if let Ok(v) = r.json::<Value>().await {
                    if v["online"] == json!(true) {
                        online = true;
                        break;
                    }
                }
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        assert!(online, "daemon should bind on relay");

        // 3. Client seals an E2EE GET /v1/host envelope and posts it to the relay.
        let client_id = HostIdentity::from_seed([9u8; 32]);
        let (env, resp_key) = seal_client_envelope(
            &state.identity.node_id,
            &state.identity.pubkey_hex,
            "dev_test_1",
            &client_id,
            "req_e2ee_1",
            &InnerHttpRequest {
                method: "GET".into(),
                path: "/v1/host".into(),
                headers: HashMap::new(),
                body: String::new(),
            },
        )
        .unwrap();

        let relay_resp: RelayDaemonResponse = http
            .post(format!("{relay_url}/v1/relay/{}", state.identity.node_id))
            .json(&env)
            .send()
            .await
            .unwrap()
            .json()
            .await
            .unwrap();
        assert!(relay_resp.error.is_none());

        // 4. Client verifies host Ed25519 signature & decrypts response!
        let resp_sealed = B64.decode(relay_resp.sealed_b64.as_bytes()).unwrap();
        let sig_msg = daemon_response_sig_input(&state.identity.node_id, "req_e2ee_1", &resp_sealed);
        verify_ed25519_hex(&state.identity.pubkey_hex, &sig_msg, &relay_resp.signature_hex).unwrap();
        let aad = link_aad(&state.identity.node_id, "req_e2ee_1");
        let plain = open_xchacha(&resp_key, &resp_sealed, &aad).unwrap();
        let inner: InnerHttpResponse = serde_json::from_slice(&plain).unwrap();
        assert_eq!(inner.status, 200);
        let dto: Value = serde_json::from_str(&inner.body).unwrap();
        assert_eq!(dto["nodeId"], json!(state.identity.node_id));
        assert_eq!(dto["label"], json!("nat-dark-box"));

        // 5. Replaying the exact same outer client envelope MUST be rejected by replay_guard!
        let replayed_resp: RelayDaemonResponse = http
            .post(format!("{relay_url}/v1/relay/{}", state.identity.node_id))
            .json(&env)
            .send()
            .await
            .unwrap()
            .json()
            .await
            .unwrap();
        assert_eq!(replayed_resp.error.as_deref(), Some("replay_detected"));

        connector.abort();
        relay_task.abort();
    }

    #[tokio::test]
    async fn relay_server_isolates_pending_by_node_id_and_rejects_duplicate_in_flight_req_id() {
        let state = RelayServerState::new();
        let node_a = "node_aaaaaaaaaaaaaaaa".to_string();
        let node_b = "node_bbbbbbbbbbbbbbbb".to_string();
        let (tx_a, mut rx_a) = mpsc::channel::<String>(8);
        let (tx_b, _rx_b) = mpsc::channel::<String>(8);
        state.nodes.lock().await.insert(node_a.clone(), tx_a);
        state.nodes.lock().await.insert(node_b.clone(), tx_b);

        let (wait_tx, _wait_rx) = oneshot::channel();
        state
            .pending
            .lock()
            .await
            .insert((node_a.clone(), "same_req_1".to_string()), wait_tx);

        let router = Router::new()
            .route("/v1/relay/{node_id}", post(relay_client_post))
            .with_state(state.clone());

        let env_dup = RelayClientEnvelope {
            req_id: "same_req_1".into(),
            node_id: node_a.clone(),
            device_id: "dev1".into(),
            device_pubkey_hex: "00".repeat(32),
            timestamp_secs: now_unix_secs(),
            eph_pub_hex: "11".repeat(32),
            sealed_b64: "AAAA".into(),
            signature_hex: "22".repeat(64),
        };
        let dup_resp = router
            .clone()
            .oneshot(
                Request::builder()
                    .method("POST")
                    .uri(format!("/v1/relay/{node_a}"))
                    .header("content-type", "application/json")
                    .body(Body::from(serde_json::to_string(&env_dup).unwrap()))
                    .unwrap(),
            )
            .await
            .unwrap();
        assert_eq!(dup_resp.status(), StatusCode::CONFLICT);
        assert!(rx_a.try_recv().is_err(), "duplicate req_id must not be forwarded");

        // Same req_id on a DIFFERENT node_b is isolated and allowed to insert into pending.
        let (wait_b_tx, _wait_b_rx) = oneshot::channel();
        state
            .pending
            .lock()
            .await
            .insert((node_b.clone(), "same_req_1".to_string()), wait_b_tx);
        assert_eq!(state.pending.lock().await.len(), 2);
    }
}
