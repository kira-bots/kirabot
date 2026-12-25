use async_trait::async_trait;
use kira_cdp::launcher::discover_chrome_binary;
use kira_cdp::session::{BrowserService, BrowserServiceError};
use serde_json::Value;
use std::sync::Arc;
use thiserror::Error;

/// Error returned by a plugged-in daemon browser handler (Track D `kira-cdp`).
#[derive(Debug, Error)]
pub enum BrowserHookError {
    #[error("browser capability not enabled on this daemon")]
    Unsupported,
    #[error("invalid browser request: {0}")]
    InvalidRequest(String),
    #[error("browser execution failed: {0}")]
    Execution(String),
}

/// Clean integration seam allowing Track D (`kira-cdp` server browser) to plug directly into
/// `kira-daemon`'s `/v1/rpc` (`browser.*` namespace) and `/v1/ws` binary frame router without
/// modifying `server.rs`.
#[async_trait]
pub trait DaemonBrowserHandler: Send + Sync {
    /// Additional capability tokens advertised in `/v1/host` (e.g. `browser.cdp`, `browser.screencast`).
    fn capabilities(&self) -> Vec<String>;

    /// Returns true if this handler owns the given JSON-RPC method (default: `browser.*` prefix).
    fn handles_rpc_method(&self, method: &str) -> bool {
        method.starts_with("browser.")
    }

    /// Handles a JSON-RPC call in the `browser.*` namespace.
    async fn handle_rpc(&self, method: &str, params: Value) -> Result<Value, BrowserHookError>;

    /// Handles an incoming binary WebSocket frame (e.g., interactive viewport input or CDP binary stream).
    /// Returns `Ok(Some(bytes))` to send a binary reply frame back to the client.
    async fn handle_ws_binary(
        &self,
        session_id: &str,
        frame: Vec<u8>,
    ) -> Result<Option<Vec<u8>>, BrowserHookError>;

    /// Gracefully hibernates and seals all active browser sessions prior to shutdown or OTA exec.
    async fn shutdown_all(&self) {}
}

/// Default no-op browser handler shipped when Track D (`kira-cdp`) is not mounted.
#[derive(Debug, Default)]
pub struct NoopBrowserHandler;

#[async_trait]
impl DaemonBrowserHandler for NoopBrowserHandler {
    fn capabilities(&self) -> Vec<String> {
        Vec::new()
    }

    async fn handle_rpc(&self, _method: &str, _params: Value) -> Result<Value, BrowserHookError> {
        Err(BrowserHookError::Unsupported)
    }

    async fn handle_ws_binary(
        &self,
        _session_id: &str,
        _frame: Vec<u8>,
    ) -> Result<Option<Vec<u8>>, BrowserHookError> {
        Err(BrowserHookError::Unsupported)
    }
}

/// Live Tier 2 `kira-cdp` browser handler mounted directly into `kira-daemon`.
pub struct KiraCdpBrowserHandler {
    service: Arc<BrowserService>,
}

impl KiraCdpBrowserHandler {
    pub fn new(service: Arc<BrowserService>) -> Self {
        Self { service }
    }
}

#[async_trait]
impl DaemonBrowserHandler for KiraCdpBrowserHandler {
    fn capabilities(&self) -> Vec<String> {
        if discover_chrome_binary(None).is_some() {
            vec![
                "browser.cdp".to_string(),
                "browser.hitl".to_string(),
                "browser.screencast".to_string(),
            ]
        } else {
            Vec::new()
        }
    }

    async fn handle_rpc(&self, method: &str, params: Value) -> Result<Value, BrowserHookError> {
        if method != "browser.close"
            && method != "browser.clear_profile"
            && discover_chrome_binary(None).is_none()
        {
            return Err(BrowserHookError::Unsupported);
        }
        self.service
            .handle_rpc(method, params)
            .await
            .map_err(|err| match err {
                BrowserServiceError::InvalidParams(msg)
                | BrowserServiceError::UnknownMethod(msg) => BrowserHookError::InvalidRequest(msg),
                other => BrowserHookError::Execution(other.to_string()),
            })
    }

    async fn handle_ws_binary(
        &self,
        _session_id: &str,
        frame: Vec<u8>,
    ) -> Result<Option<Vec<u8>>, BrowserHookError> {
        // Optional binary JSON envelope dispatch for low-latency takeover input frames.
        let req: Value = serde_json::from_slice(&frame)
            .map_err(|e| BrowserHookError::InvalidRequest(format!("invalid binary frame JSON: {e}")))?;
        let method = req
            .get("method")
            .and_then(Value::as_str)
            .ok_or_else(|| BrowserHookError::InvalidRequest("missing 'method'".into()))?;
        let params = req.get("params").cloned().unwrap_or(Value::Null);
        let result = self.handle_rpc(method, params).await?;
        let encoded = serde_json::to_vec(&result)
            .map_err(|e| BrowserHookError::Execution(e.to_string()))?;
        Ok(Some(encoded))
    }

    async fn shutdown_all(&self) {
        self.service.hibernate_all_sessions().await;
    }
}
