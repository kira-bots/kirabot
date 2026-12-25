#[cfg(target_os = "android")]
mod android_jni;
pub mod bootstrap;

use crate::bootstrap::{
    generate_bootstrap_script, parse_bootstrap_output, shell_quote, BootstrapOptions, PairingBundle,
};
use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use russh::client::{self, Config, Handle};
use russh::keys::{
    decode_secret_key, ssh_key::LineEnding, HashAlg, PrivateKey, PrivateKeyWithHashAlg, PublicKey,
    PublicKeyOrCertificate,
};
use russh::ChannelMsg;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;
use thiserror::Error;
use tokio::net::TcpListener;
use tokio::runtime::Runtime;
use tokio::sync::watch;
use zeroize::{Zeroize, Zeroizing};

const MAX_SSH_OUTPUT_BYTES: usize = 4 * 1024 * 1024; // 4 MiB cap per stream
const MAX_SSH_UPLOAD_STDERR_BYTES: usize = 64 * 1024;

fn normalize_ssh_host(host: &str) -> &str {
    host.trim().trim_start_matches('[').trim_end_matches(']')
}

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
        *self.captured.lock().unwrap_or_else(|e| e.into_inner()) = Some(info);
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
            *self.observed_mismatch.lock().unwrap_or_else(|e| e.into_inner()) = Some(fp);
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
    let clean_host = normalize_ssh_host(host);
    if clean_host.is_empty() || port == 0 {
        return Err(SshBridgeError::InvalidArg("invalid host or port".into()));
    }
    let captured = Arc::new(Mutex::new(None));
    let handler = ProbeHandler {
        captured: captured.clone(),
    };
    let config = Arc::new(Config::default());
    let _ = tokio::time::timeout(
        Duration::from_secs(15),
        client::connect(config, (clean_host, port), handler),
    )
    .await
    .map_err(|_| SshBridgeError::Timeout)?;

    let (algorithm, sha256_fingerprint, public_key_open_ssh) = captured
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .take()
        .ok_or_else(|| SshBridgeError::Transport("failed to obtain SSH server host key".into()))?;

    Ok(HostKeyProbeResult {
        host: clean_host.to_string(),
        port,
        algorithm,
        sha256_fingerprint,
        public_key_open_ssh,
    })
}

async fn connect_and_authenticate(
    cfg: &SshConfig,
) -> Result<Handle<PinnedHostHandler>, SshBridgeError> {
    connect_and_authenticate_with_keepalive(cfg, false).await
}

