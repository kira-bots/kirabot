pub mod bootstrap;

use crate::bootstrap::{
    generate_bootstrap_script, parse_bootstrap_output, shell_quote, BootstrapOptions, PairingBundle,
};
use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use russh::client::{self, Config, Handle};
use russh::keys::{
    decode_secret_key, HashAlg, PrivateKeyWithHashAlg, PublicKey, PublicKeyOrCertificate,
};
use russh::ChannelMsg;
use serde::{Deserialize, Serialize};
use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;
use thiserror::Error;
use tokio::runtime::Runtime;
use zeroize::Zeroize;

#[derive(Debug, Error)]
pub enum SshBridgeError {
    #[error("invalid argument: {0}")]
    InvalidArg(String),
    #[error("SSH connection/transport error: {0}")]
    Transport(String),
    #[error("SSH host key mismatch: expected {expected}, server presented {actual}")]
    HostKeyMismatch { expected: String, actual: String },
    #[error("SSH authentication failed")]
    AuthFailed,
    #[error("SSH operation timed out")]
    Timeout,
    #[error("bootstrap error: {0}")]
    Bootstrap(#[from] bootstrap::BootstrapError),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HostKeyProbeResult {
    pub host: String,
    pub port: u16,
    pub algorithm: String,
    pub sha256_fingerprint: String,
    pub public_key_open_ssh: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SshConfig {
    pub host: String,
    #[serde(default = "default_ssh_port")]
    pub port: u16,
    pub username: String,
    #[serde(alias = "expected_host_key_sha256")]
    pub expected_host_key_sha256: String,
    #[serde(default)]
    pub password: Option<String>,
    #[serde(default, alias = "private_key_pem")]
    pub private_key_pem: Option<String>,
    #[serde(default, alias = "key_passphrase")]
    pub key_passphrase: Option<String>,
    #[serde(default = "default_timeout_secs", alias = "timeout_secs")]
    pub timeout_secs: u64,
}

impl Drop for SshConfig {
    fn drop(&mut self) {
        if let Some(p) = self.password.as_mut() {
            p.zeroize();
        }
        if let Some(k) = self.private_key_pem.as_mut() {
            k.zeroize();
        }
        if let Some(pp) = self.key_passphrase.as_mut() {
            pp.zeroize();
        }
    }
}

fn default_ssh_port() -> u16 {
    22
}

fn default_timeout_secs() -> u64 {
    60
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SshExecResult {
    pub exit_code: u32,
    pub stdout: String,
    pub stderr: String,
}

struct ProbeHandler {
    captured: Arc<Mutex<Option<(String, String, String)>>>,
}

fn extract_host_key_info(pk: &PublicKeyOrCertificate) -> (String, String, String) {
    match pk {
        PublicKeyOrCertificate::PublicKey { key, .. } => (
            key.algorithm().as_str().to_string(),
            key.fingerprint(HashAlg::Sha256).to_string(),
            key.to_openssh().unwrap_or_default(),
        ),
        PublicKeyOrCertificate::Certificate(cert) => {
            let key = PublicKey::from(cert.public_key().clone());
            (
                cert.algorithm().as_str().to_string(),
                key.fingerprint(HashAlg::Sha256).to_string(),
                key.to_openssh().unwrap_or_default(),
            )
        }
    }
}

impl client::Handler for ProbeHandler {
    type Error = russh::Error;

    async fn check_server_key(
        &mut self,
        server_public_key: &PublicKeyOrCertificate,
    ) -> Result<bool, Self::Error> {
        let info = extract_host_key_info(server_public_key);
        *self.captured.lock().unwrap() = Some(info);
        // Reject immediately after capturing host key — probe never proceeds to auth.
        Ok(false)
    }
}

struct PinnedHostHandler {
    expected_sha256: String,
    observed_mismatch: Arc<Mutex<Option<String>>>,
}

impl client::Handler for PinnedHostHandler {
    type Error = russh::Error;

    async fn check_server_key(
        &mut self,
        server_public_key: &PublicKeyOrCertificate,
    ) -> Result<bool, Self::Error> {
        let (_, fp, _) = extract_host_key_info(server_public_key);
        if normalize_fingerprint(&fp) == normalize_fingerprint(&self.expected_sha256) {
            Ok(true)
        } else {
            *self.observed_mismatch.lock().unwrap() = Some(fp);
            Ok(false)
        }
    }
}

pub fn normalize_fingerprint(fp: &str) -> String {
    let trimmed = fp.trim();
    let stripped = trimmed
        .strip_prefix("SHA256:")
        .or_else(|| trimmed.strip_prefix("sha256:"))
        .unwrap_or(trimmed);
    stripped.trim_end_matches('=').to_string()
}

/// Probes an SSH server's host key without authenticating (strict TOFU verification step).
pub async fn probe_hostkey(host: &str, port: u16) -> Result<HostKeyProbeResult, SshBridgeError> {
    if host.trim().is_empty() || port == 0 {
        return Err(SshBridgeError::InvalidArg("invalid host or port".into()));
    }
    let captured = Arc::new(Mutex::new(None));
    let handler = ProbeHandler {
        captured: captured.clone(),
    };
    let config = Arc::new(Config::default());
    let addr = format!("{}:{}", host.trim(), port);
    let _ = tokio::time::timeout(
        Duration::from_secs(15),
        client::connect(config, addr.as_str(), handler),
    )
    .await
    .map_err(|_| SshBridgeError::Timeout)?;

    let (algorithm, sha256_fingerprint, public_key_open_ssh) = captured
        .lock()
        .unwrap()
        .take()
        .ok_or_else(|| SshBridgeError::Transport("failed to obtain SSH server host key".into()))?;

    Ok(HostKeyProbeResult {
        host: host.trim().to_string(),
        port,
        algorithm,
        sha256_fingerprint,
        public_key_open_ssh,
    })
}

async fn connect_and_authenticate(
    cfg: &SshConfig,
) -> Result<Handle<PinnedHostHandler>, SshBridgeError> {
    if cfg.host.trim().is_empty() || cfg.username.trim().is_empty() {
        return Err(SshBridgeError::InvalidArg(
            "host and username are required".into(),
        ));
    }
    if cfg.expected_host_key_sha256.trim().is_empty() {
        return Err(SshBridgeError::InvalidArg(
            "expectedHostKeySha256 is required (TOFU pin)".into(),
        ));
    }

    let mismatch = Arc::new(Mutex::new(None));
    let handler = PinnedHostHandler {
        expected_sha256: cfg.expected_host_key_sha256.clone(),
        observed_mismatch: mismatch.clone(),
    };
    let ssh_cfg = Arc::new(Config {
        inactivity_timeout: Some(Duration::from_secs(cfg.timeout_secs.max(15))),
        ..Default::default()
    });
    let addr = format!("{}:{}", cfg.host.trim(), cfg.port);

    let mut session = match tokio::time::timeout(
        Duration::from_secs(cfg.timeout_secs.max(15)),
        client::connect(ssh_cfg, addr.as_str(), handler),
    )
    .await
    {
        Ok(Ok(handle)) => handle,
        Ok(Err(err)) => {
            if let Some(actual) = mismatch.lock().unwrap().take() {
                return Err(SshBridgeError::HostKeyMismatch {
                    expected: cfg.expected_host_key_sha256.clone(),
                    actual,
                });
            }
            return Err(SshBridgeError::Transport(err.to_string()));
        }
        Err(_) => return Err(SshBridgeError::Timeout),
    };

    let authed = if let Some(key_pem) = cfg.private_key_pem.as_deref().filter(|s| !s.trim().is_empty()) {
        let key_pair = decode_secret_key(key_pem, cfg.key_passphrase.as_deref())
            .map_err(|e| SshBridgeError::InvalidArg(format!("decode SSH private key: {e}")))?;
        let hash_alg = session
            .best_supported_rsa_hash()
            .await
            .ok()
            .flatten()
            .flatten();
        session
            .authenticate_publickey(
                cfg.username.clone(),
                PrivateKeyWithHashAlg::new(Arc::new(key_pair), hash_alg),
            )
            .await
            .map_err(|e| SshBridgeError::Transport(e.to_string()))?
            .success()
    } else if let Some(password) = cfg.password.as_deref() {
        session
            .authenticate_password(cfg.username.clone(), password.to_string())
            .await
            .map_err(|e| SshBridgeError::Transport(e.to_string()))?
            .success()
    } else {
        return Err(SshBridgeError::InvalidArg(
            "either privateKeyPem or password must be provided".into(),
        ));
    };

    if !authed {
        return Err(SshBridgeError::AuthFailed);
    }

    Ok(session)
}

/// Runs a remote command over a TOFU-pinned SSH session.
pub async fn ssh_exec(cfg: &SshConfig, command: &str) -> Result<SshExecResult, SshBridgeError> {
    let session = connect_and_authenticate(cfg).await?;
    let mut channel = session
        .channel_open_session()
        .await
        .map_err(|e| SshBridgeError::Transport(e.to_string()))?;
    channel
        .exec(true, command)
        .await
        .map_err(|e| SshBridgeError::Transport(e.to_string()))?;

    let mut stdout_buf = Vec::new();
    let mut stderr_buf = Vec::new();
    let mut exit_code: u32 = 0;

    let read_fut = async {
        while let Some(msg) = channel.wait().await {
            match msg {
                ChannelMsg::Data { data } => stdout_buf.extend_from_slice(&data),
                ChannelMsg::ExtendedData { data, ext } if ext == 1 => {
                    stderr_buf.extend_from_slice(&data);
                }
                ChannelMsg::ExitStatus { exit_status } => {
                    exit_code = exit_status;
                }
                ChannelMsg::Eof | ChannelMsg::Close => {}
                _ => {}
            }
        }
    };

    tokio::time::timeout(Duration::from_secs(cfg.timeout_secs.max(15)), read_fut)
        .await
        .map_err(|_| SshBridgeError::Timeout)?;

    Ok(SshExecResult {
        exit_code,
        stdout: String::from_utf8_lossy(&stdout_buf).to_string(),
        stderr: String::from_utf8_lossy(&stderr_buf).to_string(),
    })
}

/// Uploads bytes to `remote_path` with POSIX `mode` safely over a TOFU-pinned SSH session.
pub async fn ssh_upload(
    cfg: &SshConfig,
    data: &[u8],
    remote_path: &str,
    mode: u32,
) -> Result<(), SshBridgeError> {
    if remote_path.trim().is_empty() {
        return Err(SshBridgeError::InvalidArg("remote_path is empty".into()));
    }
    let session = connect_and_authenticate(cfg).await?;
    let mut channel = session
        .channel_open_session()
        .await
        .map_err(|e| SshBridgeError::Transport(e.to_string()))?;

    let quoted_path = shell_quote(remote_path);
    let octal_mode = format!("{:o}", mode & 0o7777);
    let cmd = format!(
        "set -eu; mkdir -p \"$(dirname {quoted_path})\"; base64 -d > {quoted_path}; chmod {octal_mode} {quoted_path}"
    );
    channel
        .exec(true, cmd.as_str())
        .await
        .map_err(|e| SshBridgeError::Transport(e.to_string()))?;

    let encoded = B64.encode(data);
    for chunk in encoded.as_bytes().chunks(32 * 1024) {
        channel
            .data(chunk)
            .await
            .map_err(|e| SshBridgeError::Transport(e.to_string()))?;
    }
    channel
        .eof()
        .await
        .map_err(|e| SshBridgeError::Transport(e.to_string()))?;

    let mut stderr_buf = Vec::new();
    let mut exit_code: u32 = 0;
    while let Some(msg) = channel.wait().await {
        match msg {
            ChannelMsg::ExtendedData { data, ext } if ext == 1 => {
                stderr_buf.extend_from_slice(&data);
            }
            ChannelMsg::ExitStatus { exit_status } => exit_code = exit_status,
            _ => {}
        }
    }

    if exit_code != 0 {
        return Err(SshBridgeError::Transport(format!(
            "upload exited {exit_code}: {}",
            String::from_utf8_lossy(&stderr_buf).trim()
        )));
    }
    Ok(())
}

fn resolve_bootstrap_options(cfg: &SshConfig, opts: &BootstrapOptions) -> BootstrapOptions {
    let mut effective_opts = opts.clone();
    if effective_opts
        .public_host
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .is_none()
    {
        let host = cfg.host.trim();
        if !host.is_empty() {
            effective_opts.public_host = Some(host.to_string());
        }
    }
    effective_opts
}

/// Provisions `kira-daemon` on the remote host over SSH and returns the parsed pairing bundle.
pub async fn ssh_bootstrap_daemon(
    cfg: &SshConfig,
    opts: &BootstrapOptions,
) -> Result<PairingBundle, SshBridgeError> {
    let effective_opts = resolve_bootstrap_options(cfg, opts);
    let script = generate_bootstrap_script(&effective_opts)?;
    let encoded_script = B64.encode(script.as_bytes());
    let cmd = format!("printf '%s' '{encoded_script}' | base64 -d | sh");
    let res = ssh_exec(cfg, &cmd).await?;
    if res.exit_code != 0 {
        return Err(SshBridgeError::Transport(format!(
            "bootstrap exited {}: {}",
            res.exit_code,
            res.stderr.trim()
        )));
    }
    Ok(parse_bootstrap_output(&res.stdout)?)
}

// ---------- C ABI Exports (`include/kira_ssh.h`) ----------

fn shared_runtime() -> &'static Runtime {
    static RT: OnceLock<Runtime> = OnceLock::new();
    RT.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()
            .expect("kira-ssh-bridge tokio runtime")
    })
}

