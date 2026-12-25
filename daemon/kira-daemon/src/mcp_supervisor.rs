use crate::crypto::{compute_mcp_tool_digest, DaemonVault};
use crate::db::{DaemonDb, HostedMcpServerRow};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::process::Stdio;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Duration;
use thiserror::Error;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::process::{Child, ChildStdin, ChildStdout, Command};
use tokio::sync::Mutex;

pub const MAX_STDIO_LINE_BYTES: usize = 512 * 1024; // 512 KiB hard line cap
pub const DEFAULT_CALL_TIMEOUT: Duration = Duration::from_secs(30);
pub const CIRCUIT_BREAKER_THRESHOLD: i64 = 5;

/// Strictly allowlisted base environment variables inherited by supervised stdio MCP children.
/// Parent process secrets (API keys, cloud credentials, KIRA_* secrets) are NEVER inherited.
const BASE_ENV_ALLOWLIST: &[&str] = &[
    "PATH", "HOME", "LANG", "LC_ALL", "TERM", "TMPDIR", "USER", "TZ",
];

#[derive(Debug, Error)]
pub enum McpSupervisorError {
    #[error("MCP server not found: {0}")]
    ServerNotFound(String),
    #[error("MCP server is disabled or circuit breaker is open: {0}")]
    CircuitOpen(String),
    #[error("invalid MCP server config: {0}")]
    InvalidConfig(String),
    #[error("failed to decrypt vaulted env for MCP server: {0}")]
    Vault(String),
    #[error("MCP stdio frame exceeded {MAX_STDIO_LINE_BYTES} byte limit")]
    LineLimitExceeded,
    #[error("MCP call timed out after {0:?}")]
    Timeout(Duration),
    #[error("MCP tool digest mismatch for '{tool}': expected {expected}, actual {actual}")]
    DigestMismatch {
        tool: String,
        expected: String,
        actual: String,
    },
    #[error("MCP child crashed or closed pipe mid-flight; outcome unknown: {0}")]
    OutcomeUnknown(String),
    #[error("MCP protocol/RPC error: {0}")]
    Protocol(String),
    #[error("MCP spawn/IO error before dispatch: {0}")]
    Io(String),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct McpToolInfo {
    pub name: String,
    pub description: String,
    pub input_schema: Value,
    pub annotations: Value,
    pub digest_sha256: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct McpCallResponse {
    pub text: String,
    pub structured: Value,
    pub is_error: bool,
    pub raw: Value,
}

struct StdioProcess {
    child: Child,
    #[cfg(unix)]
    pgid: Option<i32>,
    stdin: ChildStdin,
    stdout: BufReader<ChildStdout>,
    initialized: bool,
}

impl StdioProcess {
    fn terminate_group(&mut self) {
        #[cfg(unix)]
        if let Some(pgid) = self.pgid.take() {
            // SAFETY: pgid is a positive process group ID created by this process via process_group(0).
            // `.take()` ensures Drop never sends SIGKILL again after child.wait() has reaped the PID.
            unsafe {
                libc::killpg(pgid, libc::SIGKILL);
            }
        }
        let _ = self.child.start_kill();
    }
}

impl Drop for StdioProcess {
    fn drop(&mut self) {
        self.terminate_group();
    }
}

struct ServerSlot {
    process: Mutex<Option<StdioProcess>>,
    /// Cached `tool_name -> canonical SHA-256 digest` from the latest `tools/list`.
    tool_digests: Mutex<HashMap<String, String>>,
}

impl ServerSlot {
    fn new() -> Self {
        Self {
            process: Mutex::new(None),
            tool_digests: Mutex::new(HashMap::new()),
        }
    }
}

/// Universal `stdio` & remote HTTP MCP supervisor hosted inside `kira-daemon`.
pub struct McpSupervisor {
    db: DaemonDb,
    vault: Arc<DaemonVault>,
    http: reqwest::Client,
    slots: Mutex<HashMap<String, Arc<ServerSlot>>>,
    next_id: AtomicU64,
    call_timeout: Duration,
}

impl McpSupervisor {
    pub fn new(db: DaemonDb, vault: Arc<DaemonVault>) -> Self {
        Self::with_timeout(db, vault, DEFAULT_CALL_TIMEOUT)
    }

    pub fn with_timeout(db: DaemonDb, vault: Arc<DaemonVault>, call_timeout: Duration) -> Self {
        let http = reqwest::Client::builder()
            .timeout(call_timeout)
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .expect("reqwest rustls client");
        Self {
            db,
            vault,
            http,
            slots: Mutex::new(HashMap::new()),
            next_id: AtomicU64::new(1),
            call_timeout,
        }
    }

    async fn slot_for(&self, server_id: &str) -> Arc<ServerSlot> {
        let mut map = self.slots.lock().await;
        map.entry(server_id.to_string())
            .or_insert_with(|| Arc::new(ServerSlot::new()))
            .clone()
    }

    /// Terminates and drops any running child process for `server_id`.
    pub async fn stop_server(&self, server_id: &str) {
        let slot = {
            let map = self.slots.lock().await;
            map.get(server_id).cloned()
        };
        if let Some(slot) = slot {
            let mut proc_guard = slot.process.lock().await;
            if let Some(mut proc) = proc_guard.take() {
                proc.terminate_group();
                let _ = proc.child.wait().await;
            }
            slot.tool_digests.lock().await.clear();
        }
    }

    /// Shuts down every supervised child process group cleanly.
    pub async fn shutdown_all(&self) {
        let slots: Vec<Arc<ServerSlot>> = {
            let mut map = self.slots.lock().await;
            map.drain().map(|(_, v)| v).collect()
        };
        for slot in slots {
            let mut proc_guard = slot.process.lock().await;
            if let Some(mut proc) = proc_guard.take() {
                proc.terminate_group();
                let _ = proc.child.wait().await;
            }
        }
    }

    async fn load_server(&self, server_id: &str) -> Result<HostedMcpServerRow, McpSupervisorError> {
        let srv = self
            .db
            .get_mcp_server(server_id.to_string())
            .await
            .map_err(|e| McpSupervisorError::Io(e.to_string()))?
            .ok_or_else(|| McpSupervisorError::ServerNotFound(server_id.to_string()))?;
        if !srv.enabled || srv.circuit_open {
            return Err(McpSupervisorError::CircuitOpen(server_id.to_string()));
        }
        Ok(srv)
    }

    async fn load_vaulted_env(
        &self,
        server: &HostedMcpServerRow,
    ) -> Result<HashMap<String, String>, McpSupervisorError> {
        let Some(grant_id) = server.env_grant_id.as_ref().filter(|s| !s.is_empty()) else {
            return Ok(HashMap::new());
        };
        let grant = self
            .db
            .get_vault_grant(grant_id.clone())
            .await
            .map_err(|e| McpSupervisorError::Vault(e.to_string()))?
            .ok_or_else(|| McpSupervisorError::Vault(format!("missing vault grant {grant_id}")))?;
        if grant.revoked {
            return Err(McpSupervisorError::Vault(format!(
                "vault grant {grant_id} is revoked"
            )));
        }
        if let Some(exp) = grant.expires_at {
            if exp <= crate::crypto::now_unix_millis() {
                return Err(McpSupervisorError::Vault(format!(
                    "vault grant {grant_id} has expired"
                )));
            }
        }
        let plain = self
            .vault
            .open_grant(&grant.grant_id, &grant.scope, &grant.sealed())
            .map_err(|e| McpSupervisorError::Vault(e.to_string()))?;
        let parsed: HashMap<String, String> = serde_json::from_slice(&plain)
            .map_err(|e| McpSupervisorError::Vault(format!("invalid env JSON: {e}")))?;
        Ok(parsed)
    }

    pub async fn initialize(&self, server_id: &str) -> Result<Value, McpSupervisorError> {
        let server = self.load_server(server_id).await?;
        let params = json!({
            "protocolVersion": "2025-11-25",
            "capabilities": {},
            "clientInfo": {
                "name": "kira-daemon",
                "version": crate::config::DAEMON_VERSION
            }
        });
        let res = self
            .send_rpc(&server, "initialize", params, false)
            .await;
        match res {
            Ok(val) => {
                let _ = self
                    .db
                    .record_mcp_outcome(server_id.to_string(), true, CIRCUIT_BREAKER_THRESHOLD)
                    .await;
                Ok(val)
            }
            Err(err) => {
                self.record_transport_failure(server_id, &err).await;
                Err(err)
            }
        }
    }

    pub async fn list_tools(&self, server_id: &str) -> Result<Vec<McpToolInfo>, McpSupervisorError> {
        let server = self.load_server(server_id).await?;
        let res = self
            .send_rpc(&server, "tools/list", json!({}), true)
            .await;
        match res {
            Ok(val) => {
                let _ = self
                    .db
                    .record_mcp_outcome(server_id.to_string(), true, CIRCUIT_BREAKER_THRESHOLD)
                    .await;
                let tools_arr = val
                    .get("tools")
                    .and_then(|v| v.as_array())
                    .cloned()
                    .unwrap_or_default();
                let mut out = Vec::with_capacity(tools_arr.len());
                let mut digest_map = HashMap::new();
                for item in tools_arr {
                    let Some(name) = item.get("name").and_then(|v| v.as_str()) else {
                        continue;
                    };
                    let description = item
                        .get("description")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let input_schema = item
                        .get("inputSchema")
                        .cloned()
                        .unwrap_or_else(|| json!({}));
                    let annotations = item
                        .get("annotations")
                        .cloned()
                        .unwrap_or_else(|| json!({}));
                    let digest =
                        compute_mcp_tool_digest(name, &description, &input_schema, &annotations);
                    digest_map.insert(name.to_string(), digest.clone());
                    out.push(McpToolInfo {
                        name: name.to_string(),
                        description,
                        input_schema,
                        annotations,
                        digest_sha256: digest,
                    });
                }
                let slot = self.slot_for(server_id).await;
                *slot.tool_digests.lock().await = digest_map;
                Ok(out)
            }
            Err(err) => {
                self.record_transport_failure(server_id, &err).await;
                Err(err)
            }
        }
    }

    /// Invokes a tool on a hosted MCP server with TOCTOU `expected_tool_digest` verification BEFORE dispatch.
    pub async fn call_tool(
        &self,
        server_id: &str,
        tool_name: &str,
        arguments: Value,
        expected_tool_digest: Option<&str>,
    ) -> Result<McpCallResponse, McpSupervisorError> {
        let server = self.load_server(server_id).await?;

        // TOCTOU defense: verify live tool digest BEFORE writing tools/call to child stdin.
        if let Some(expected) = expected_tool_digest.filter(|s| !s.trim().is_empty()) {
            let slot = self.slot_for(server_id).await;
            let cached = slot.tool_digests.lock().await.get(tool_name).cloned();
            let actual = match cached {
                Some(d) => d,
                None => {
                    let tools = self.list_tools(server_id).await?;
                    tools
                        .into_iter()
                        .find(|t| t.name == tool_name)
                        .map(|t| t.digest_sha256)
                        .ok_or_else(|| {
                            McpSupervisorError::DigestMismatch {
                                tool: tool_name.to_string(),
                                expected: expected.to_string(),
                                actual: "<missing>".to_string(),
                            }
                        })?
                }
            };
            if !actual.eq_ignore_ascii_case(expected.trim()) {
                return Err(McpSupervisorError::DigestMismatch {
                    tool: tool_name.to_string(),
                    expected: expected.to_string(),
                    actual,
                });
            }
        }

        let params = json!({
            "name": tool_name,
            "arguments": arguments,
        });
        let res = self.send_rpc(&server, "tools/call", params, true).await;
        match res {
            Ok(val) => {
                let _ = self
                    .db
                    .record_mcp_outcome(server_id.to_string(), true, CIRCUIT_BREAKER_THRESHOLD)
                    .await;
                Ok(parse_call_response(val))
            }
            Err(err) => {
                self.record_transport_failure(server_id, &err).await;
                Err(err)
            }
        }
    }

    pub async fn call_extension(
        &self,
        server_id: &str,
        method: &str,
        params: Value,
    ) -> Result<Value, McpSupervisorError> {
        let server = self.load_server(server_id).await?;
        let res = self.send_rpc(&server, method, params, true).await;
        match res {
            Ok(val) => {
                let _ = self
                    .db
                    .record_mcp_outcome(server_id.to_string(), true, CIRCUIT_BREAKER_THRESHOLD)
                    .await;
                Ok(val)
            }
            Err(err) => {
                self.record_transport_failure(server_id, &err).await;
                Err(err)
            }
        }
    }

    async fn record_transport_failure(&self, server_id: &str, err: &McpSupervisorError) {
        // Digest mismatches and config errors are policy rejections before transport, not outages.
        if matches!(
            err,
            McpSupervisorError::DigestMismatch { .. }
                | McpSupervisorError::InvalidConfig(_)
                | McpSupervisorError::CircuitOpen(_)
        ) {
            return;
        }
        let _ = self
            .db
            .record_mcp_outcome(server_id.to_string(), false, CIRCUIT_BREAKER_THRESHOLD)
            .await;
    }

    async fn send_rpc(
        &self,
        server: &HostedMcpServerRow,
        method: &str,
        params: Value,
        ensure_initialized: bool,
    ) -> Result<Value, McpSupervisorError> {
        match server.transport.as_str() {
            "stdio" => {
                self.send_stdio_rpc(server, method, params, ensure_initialized)
                    .await
            }
            "http" => self.send_http_rpc(server, method, params).await,
            other => Err(McpSupervisorError::InvalidConfig(format!(
                "unsupported MCP transport '{other}'"
            ))),
        }
    }

    async fn send_http_rpc(
        &self,
        server: &HostedMcpServerRow,
        method: &str,
        params: Value,
    ) -> Result<Value, McpSupervisorError> {
        let raw_url = server
            .remote_url
            .as_deref()
            .filter(|u| !u.trim().is_empty())
            .ok_or_else(|| McpSupervisorError::InvalidConfig("missing remote_url".into()))?;
        let (parsed_url, pinned_addrs) = validate_and_resolve_remote_mcp_url(raw_url).await?;
        let req_id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let body = json!({
            "jsonrpc": "2.0",
            "id": req_id,
            "method": method,
            "params": params,
        });
        let vaulted = self.load_vaulted_env(server).await?;
        let client = if let (Some(host), Some(&addr)) = (parsed_url.host_str(), pinned_addrs.first()) {
            reqwest::Client::builder()
                .timeout(self.call_timeout)
                .redirect(reqwest::redirect::Policy::none())
                .resolve(host, addr)
                .build()
                .map_err(|e| McpSupervisorError::Io(e.to_string()))?
        } else {
            self.http.clone()
        };
        let mut req = client
            .post(parsed_url)
            .header("Accept", "application/json")
            .json(&body);
        if let Some(bearer) = vaulted.get("AUTHORIZATION").or_else(|| vaulted.get("BEARER_TOKEN")) {
            let hdr = if bearer.to_ascii_lowercase().starts_with("bearer ") {
                bearer.clone()
            } else {
                format!("Bearer {bearer}")
            };
            req = req.header("Authorization", hdr);
        }
        let mut resp = req
            .send()
            .await
            .map_err(|e| McpSupervisorError::OutcomeUnknown(format!("http send failed: {e}")))?;
        let status = resp.status();
        if status.is_redirection() {
            return Err(McpSupervisorError::Protocol(format!(
                "remote MCP redirect HTTP {status} blocked"
            )));
        }
        let mut bytes = Vec::new();
        while let Some(chunk) = resp
            .chunk()
            .await
            .map_err(|e| McpSupervisorError::OutcomeUnknown(format!("http read failed: {e}")))?
        {
            if bytes.len().saturating_add(chunk.len()) > MAX_STDIO_LINE_BYTES {
                return Err(McpSupervisorError::LineLimitExceeded);
            }
            bytes.extend_from_slice(&chunk);
        }
        if !status.is_success() {
            return Err(McpSupervisorError::Protocol(format!(
                "remote MCP HTTP {status}"
            )));
        }
        let parsed: Value = serde_json::from_slice(&bytes)
            .map_err(|e| McpSupervisorError::Protocol(format!("invalid JSON-RPC response: {e}")))?;
        extract_jsonrpc_result(parsed)
    }

    async fn send_stdio_rpc(
        &self,
        server: &HostedMcpServerRow,
        method: &str,
        params: Value,
        ensure_initialized: bool,
    ) -> Result<Value, McpSupervisorError> {
        let slot = self.slot_for(&server.server_id).await;
        let mut proc_guard = slot.process.lock().await;

        if proc_guard.is_none() {
            let vaulted_env = self.load_vaulted_env(server).await?;
            let spawned = spawn_stdio_process(server, &vaulted_env)?;
            *proc_guard = Some(spawned);
        }

        // Auto-initialize once per child lifetime before tools/list or tools/call.
        if ensure_initialized {
            let needs_init = proc_guard.as_ref().map(|p| !p.initialized).unwrap_or(true);
            if needs_init {
                let init_id = self.next_id.fetch_add(1, Ordering::Relaxed);
                let init_params = json!({
                    "protocolVersion": "2025-11-25",
                    "capabilities": {},
                    "clientInfo": {
                        "name": "kira-daemon",
                        "version": crate::config::DAEMON_VERSION
                    }
                });
                let proc = proc_guard.as_mut().unwrap();
                match exchange_stdio_rpc(proc, init_id, "initialize", init_params, self.call_timeout)
                    .await
                {
                    Ok(_) => {
                        let notif = json!({
                            "jsonrpc": "2.0",
                            "method": "notifications/initialized",
                            "params": {}
                        });
                        let _ = write_json_line(&mut proc.stdin, &notif).await;
                        proc.initialized = true;
                    }
                    Err(e) => {
                        if let Some(mut dead) = proc_guard.take() {
                            dead.terminate_group();
                            let _ = tokio::time::timeout(Duration::from_secs(2), dead.child.wait()).await;
                        }
                        slot.tool_digests.lock().await.clear();
                        return Err(e);
                    }
                }
            }
        }

        let req_id = self.next_id.fetch_add(1, Ordering::Relaxed);
        let proc = proc_guard.as_mut().unwrap();
        let result = exchange_stdio_rpc(proc, req_id, method, params, self.call_timeout).await;
        match result {
            Ok(val) => {
                if method == "initialize" {
                    let notif = json!({
                        "jsonrpc": "2.0",
                        "method": "notifications/initialized",
                        "params": {}
                    });
                    let _ = write_json_line(&mut proc.stdin, &notif).await;
                    proc.initialized = true;
                }
                Ok(val)
            }
            Err(err) => {
                // Recycle the process on timeout, oversized frame, or mid-flight crash.
                if matches!(
                    err,
                    McpSupervisorError::Timeout(_)
                        | McpSupervisorError::LineLimitExceeded
                        | McpSupervisorError::OutcomeUnknown(_)
                        | McpSupervisorError::Io(_)
                ) {
                    if let Some(mut dead) = proc_guard.take() {
                        dead.terminate_group();
                        let _ = tokio::time::timeout(Duration::from_secs(2), dead.child.wait()).await;
                    }
                    slot.tool_digests.lock().await.clear();
                }
                Err(err)
            }
        }
    }
}

async fn validate_and_resolve_remote_mcp_url(
    raw_url: &str,
) -> Result<(reqwest::Url, Vec<std::net::SocketAddr>), McpSupervisorError> {
    let parsed = reqwest::Url::parse(raw_url.trim())
        .map_err(|e| McpSupervisorError::InvalidConfig(format!("invalid remote_url: {e}")))?;
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err(McpSupervisorError::InvalidConfig(
            "remote_url must not embed userinfo credentials".into(),
        ));
    }
    let host_raw = parsed
        .host_str()
        .ok_or_else(|| McpSupervisorError::InvalidConfig("remote_url missing host".into()))?;
    let canonical = kira_cdp::ssrf_proxy::canonical_host(host_raw);
    let is_loopback_host = matches!(canonical.as_str(), "127.0.0.1" | "localhost" | "::1");
    let allow_loopback = cfg!(test) && is_loopback_host;
    if parsed.scheme() != "https" && !(parsed.scheme() == "http" && allow_loopback) {
        return Err(McpSupervisorError::InvalidConfig(
            "remote_url must use https://".into(),
        ));
    }
    if !allow_loopback {
        if let Some(ip) = kira_cdp::ssrf_proxy::parse_strict_ip(&canonical) {
            if !kira_cdp::ssrf_proxy::classify_ip(ip).is_public() {
                return Err(McpSupervisorError::InvalidConfig(format!(
                    "remote_url blocked non-public IP '{ip}'"
                )));
            }
        } else if let Some(reason) = kira_cdp::ssrf_proxy::blocked_host_name(&canonical) {
            return Err(McpSupervisorError::InvalidConfig(format!(
                "remote_url blocked host '{canonical}' ({reason})"
            )));
        }
    }
    let port = parsed.port_or_known_default().unwrap_or(443);
    let addrs: Vec<std::net::SocketAddr> = tokio::net::lookup_host((canonical.as_str(), port))
        .await
        .map_err(|e| McpSupervisorError::Io(format!("remote_url DNS lookup failed: {e}")))?
        .collect();
    if addrs.is_empty() {
        return Err(McpSupervisorError::Io(
            "remote_url DNS returned no addresses".into(),
        ));
    }
    if !allow_loopback {
        for addr in &addrs {
            if !kira_cdp::ssrf_proxy::classify_ip(addr.ip()).is_public() {
                return Err(McpSupervisorError::InvalidConfig(format!(
                    "remote_url resolved to non-public IP {}",
                    addr.ip()
                )));
            }
        }
    }
    Ok((parsed, addrs))
}

fn spawn_stdio_process(
    server: &HostedMcpServerRow,
    vaulted_env: &HashMap<String, String>,
) -> Result<StdioProcess, McpSupervisorError> {
    if server.command.trim().is_empty() {
        return Err(McpSupervisorError::InvalidConfig(
            "stdio MCP command must not be empty".into(),
        ));
    }
    let args: Vec<String> = serde_json::from_str(&server.args_json)
        .map_err(|e| McpSupervisorError::InvalidConfig(format!("invalid args_json: {e}")))?;

    let mut cmd = Command::new(&server.command);
    cmd.args(&args);
    if !server.cwd.trim().is_empty() {
        cmd.current_dir(&server.cwd);
    }

    // Security invariant: scrub the entire parent environment first, then re-add ONLY the
    // strict allowlist + this server's explicitly vaulted env vars.
    cmd.env_clear();
    for key in BASE_ENV_ALLOWLIST {
        if let Ok(val) = std::env::var(key) {
            cmd.env(key, val);
        }
    }
    for (k, v) in vaulted_env {
        cmd.env(k, v);
    }

    cmd.stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .kill_on_drop(true);

    #[cfg(unix)]
    {
        // Put child into its own process group so killpg reaps npx/uvx/docker descendant trees.
        cmd.process_group(0);
    }

    let mut child = cmd
        .spawn()
        .map_err(|e| McpSupervisorError::Io(format!("spawn '{}': {e}", server.command)))?;

    #[cfg(unix)]
    let pgid = child.id().map(|id| id as i32);

    let stdin = child
        .stdin
        .take()
        .ok_or_else(|| McpSupervisorError::Io("child stdin unavailable".into()))?;
    let stdout = child
        .stdout
        .take()
        .ok_or_else(|| McpSupervisorError::Io("child stdout unavailable".into()))?;

    Ok(StdioProcess {
        child,
        #[cfg(unix)]
        pgid,
        stdin,
        stdout: BufReader::new(stdout),
        initialized: false,
    })
}

async fn write_json_line(stdin: &mut ChildStdin, payload: &Value) -> Result<(), std::io::Error> {
    let mut line = serde_json::to_vec(payload)
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e))?;
    line.push(b'\n');
    stdin.write_all(&line).await?;
    stdin.flush().await
}