/// Runs a remote command over a TOFU-pinned SSH session.
pub async fn ssh_exec(cfg: &SshConfig, command: &str) -> Result<SshExecResult, SshBridgeError> {
    let session = connect_and_authenticate(cfg).await?;
    let timeout = Duration::from_secs(cfg.timeout_secs.max(15));

    let exec_fut = async {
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
        let mut exit_code: Option<u32> = None;
        let mut exit_signal: Option<String> = None;

        while let Some(msg) = channel.wait().await {
            match msg {
                ChannelMsg::Data { data } => {
                    let rem = MAX_SSH_OUTPUT_BYTES.saturating_sub(stdout_buf.len());
                    if rem > 0 {
                        let take = data.len().min(rem);
                        stdout_buf.extend_from_slice(&data[..take]);
                    }
                }
                ChannelMsg::ExtendedData { data, ext: 1 } => {
                    let rem = MAX_SSH_OUTPUT_BYTES.saturating_sub(stderr_buf.len());
                    if rem > 0 {
                        let take = data.len().min(rem);
                        stderr_buf.extend_from_slice(&data[..take]);
                    }
                }
                ChannelMsg::ExitStatus { exit_status } => {
                    exit_code = Some(exit_status);
                }
                ChannelMsg::ExitSignal {
                    signal_name,
                    error_message,
                    ..
                } => {
                    exit_signal = Some(if error_message.trim().is_empty() {
                        format!("{signal_name:?}")
                    } else {
                        format!("{signal_name:?}: {}", error_message.trim())
                    });
                }
                ChannelMsg::Eof | ChannelMsg::Close => {}
                _ => {}
            }
        }

        if let Some(sig) = exit_signal {
            return Err(SshBridgeError::Transport(format!(
                "remote command terminated by signal {sig}"
            )));
        }
        let exit_code = exit_code.ok_or_else(|| {
            SshBridgeError::Transport(
                "SSH channel closed without reporting remote exit status".into(),
            )
        })?;

        Ok(SshExecResult {
            exit_code,
            stdout: String::from_utf8_lossy(&stdout_buf).to_string(),
            stderr: String::from_utf8_lossy(&stderr_buf).to_string(),
        })
    };

    tokio::time::timeout(timeout, exec_fut)
        .await
        .map_err(|_| SshBridgeError::Timeout)?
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

    let quoted_path = shell_quote(remote_path);
    let octal_mode = format!("{:o}", mode & 0o7777);
    let cmd = format!(
        "set -eu; umask 077; mkdir -p -- \"$(dirname -- {quoted_path})\"; base64 -d > {quoted_path}; chmod {octal_mode} -- {quoted_path}"
    );
    let timeout = Duration::from_secs(cfg.timeout_secs.max(15));
    let upload_fut = async {
        let mut channel = session
            .channel_open_session()
            .await
            .map_err(|e| SshBridgeError::Transport(e.to_string()))?;
        channel
            .exec(true, cmd.as_str())
            .await
            .map_err(|e| SshBridgeError::Transport(e.to_string()))?;

        let encoded = Zeroizing::new(B64.encode(data));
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
        let mut exit_code: Option<u32> = None;
        let mut exit_signal: Option<String> = None;
        while let Some(msg) = channel.wait().await {
            match msg {
                ChannelMsg::ExtendedData { data, ext: 1 } => {
                    let rem = MAX_SSH_UPLOAD_STDERR_BYTES.saturating_sub(stderr_buf.len());
                    if rem > 0 {
                        let take = data.len().min(rem);
                        stderr_buf.extend_from_slice(&data[..take]);
                    }
                }
                ChannelMsg::ExitStatus { exit_status } => exit_code = Some(exit_status),
                ChannelMsg::ExitSignal {
                    signal_name,
                    error_message,
                    ..
                } => {
                    exit_signal = Some(if error_message.trim().is_empty() {
                        format!("{signal_name:?}")
                    } else {
                        format!("{signal_name:?}: {}", error_message.trim())
                    });
                }
                _ => {}
            }
        }

        if let Some(sig) = exit_signal {
            return Err(SshBridgeError::Transport(format!(
                "upload terminated by signal {sig}: {}",
                String::from_utf8_lossy(&stderr_buf).trim()
            )));
        }
        let exit_code = exit_code.ok_or_else(|| {
            SshBridgeError::Transport(format!(
                "SSH upload channel closed without reporting exit status: {}",
                String::from_utf8_lossy(&stderr_buf).trim()
            ))
        })?;
        if exit_code != 0 {
            return Err(SshBridgeError::Transport(format!(
                "upload exited {exit_code}: {}",
                String::from_utf8_lossy(&stderr_buf).trim()
            )));
        }
        Ok(())
    };

    tokio::time::timeout(timeout, upload_fut)
        .await
        .map_err(|_| SshBridgeError::Timeout)?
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

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Ed25519KeypairResult {
    pub private_key_pem: String,
    pub public_key_open_ssh: String,
    pub sha256_fingerprint: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SshTunnelInfo {
    pub tunnel_id: String,
    pub local_host: String,
    pub local_port: u16,
}

struct ActiveTunnel {
    alive: Arc<AtomicBool>,
    shutdown_tx: watch::Sender<bool>,
}

fn tunnel_registry() -> &'static Mutex<HashMap<String, ActiveTunnel>> {
    static REG: OnceLock<Mutex<HashMap<String, ActiveTunnel>>> = OnceLock::new();
    REG.get_or_init(|| Mutex::new(HashMap::new()))
}

fn next_tunnel_id() -> String {
    static SEQ: AtomicU64 = AtomicU64::new(1);
    let n = SEQ.fetch_add(1, Ordering::Relaxed);
    format!("tun_{n:08x}")
}

/// Generates a fresh Ed25519 OpenSSH keypair in memory for persistent key-based SSH tunnels.
pub fn generate_ed25519_keypair(comment: &str) -> Result<Ed25519KeypairResult, SshBridgeError> {
    use rand::RngCore;
    let mut seed = [0u8; 32];
    rand::rngs::OsRng.fill_bytes(&mut seed);
    let ed_kp = russh::keys::ssh_key::private::Ed25519Keypair::from_seed(&seed);
    seed.zeroize();
    let mut key = PrivateKey::from(ed_kp);
    let clean_comment = comment
        .trim()
        .chars()
        .filter(|c| !c.is_control() && *c != '\n' && *c != '\r')
        .take(64)
        .collect::<String>();
    if !clean_comment.is_empty() {
        key.set_comment(clean_comment);
    }
    let private_key_pem = key
        .to_openssh(LineEnding::LF)
        .map_err(|e| SshBridgeError::Transport(format!("encode OpenSSH private key: {e}")))?
        .to_string();
    let pubkey = key.public_key();
    let public_key_open_ssh = pubkey
        .to_openssh()
        .map_err(|e| SshBridgeError::Transport(format!("encode OpenSSH public key: {e}")))?;
    let sha256_fingerprint = pubkey.fingerprint(HashAlg::Sha256).to_string();
    Ok(Ed25519KeypairResult {
        private_key_pem,
        public_key_open_ssh,
        sha256_fingerprint,
    })
}

async fn connect_and_authenticate_with_keepalive(
    cfg: &SshConfig,
    keepalive: bool,
) -> Result<Handle<PinnedHostHandler>, SshBridgeError> {
    let clean_host = normalize_ssh_host(&cfg.host);
    if clean_host.is_empty() || cfg.username.trim().is_empty() {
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
        inactivity_timeout: if keepalive {
            None
        } else {
            Some(Duration::from_secs(cfg.timeout_secs.max(15)))
        },
        keepalive_interval: if keepalive {
            Some(Duration::from_secs(15))
        } else {
            None
        },
        keepalive_max: 3,
        ..Default::default()
    });

    let op_timeout = Duration::from_secs(cfg.timeout_secs.max(15));
    let mut session = match tokio::time::timeout(
        op_timeout,
        client::connect(ssh_cfg, (clean_host, cfg.port), handler),
    )
    .await
    {
        Ok(Ok(handle)) => handle,
        Ok(Err(err)) => {
            if let Some(actual) = mismatch.lock().unwrap_or_else(|e| e.into_inner()).take() {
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
        let auth_fut = async {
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
        };
        tokio::time::timeout(op_timeout, auth_fut)
            .await
            .map_err(|_| SshBridgeError::Timeout)?
            .map_err(|e| SshBridgeError::Transport(e.to_string()))?
            .success()
    } else if let Some(password) = cfg.password.as_deref() {
        tokio::time::timeout(
            op_timeout,
            session.authenticate_password(cfg.username.clone(), password.to_string()),
        )
        .await
        .map_err(|_| SshBridgeError::Timeout)?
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

/// Starts a local loopback TCP forwarder (`127.0.0.1:0` -> SSH `direct-tcpip` -> `remote_host:remote_port`).
pub async fn ssh_tunnel_start(
    cfg: &SshConfig,
    remote_host: &str,
    remote_port: u16,
) -> Result<SshTunnelInfo, SshBridgeError> {
    let target_host = remote_host.trim();
    if target_host.is_empty() || remote_port == 0 {
        return Err(SshBridgeError::InvalidArg(
            "remote_host and remote_port are required".into(),
        ));
    }
    let session = Arc::new(connect_and_authenticate_with_keepalive(cfg, true).await?);
    let listener = TcpListener::bind("127.0.0.1:0")
        .await
        .map_err(|e| SshBridgeError::Transport(format!("bind loopback tunnel listener: {e}")))?;
    let local_port = listener
        .local_addr()
        .map_err(|e| SshBridgeError::Transport(e.to_string()))?
        .port();

    let tunnel_id = next_tunnel_id();
    let alive = Arc::new(AtomicBool::new(true));
    let (shutdown_tx, mut shutdown_rx) = watch::channel(false);

    // Insert into the registry BEFORE spawning the background task so an immediate exit
    // cannot remove a non-existent entry and leave a leaked dead record behind.
    {
        let mut reg = tunnel_registry().lock().unwrap_or_else(|e| e.into_inner());
        reg.insert(
            tunnel_id.clone(),
            ActiveTunnel {
                alive: alive.clone(),
                shutdown_tx,
            },
        );
    }

    let tid_bg = tunnel_id.clone();
    let alive_bg = alive;
    let target_host_owned = target_host.to_string();

    tokio::spawn(async move {
        let mut liveness_tick = tokio::time::interval(Duration::from_secs(5));
        liveness_tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        liveness_tick.tick().await;
        loop {
            tokio::select! {
                _ = shutdown_rx.changed() => {
                    if *shutdown_rx.borrow() {
                        break;
                    }
                }
                _ = liveness_tick.tick() => {
                    if session.is_closed() {
                        break;
                    }
                }
                accept_res = listener.accept() => {
                    let Ok((mut local_stream, peer_addr)) = accept_res else {
                        break;
                    };
                    if session.is_closed() {
                        break;
                    }
                    let sess = session.clone();
                    let rhost = target_host_owned.clone();
                    let alive_conn = alive_bg.clone();
                    tokio::spawn(async move {
                        let ch_res = sess
                            .channel_open_direct_tcpip(
                                rhost,
                                u32::from(remote_port),
                                "127.0.0.1".to_string(),
                                u32::from(peer_addr.port()),
                            )
                            .await;
                        match ch_res {
                            Ok(channel) => {
                                let mut ssh_stream = channel.into_stream();
                                let _ = tokio::io::copy_bidirectional(&mut local_stream, &mut ssh_stream).await;
                            }
                            Err(_) => {
                                if sess.is_closed() {
                                    alive_conn.store(false, Ordering::SeqCst);
                                }
                            }
                        }
                    });
                }
            }
        }
        alive_bg.store(false, Ordering::SeqCst);
        let _ = session
            .disconnect(russh::Disconnect::ByApplication, "kira tunnel closed", "en")
            .await;
        if let Ok(mut reg) = tunnel_registry().lock() {
            reg.remove(&tid_bg);
        }
    });

    Ok(SshTunnelInfo {
        tunnel_id,
        local_host: "127.0.0.1".to_string(),
        local_port,
    })
}

pub fn ssh_tunnel_status(tunnel_id: &str) -> bool {
    tunnel_registry()
        .lock()
        .ok()
        .and_then(|reg| reg.get(tunnel_id).map(|t| t.alive.load(Ordering::SeqCst)))
        .unwrap_or(false)
}

pub fn ssh_tunnel_stop(tunnel_id: &str) -> bool {
    let removed = tunnel_registry()
        .lock()
        .ok()
        .and_then(|mut reg| reg.remove(tunnel_id));
    if let Some(t) = removed {
        t.alive.store(false, Ordering::SeqCst);
        let _ = t.shutdown_tx.send(true);
        true
    } else {
        false
    }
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

/// # Safety
/// All non-null pointer arguments must be valid NUL-terminated C strings or writable out-pointers.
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
    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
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
    }));
    match res {
        Ok(code) => code,
        Err(_) => {
            write_c_out(out_err, "internal panic in kira_ssh_probe_hostkey");
            -99
        }
    }
}

/// # Safety
/// All non-null pointer arguments must be valid NUL-terminated C strings or writable out-pointers.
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
    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
        let cfg_str = match read_c_str(config_json, "config_json") {
            Ok(s) => Zeroizing::new(s),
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
    }));
    match res {
        Ok(code) => code,
        Err(_) => {
            write_c_out(out_err, "internal panic in kira_ssh_exec");
            -99
        }
    }
}

