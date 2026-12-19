use async_trait::async_trait;
use serde_json::Value;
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