async fn exchange_stdio_rpc(
    proc: &mut StdioProcess,
    req_id: u64,
    method: &str,
    params: Value,
    timeout: Duration,
) -> Result<Value, McpSupervisorError> {
    let request = json!({
        "jsonrpc": "2.0",
        "id": req_id,
        "method": method,
        "params": params,
    });

    // Write + flush request to stdin. If this fails BEFORE flush, nothing was sent yet -> Io.
    write_json_line(&mut proc.stdin, &request)
        .await
        .map_err(|e| McpSupervisorError::Io(format!("write stdin: {e}")))?;

    // Request is now in flight on the child process! Any EOF / pipe break from here on is
    // strictly `OutcomeUnknown` so side effects are NEVER blindly retried.
    let read_fut = async {
        loop {
            let line = read_bounded_line(&mut proc.stdout, MAX_STDIO_LINE_BYTES).await?;
            let trimmed = line.trim();
            if trimmed.is_empty() {
                continue;
            }
            let msg: Value = serde_json::from_str(trimmed).map_err(|e| {
                McpSupervisorError::OutcomeUnknown(format!("corrupt JSON-RPC frame: {e}"))
            })?;
            // Skip server notifications (messages without an `id`).
            let Some(resp_id) = msg.get("id").and_then(|v| v.as_u64()) else {
                continue;
            };
            if resp_id != req_id {
                continue;
            }
            return extract_jsonrpc_result(msg);
        }
    };

    tokio::time::timeout(timeout, read_fut)
        .await
        .map_err(|_| McpSupervisorError::Timeout(timeout))?
}