/// # Safety
/// All non-null pointer arguments must be valid C strings, valid `[data; data_len]` slice, or writable out-pointers.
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
    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
        let cfg_str = match read_c_str(config_json, "config_json") {
            Ok(s) => Zeroizing::new(s),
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
    }));
    match res {
        Ok(code) => code,
        Err(_) => {
            write_c_out(out_err, "internal panic in kira_ssh_upload");
            -99
        }
    }
}

/// # Safety
/// All non-null pointer arguments must be valid NUL-terminated C strings or writable out-pointers.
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
    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
        let cfg_str = match read_c_str(config_json, "config_json") {
            Ok(s) => Zeroizing::new(s),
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
            match read_c_str(options_json, "options_json").and_then(|s| {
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
    }));
    match res {
        Ok(code) => code,
        Err(_) => {
            write_c_out(out_err, "internal panic in kira_ssh_bootstrap_daemon");
            -99
        }
    }
}

/// # Safety
/// All non-null pointer arguments must be valid NUL-terminated C strings or writable out-pointers.
#[no_mangle]
pub unsafe extern "C" fn kira_ssh_generate_ed25519_keypair(
    comment: *const c_char,
    out_json: *mut *mut c_char,
    out_err: *mut *mut c_char,
) -> i32 {
    if !out_json.is_null() {
        *out_json = std::ptr::null_mut();
    }
    if !out_err.is_null() {
        *out_err = std::ptr::null_mut();
    }
    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
        let comment_str = if comment.is_null() {
            "kira-client".to_string()
        } else {
            match read_c_str(comment, "comment") {
                Ok(s) => s,
                Err(e) => {
                    write_c_out(out_err, &e.to_string());
                    return -1;
                }
            }
        };
        match generate_ed25519_keypair(&comment_str) {
            Ok(kp) => match serde_json::to_string(&kp) {
                Ok(json) => {
                    let json = Zeroizing::new(json);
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
    }));
    match res {
        Ok(code) => code,
        Err(_) => {
            write_c_out(out_err, "internal panic in kira_ssh_generate_ed25519_keypair");
            -99
        }
    }
}