unsafe fn read_c_str(ptr: *const c_char, field: &str) -> Result<String, SshBridgeError> {
    if ptr.is_null() {
        return Err(SshBridgeError::InvalidArg(format!("{field} is NULL")));
    }
    CStr::from_ptr(ptr)
        .to_str()
        .map(ToString::to_string)
        .map_err(|_| SshBridgeError::InvalidArg(format!("{field} is not valid UTF-8")))
}

unsafe fn write_c_out(slot: *mut *mut c_char, value: &str) {
    if slot.is_null() {
        return;
    }
    let sanitized = value.replace('\0', "");
    if let Ok(cstr) = CString::new(sanitized) {
        *slot = cstr.into_raw();
    }
}

#[no_mangle]
pub unsafe extern "C" fn kira_ssh_probe_hostkey(
    host: *const c_char,
    port: u16,
    out_json: *mut *mut c_char,
    out_err: *mut *mut c_char,
) -> i32 {
    if !out_json.is_null() {
        *out_json = std::ptr::null_mut();
    }
    if !out_err.is_null() {
        *out_err = std::ptr::null_mut();
    }
    let host_str = match read_c_str(host, "host") {
        Ok(s) => s,
        Err(e) => {
            write_c_out(out_err, &e.to_string());
            return -1;
        }
    };
    match shared_runtime().block_on(probe_hostkey(&host_str, port)) {
        Ok(res) => match serde_json::to_string(&res) {
            Ok(json) => {
                write_c_out(out_json, &json);
                0
            }
            Err(e) => {
                write_c_out(out_err, &e.to_string());
                -2
            }
        },
        Err(e) => {
            write_c_out(out_err, &e.to_string());
            -3
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn kira_ssh_exec(
    config_json: *const c_char,
    command: *const c_char,
    out_json: *mut *mut c_char,
    out_err: *mut *mut c_char,
) -> i32 {
    if !out_json.is_null() {
        *out_json = std::ptr::null_mut();
    }
    if !out_err.is_null() {
        *out_err = std::ptr::null_mut();
    }
    let cfg_str = match read_c_str(config_json, "config_json") {
        Ok(s) => s,
        Err(e) => {
            write_c_out(out_err, &e.to_string());
            return -1;
        }
    };
    let cmd_str = match read_c_str(command, "command") {
        Ok(s) => s,
        Err(e) => {
            write_c_out(out_err, &e.to_string());
            return -1;
        }
    };
    let cfg: SshConfig = match serde_json::from_str(&cfg_str) {
        Ok(c) => c,
        Err(e) => {
            write_c_out(out_err, &format!("invalid config_json: {e}"));
            return -1;
        }
    };
    match shared_runtime().block_on(ssh_exec(&cfg, &cmd_str)) {
        Ok(res) => match serde_json::to_string(&res) {
            Ok(json) => {
                write_c_out(out_json, &json);
                0
            }
            Err(e) => {
                write_c_out(out_err, &e.to_string());
                -2
            }
        },
        Err(e) => {
            write_c_out(out_err, &e.to_string());
            -3
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn kira_ssh_upload(
    config_json: *const c_char,
    data: *const u8,
    data_len: usize,
    remote_path: *const c_char,
    mode: u32,
    out_err: *mut *mut c_char,
) -> i32 {
    if !out_err.is_null() {
        *out_err = std::ptr::null_mut();
    }
    let cfg_str = match read_c_str(config_json, "config_json") {
        Ok(s) => s,
        Err(e) => {
            write_c_out(out_err, &e.to_string());
            return -1;
        }
    };
    let path_str = match read_c_str(remote_path, "remote_path") {
        Ok(s) => s,
        Err(e) => {
            write_c_out(out_err, &e.to_string());
            return -1;
        }
    };
    if data.is_null() && data_len > 0 {
        write_c_out(out_err, "data pointer is NULL with non-zero length");
        return -1;
    }
    let slice = if data_len == 0 {
        &[]
    } else {
        std::slice::from_raw_parts(data, data_len)
    };
    let cfg: SshConfig = match serde_json::from_str(&cfg_str) {
        Ok(c) => c,
        Err(e) => {
            write_c_out(out_err, &format!("invalid config_json: {e}"));
            return -1;
        }
    };
    match shared_runtime().block_on(ssh_upload(&cfg, slice, &path_str, mode)) {
        Ok(()) => 0,
        Err(e) => {
            write_c_out(out_err, &e.to_string());
            -3
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn kira_ssh_bootstrap_daemon(
    config_json: *const c_char,
    options_json: *const c_char,
    out_bundle_json: *mut *mut c_char,
    out_err: *mut *mut c_char,
) -> i32 {
    if !out_bundle_json.is_null() {
        *out_bundle_json = std::ptr::null_mut();
    }
    if !out_err.is_null() {
        *out_err = std::ptr::null_mut();
    }
    let cfg_str = match read_c_str(config_json, "config_json") {
        Ok(s) => s,
        Err(e) => {
            write_c_out(out_err, &e.to_string());
            return -1;
        }
    };
    let cfg: SshConfig = match serde_json::from_str(&cfg_str) {
        Ok(c) => c,
        Err(e) => {
            write_c_out(out_err, &format!("invalid config_json: {e}"));
            return -1;
        }
    };
    let opts: BootstrapOptions = if options_json.is_null() {
        BootstrapOptions::default()
    } else {
        match read_c_str(options_json, "options_json")
            .and_then(|s| {
                if s.trim().is_empty() {
                    Ok(BootstrapOptions::default())
                } else {
                    serde_json::from_str(&s)
                        .map_err(|e| SshBridgeError::InvalidArg(format!("options_json: {e}")))
                }
            }) {
            Ok(o) => o,
            Err(e) => {
                write_c_out(out_err, &e.to_string());
                return -1;
            }
        }
    };
    match shared_runtime().block_on(ssh_bootstrap_daemon(&cfg, &opts)) {
        Ok(bundle) => match serde_json::to_string(&bundle) {
            Ok(json) => {
                write_c_out(out_bundle_json, &json);
                0
            }
            Err(e) => {
                write_c_out(out_err, &e.to_string());
                -2
            }
        },
        Err(e) => {
            write_c_out(out_err, &e.to_string());
            -3
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn kira_ssh_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        drop(CString::from_raw(ptr));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fingerprint_normalization_matches_openssh_and_bare_base64() {
        assert_eq!(
            normalize_fingerprint("SHA256:abcdef123456="),
            normalize_fingerprint("abcdef123456")
        );
        assert_eq!(
            normalize_fingerprint("sha256:XYZ987"),
            normalize_fingerprint("SHA256:XYZ987==")
        );
    }

    #[test]
    fn c_abi_rejects_null_inputs_safely_and_frees_error_strings() {
        unsafe {
            let mut out_json: *mut c_char = std::ptr::null_mut();
            let mut out_err: *mut c_char = std::ptr::null_mut();
            let rc = kira_ssh_probe_hostkey(std::ptr::null(), 22, &mut out_json, &mut out_err);
            assert_ne!(rc, 0);
            assert!(out_json.is_null());
            assert!(!out_err.is_null());
            let err_msg = CStr::from_ptr(out_err).to_str().unwrap();
            assert!(err_msg.contains("NULL"));
            kira_ssh_free_string(out_err);
            kira_ssh_free_string(std::ptr::null_mut());
        }
    }

    #[test]
    fn resolve_bootstrap_options_defaults_public_host_to_ssh_host() {
        let cfg = SshConfig {
            host: "198.51.100.25".into(),
            port: 22,
            username: "ubuntu".into(),
            expected_host_key_sha256: "SHA256:abc".into(),
            password: None,
            private_key_pem: None,
            key_passphrase: None,
            timeout_secs: 60,
        };
        let defaulted = resolve_bootstrap_options(&cfg, &BootstrapOptions::default());
        assert_eq!(defaulted.public_host.as_deref(), Some("198.51.100.25"));

        let explicit = resolve_bootstrap_options(
            &cfg,
            &BootstrapOptions {
                public_host: Some("daemon.example.com".into()),
                ..Default::default()
            },
        );
        assert_eq!(explicit.public_host.as_deref(), Some("daemon.example.com"));
    }
}