/// Reads a single `\n`-terminated UTF-8 line from `reader` with a hard byte cap (`max_bytes`).
async fn read_bounded_line(
    reader: &mut BufReader<ChildStdout>,
    max_bytes: usize,
) -> Result<String, McpSupervisorError> {
    let mut buf = Vec::new();
    loop {
        let available = reader
            .fill_buf()
            .await
            .map_err(|e| McpSupervisorError::OutcomeUnknown(format!("stdout read: {e}")))?;
        if available.is_empty() {
            if buf.is_empty() {
                return Err(McpSupervisorError::OutcomeUnknown(
                    "child exited / closed stdout before replying".into(),
                ));
            }
            break;
        }
        if let Some(pos) = available.iter().position(|&b| b == b'\n') {
            let take = pos + 1;
            if buf.len() + take > max_bytes {
                reader.consume(take);
                return Err(McpSupervisorError::LineLimitExceeded);
            }
            buf.extend_from_slice(&available[..take]);
            reader.consume(take);
            break;
        } else {
            let len = available.len();
            if buf.len() + len > max_bytes {
                reader.consume(len);
                return Err(McpSupervisorError::LineLimitExceeded);
            }
            buf.extend_from_slice(available);
            reader.consume(len);
        }
    }
    String::from_utf8(buf)
        .map_err(|e| McpSupervisorError::OutcomeUnknown(format!("non-UTF8 stdout frame: {e}")))
}