/// # Safety
/// All non-null pointer arguments must be valid NUL-terminated C strings or writable out-pointers.
#[no_mangle]
pub unsafe extern "C" fn kira_ssh_tunnel_start(
    config_json: *const c_char,
    remote_host: *const c_char,
    remote_port: u16,
    out_json: *mut *mut c_char,
    out_err: *mut *mut c_char,
) -> i32 {
    if !out_json.is_null() {
        *out_json = std::ptr::null_mut();
    }
    if !out_err.is_null() {
        *out_err = std::ptr::null_mut();
    }
    let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
        let cfg_str = match read_c_str(config_json, "config_json") {
            Ok(s) => Zeroizing::new(s),
            Err(e) => {
                write_c_out(out_err, &e.to_string());
                return -1;
            }
        };
        let rhost_str = match read_c_str(remote_host, "remote_host") {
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
        match shared_runtime().block_on(ssh_tunnel_start(&cfg, &rhost_str, remote_port)) {
            Ok(info) => match serde_json::to_string(&info) {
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
    }));
    match res {
        Ok(code) => code,
        Err(_) => {
            write_c_out(out_err, "internal panic in kira_ssh_tunnel_start");
            -99
        }
    }
}

/// # Safety
/// `tunnel_id` must be null or a valid NUL-terminated C string.
#[no_mangle]
pub unsafe extern "C" fn kira_ssh_tunnel_status(tunnel_id: *const c_char) -> i32 {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
        let Ok(id) = read_c_str(tunnel_id, "tunnel_id") else {
            return 0;
        };
        if ssh_tunnel_status(&id) { 1 } else { 0 }
    }))
    .unwrap_or(0)
}

/// # Safety
/// `tunnel_id` must be null or a valid NUL-terminated C string.
#[no_mangle]
pub unsafe extern "C" fn kira_ssh_tunnel_stop(tunnel_id: *const c_char) -> i32 {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
        let Ok(id) = read_c_str(tunnel_id, "tunnel_id") else {
            return -1;
        };
        if ssh_tunnel_stop(&id) { 0 } else { -1 }
    }))
    .unwrap_or(-99)
}

/// # Safety
/// `ptr` must be null or a C string previously returned by this library's FFI functions.
#[no_mangle]
pub unsafe extern "C" fn kira_ssh_free_string(ptr: *mut c_char) {
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| unsafe {
        if !ptr.is_null() {
            drop(CString::from_raw(ptr));
        }
    }));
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

    #[test]
    fn generates_valid_ed25519_keypair_and_tunnel_lifecycle_rejects_unknown_ids() {
        let kp = generate_ed25519_keypair("kira-iphone").expect("generate keypair");
        assert!(kp.private_key_pem.contains("BEGIN OPENSSH PRIVATE KEY"));
        assert!(kp.public_key_open_ssh.starts_with("ssh-ed25519 "));
        assert!(kp.sha256_fingerprint.starts_with("SHA256:"));
        // Verify generated PEM decodes back through russh's key decoder.
        decode_secret_key(&kp.private_key_pem, None).expect("decode generated Ed25519 key");
        assert!(!ssh_tunnel_status("tun_nonexistent"));
        assert!(!ssh_tunnel_stop("tun_nonexistent"));
    }

    #[test]
    fn normalize_ssh_host_handles_ipv6_brackets_and_whitespace() {
        assert_eq!(normalize_ssh_host(" [2001:db8::1] "), "2001:db8::1");
        assert_eq!(normalize_ssh_host("2001:db8::1"), "2001:db8::1");
        assert_eq!(normalize_ssh_host(" 198.51.100.1 "), "198.51.100.1");
    }
}