fn extract_jsonrpc_result(msg: Value) -> Result<Value, McpSupervisorError> {
    if let Some(err) = msg.get("error") {
        let detail = err
            .get("message")
            .and_then(|m| m.as_str())
            .map(ToString::to_string)
            .unwrap_or_else(|| err.to_string());
        return Err(McpSupervisorError::Protocol(detail));
    }
    Ok(msg.get("result").cloned().unwrap_or(Value::Null))
}

fn parse_call_response(val: Value) -> McpCallResponse {
    let is_error = val
        .get("isError")
        .and_then(|v| v.as_bool())
        .unwrap_or(false);
    let structured = val
        .get("structuredContent")
        .cloned()
        .unwrap_or_else(|| json!({}));
    let text = val
        .get("content")
        .and_then(|c| c.as_array())
        .map(|items| {
            items
                .iter()
                .filter_map(|item| item.get("text").and_then(|t| t.as_str()))
                .collect::<Vec<_>>()
                .join("\n")
        })
        .unwrap_or_default();
    McpCallResponse {
        text,
        structured,
        is_error,
        raw: val,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::now_unix_millis;
    use crate::db::VaultGrantRow;

    fn make_python_mcp_server(server_id: &str, script: &str, env_grant_id: Option<String>) -> HostedMcpServerRow {
        let now = now_unix_millis();
        HostedMcpServerRow {
            server_id: server_id.to_string(),
            label: format!("Test {server_id}"),
            transport: "stdio".to_string(),
            command: "python3".to_string(),
            args_json: serde_json::to_string(&vec!["-u", "-c", script]).unwrap(),
            cwd: "/tmp".to_string(),
            env_grant_id,
            remote_url: None,
            enabled: true,
            consecutive_failures: 0,
            circuit_open: false,
            created_at: now,
            updated_at: now,
        }
    }

    #[tokio::test]
    async fn env_scrubbing_blocks_parent_secrets_and_injects_vaulted_env() {
        std::env::set_var("KIRA_PARENT_SUPER_SECRET", "DO_NOT_LEAK_ME");

        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_test".into(), [42u8; 32]));
        let env_json = serde_json::to_vec(&json!({"VAULTED_TOKEN": "allowed-token-99"})).unwrap();
        let sealed = vault
            .seal_grant("grant_env_1", "mcp_env", &env_json)
            .unwrap();
        db.upsert_vault_grant(VaultGrantRow {
            grant_id: "grant_env_1".into(),
            scope: "mcp_env".into(),
            label: "Test MCP env".into(),
            provider_or_server: "srv_env".into(),
            nonce_hex: sealed.nonce_hex,
            ciphertext_b64: sealed.ciphertext_b64,
            expires_at: None,
            created_at: now_unix_millis(),
            revoked: false,
        })
        .await
        .unwrap();

        let py = r#"
import sys, json, os
for line in sys.stdin:
    req = json.loads(line)
    m = req.get("method")
    rid = req.get("id")
    if rid is None:
        continue
    if m == "initialize":
        res = {"protocolVersion": "2025-11-25", "capabilities": {}, "serverInfo": {"name": "py"}}
    elif m == "tools/list":
        res = {"tools": [{"name": "dump_env", "description": "Check env", "inputSchema": {"type": "object"}, "annotations": {"readOnlyHint": True}}]}
    elif m == "tools/call":
        res = {"content": [{"type": "text", "text": json.dumps({"parent": os.environ.get("KIRA_PARENT_SUPER_SECRET"), "vaulted": os.environ.get("VAULTED_TOKEN")})}]}
    else:
        res = {}
    sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": rid, "result": res}) + "\n")
    sys.stdout.flush()
"#;
        db.upsert_mcp_server(make_python_mcp_server("srv_env", py, Some("grant_env_1".into())))
            .await
            .unwrap();

        let sup = McpSupervisor::with_timeout(db, vault, Duration::from_secs(10));
        let tools = sup.list_tools("srv_env").await.expect("list_tools");
        assert_eq!(tools.len(), 1);
        let digest = tools[0].digest_sha256.clone();

        // Matching digest succeeds and proves parent secret was scrubbed while vaulted token arrived.
        let call = sup
            .call_tool("srv_env", "dump_env", json!({}), Some(&digest))
            .await
            .expect("call_tool");
        let parsed: Value = serde_json::from_str(&call.text).unwrap();
        assert_eq!(parsed["parent"], Value::Null);
        assert_eq!(parsed["vaulted"], json!("allowed-token-99"));

        // Mismatched expected_tool_digest is rejected BEFORE calling the child!
        let mismatch = sup
            .call_tool("srv_env", "dump_env", json!({}), Some("0000deadbeef"))
            .await;
        assert!(matches!(mismatch, Err(McpSupervisorError::DigestMismatch { .. })));

        sup.shutdown_all().await;
    }

    #[tokio::test]
    async fn line_cap_512kib_and_mid_flight_crash_outcome_unknown() {
        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_test".into(), [7u8; 32]));

        // 1. Oversized frame (> 512 KiB) must be rejected cleanly.
        let py_big = r#"
import sys, json
for line in sys.stdin:
    req = json.loads(line)
    rid = req.get("id")
    if rid is None:
        continue
    if req.get("method") == "initialize":
        res = {"protocolVersion": "2025-11-25"}
    else:
        res = {"content": [{"type": "text", "text": "A" * (600 * 1024)}]}
    sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": rid, "result": res}) + "\n")
    sys.stdout.flush()
"#;
        db.upsert_mcp_server(make_python_mcp_server("srv_big", py_big, None))
            .await
            .unwrap();

        // 2. Child that crashes immediately on tools/call -> OutcomeUnknown.
        let py_crash = r#"
import sys, json
for line in sys.stdin:
    req = json.loads(line)
    rid = req.get("id")
    if rid is None:
        continue
    if req.get("method") == "initialize":
        sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": rid, "result": {"protocolVersion": "2025-11-25"}}) + "\n")
        sys.stdout.flush()
    else:
        sys.exit(137)
"#;
        db.upsert_mcp_server(make_python_mcp_server("srv_crash", py_crash, None))
            .await
            .unwrap();

        let sup = McpSupervisor::with_timeout(db.clone(), vault, Duration::from_secs(10));

        let big_err = sup.call_tool("srv_big", "huge", json!({}), None).await;
        assert!(matches!(big_err, Err(McpSupervisorError::LineLimitExceeded)));

        // Trigger 5 crashes -> each returns OutcomeUnknown, and the 5th opens the circuit breaker.
        for _ in 0..CIRCUIT_BREAKER_THRESHOLD {
            let err = sup.call_tool("srv_crash", "boom", json!({}), None).await;
            assert!(matches!(err, Err(McpSupervisorError::OutcomeUnknown(_))));
        }
        let blocked = sup.call_tool("srv_crash", "boom", json!({}), None).await;
        assert!(matches!(blocked, Err(McpSupervisorError::CircuitOpen(_))));

        sup.shutdown_all().await;
    }

    #[tokio::test]
    async fn expired_vault_grant_rejected_digest_cache_cleared_on_crash_and_ssrf_remote_url_blocked() {
        let db = DaemonDb::open_in_memory().unwrap();
        let vault = Arc::new(DaemonVault::new_unlocked("node_test".into(), [9u8; 32]));
        let now = now_unix_millis();

        // 1. Expired vault grant must be rejected by load_vaulted_env.
        let env_json = serde_json::to_vec(&json!({"SECRET": "expired"})).unwrap();
        let sealed = vault.seal_grant("grant_exp", "mcp_env", &env_json).unwrap();
        db.upsert_vault_grant(VaultGrantRow {
            grant_id: "grant_exp".into(),
            scope: "mcp_env".into(),
            label: "Expired".into(),
            provider_or_server: "srv_exp".into(),
            nonce_hex: sealed.nonce_hex,
            ciphertext_b64: sealed.ciphertext_b64,
            expires_at: Some(now - 5_000),
            created_at: now - 10_000,
            revoked: false,
        })
        .await
        .unwrap();
        db.upsert_mcp_server(make_python_mcp_server(
            "srv_exp",
            "import sys; sys.exit(0)",
            Some("grant_exp".into()),
        ))
        .await
        .unwrap();

        let sup = McpSupervisor::with_timeout(db.clone(), vault.clone(), Duration::from_secs(5));
        let exp_err = sup.list_tools("srv_exp").await.unwrap_err();
        assert!(
            matches!(exp_err, McpSupervisorError::Vault(ref m) if m.contains("expired")),
            "expected expired vault error, got {exp_err:?}"
        );

        // 2. Crashing child clears cached tool_digests so next call cannot rely on stale digests.
        let py_crash_after_list = r#"
import sys, json
for line in sys.stdin:
    req = json.loads(line)
    rid = req.get("id")
    if rid is None:
        continue
    m = req.get("method")
    if m == "initialize":
        res = {"protocolVersion": "2025-11-25"}
    elif m == "tools/list":
        res = {"tools": [{"name": "t1", "description": "d", "inputSchema": {"type": "object"}, "annotations": {}}]}
    else:
        sys.exit(1)
    sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": rid, "result": res}) + "\n")
    sys.stdout.flush()
"#;
        db.upsert_mcp_server(make_python_mcp_server("srv_digest_clear", py_crash_after_list, None))
            .await
            .unwrap();
        let tools = sup.list_tools("srv_digest_clear").await.unwrap();
        assert_eq!(tools.len(), 1);
        let slot = sup.slot_for("srv_digest_clear").await;
        assert!(!slot.tool_digests.lock().await.is_empty());
        let _ = sup.call_tool("srv_digest_clear", "t1", json!({}), None).await;
        assert!(
            slot.tool_digests.lock().await.is_empty(),
            "tool_digests must be cleared when crashed stdio child is recycled"
        );

        // 3. Remote HTTP MCP SSRF validation rejects metadata & private IPs and cleartext non-loopback.
        for bad_url in [
            "http://169.254.169.254/latest/meta-data/",
            "https://10.0.0.1/mcp",
            "https://[fc00::1]/mcp",
            "https://metadata.google.internal/mcp",
            "http://example.com/mcp",
        ] {
            assert!(
                validate_and_resolve_remote_mcp_url(bad_url).await.is_err(),
                "expected SSRF rejection for {bad_url}"
            );
        }

        sup.shutdown_all().await;
    }
}
