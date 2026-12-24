//! Lazy Chrome + Xvfb launcher using `--remote-debugging-pipe` (`fd 3`/`fd 4`),
//! mandatory loopback SSRF proxy wiring, and automatic idle hibernation (0 MB RAM at rest).

use std::os::fd::{AsRawFd, OwnedFd};
use std::os::unix::fs::{MetadataExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;
use std::time::{Duration, Instant};

use nix::fcntl::{fcntl, FcntlArg, FdFlag};
#[cfg(target_os = "linux")]
use nix::fcntl::OFlag;
#[cfg(not(target_os = "linux"))]
use nix::unistd::pipe;
#[cfg(target_os = "linux")]
use nix::unistd::pipe2;
use nix::unistd::{close, dup, dup2};
use thiserror::Error;
use tokio::process::{Child, Command};
use tokio::sync::Mutex;
use tracing::{debug, info, warn};

use crate::cdp::{CdpClient, CdpError};
use crate::profile_vault::{MountedProfile, ProfileKey, ProfileVault, VaultError};
use crate::ssrf_proxy::{HostResolver, SsrfPolicy, SsrfProxyServer, TokioHostResolver};

pub const DEFAULT_XVFB_DISPLAY: &str = ":99";
pub const DEFAULT_IDLE_HIBERNATE_SECS: u64 = 12 * 60; // 12 minutes (within 10–15 min window)
pub const DEFAULT_RENDERER_PROCESS_LIMIT: u32 = 2;
pub const DEFAULT_JS_MAX_OLD_SPACE_MB: u32 = 384;

#[derive(Debug, Error)]
pub enum LauncherError {
    #[error("Chrome/Chromium binary not found (checked google-chrome-stable, google-chrome, chromium, chromium-browser)")]
    ChromeNotFound,
    #[error("Xvfb binary not found or failed to start: {0}")]
    XvfbFailed(String),
    #[error("process spawn/IO error: {0}")]
    Io(#[from] std::io::Error),
    #[error("profile vault error: {0}")]
    Vault(#[from] VaultError),
    #[error("CDP connection error: {0}")]
    Cdp(#[from] CdpError),
    #[error("pipe setup error: {0}")]
    Pipe(String),
}

/// Configuration for launching isolated Chrome + Xvfb browser sessions.
#[derive(Debug, Clone)]
pub struct LauncherConfig {
    pub chrome_binary: Option<PathBuf>,
    pub xvfb_display: String,
    pub screen_spec: String,
    pub renderer_process_limit: u32,
    pub js_max_old_space_mb: u32,
    pub idle_hibernate_after: Duration,
    /// Use `--headless=new` without requiring an X11/Xvfb server. Defaults to `false` when `Xvfb` is
    /// installed on Linux (so real headed Chrome runs cleanly under virtual X11 without `HeadlessChrome`),
    /// falling back to `true` when `Xvfb` is absent or `KIRA_CHROME_HEADLESS=1` is set.
    pub headless: bool,
    /// Only enable when running as root or inside a container without user namespaces.
    pub disable_sandbox_for_container: bool,
    pub ssrf_policy: SsrfPolicy,
}

impl Default for LauncherConfig {
    fn default() -> Self {
        let force_headless = std::env::var("KIRA_CHROME_HEADLESS")
            .map(|v| v == "1" || v.eq_ignore_ascii_case("true"))
            .unwrap_or(false);
        let force_headed = std::env::var("KIRA_CHROME_HEADED")
            .map(|v| v == "1" || v.eq_ignore_ascii_case("true"))
            .unwrap_or(false);
        let headless = if force_headless {
            true
        } else if force_headed {
            false
        } else {
            discover_xvfb_binary().is_none()
        };
        let mut ssrf_policy = SsrfPolicy::default();
        if let Ok(raw_proxy) = std::env::var("KIRA_BROWSER_PROXY") {
            let trimmed = raw_proxy.trim();
            if !trimmed.is_empty() {
                ssrf_policy.upstream_proxy = Some(trimmed.to_string());
            }
        }
        Self {
            chrome_binary: None,
            xvfb_display: DEFAULT_XVFB_DISPLAY.to_string(),
            screen_spec: "1280x960x24".to_string(),
            renderer_process_limit: DEFAULT_RENDERER_PROCESS_LIMIT,
            js_max_old_space_mb: DEFAULT_JS_MAX_OLD_SPACE_MB,
            idle_hibernate_after: Duration::from_secs(DEFAULT_IDLE_HIBERNATE_SECS),
            headless,
            disable_sandbox_for_container: should_auto_disable_sandbox(),
            ssrf_policy,
        }
    }
}

/// Discovers an installed `Xvfb` binary on PATH or standard Linux paths.
pub fn discover_xvfb_binary() -> Option<PathBuf> {
    if let Some(path_var) = std::env::var_os("PATH") {
        for dir in std::env::split_paths(&path_var) {
            let candidate = dir.join("Xvfb");
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }
    for dir in ["/usr/bin", "/usr/local/bin", "/opt/X11/bin"] {
        let candidate = Path::new(dir).join("Xvfb");
        if candidate.is_file() {
            return Some(candidate);
        }
    }
    None
}

/// Detects root/container Linux environments where Chromium's user-namespace sandbox aborts on startup.
pub fn should_auto_disable_sandbox() -> bool {
    if std::env::var("KIRA_CHROME_NO_SANDBOX")
        .map(|v| v == "1" || v.eq_ignore_ascii_case("true"))
        .unwrap_or(false)
    {
        return true;
    }
    if nix::unistd::geteuid().is_root() {
        return true;
    }
    Path::new("/.dockerenv").exists() || Path::new("/run/.containerenv").exists()
}

/// Removes stale Chromium singleton lock files left behind by an earlier killed/crashed Chrome PID.
pub fn cleanup_stale_profile_locks(user_data_dir: &Path) {
    for lock_name in [
        "SingletonLock",
        "SingletonSocket",
        "SingletonCookie",
        "DevToolsActivePort",
    ] {
        let p = user_data_dir.join(lock_name);
        if p.exists() || p.symlink_metadata().is_ok() {
            let _ = std::fs::remove_file(&p);
        }
    }
}

/// Discovers `google-chrome-stable` with fallback to `google-chrome`, `chromium`, `chromium-browser`.
pub fn discover_chrome_binary(explicit: Option<&Path>) -> Option<PathBuf> {
    if let Some(p) = explicit {
        if p.is_file() {
            return Some(p.to_path_buf());
        }
    }
    for var_name in ["KIRA_CHROME_BIN", "CHROME_BIN"] {
        if let Ok(env_bin) = std::env::var(var_name) {
            let p = PathBuf::from(env_bin);
            if p.is_file() {
                return Some(p);
            }
        }
    }
    let candidates = [
        "google-chrome-stable",
        "google-chrome",
        "chromium",
        "chromium-browser",
    ];
    let standard_dirs = [
        "/usr/bin",
        "/usr/local/bin",
        "/snap/bin",
        "/opt/google/chrome",
    ];
    if let Some(path_var) = std::env::var_os("PATH") {
        for dir in std::env::split_paths(&path_var) {
            for bin in &candidates {
                let candidate = dir.join(bin);
                if candidate.is_file() {
                    return Some(candidate);
                }
            }
        }
    }
    for dir in &standard_dirs {
        for bin in &candidates {
            let candidate = Path::new(dir).join(bin);
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }
    None
}

/// Builds the exact standard Chrome CLI arguments for an isolated, SSRF-proxied, pipe-controlled
/// session. Never exposes `--remote-debugging-port` and never applies deceptive spoofing flags.
pub fn build_chrome_args(
    mounted: &MountedProfile,
    proxy_port: u16,
    config: &LauncherConfig,
) -> Vec<String> {
    let mut args = vec![
        format!("--user-data-dir={}", mounted.user_data_dir.display()),
        format!("--disk-cache-dir={}", mounted.disk_cache_dir.display()),
        "--password-store=basic".to_string(),
        "--remote-debugging-pipe".to_string(),
        format!("--proxy-server=http://127.0.0.1:{proxy_port}"),
        "--proxy-bypass-list=<-loopback>".to_string(),
        "--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1".to_string(),
        "--force-webrtc-ip-handling-policy=disable_non_proxied_udp".to_string(),
        "--disable-quic".to_string(),
        "--disable-dev-shm-usage".to_string(),
        "--disable-gpu".to_string(),
        "--disable-software-rasterizer".to_string(),
        format!("--renderer-process-limit={}", config.renderer_process_limit.max(1)),
        format!("--js-flags=--max-old-space-size={}", config.js_max_old_space_mb.max(128)),
        "--no-first-run".to_string(),
        "--no-default-browser-check".to_string(),
        "--disable-background-networking".to_string(),
        "--disable-sync".to_string(),
        "--window-size=1280,960".to_string(),
    ];
    if config.headless {
        args.push("--headless=new".to_string());
    }
    if config.disable_sandbox_for_container || should_auto_disable_sandbox() {
        args.push("--no-sandbox".to_string());
        args.push("--disable-setuid-sandbox".to_string());
    }
    args.push("about:blank".to_string());
    args
}

/// Builds the exact `Xvfb` launch arguments (`Xvfb :99 -screen 0 1280x960x24 -nolisten tcp -noreset`).
pub fn build_xvfb_args(display: &str, screen_spec: &str) -> Vec<String> {
    vec![
        display.to_string(),
        "-screen".to_string(),
        "0".to_string(),
        screen_spec.to_string(),
        "-nolisten".to_string(),
        "tcp".to_string(),
        "-noreset".to_string(),
    ]
}

fn display_socket_path(display: &str) -> PathBuf {
    let num = display.trim_start_matches(':').split('.').next().unwrap_or("99");
    PathBuf::from(format!("/tmp/.X11-unix/X{num}"))
}

fn display_lock_path(display: &str) -> PathBuf {
    let num = display.trim_start_matches(':').split('.').next().unwrap_or("99");
    PathBuf::from(format!("/tmp/.X{num}-lock"))
}

/// Resolves a short, writable, user-owned `0700` temp directory for Chromium's
/// `--disable-dev-shm-usage` IPC/SHM files so a full host `/tmp` tmpfs never breaks Chromium Zygote forks.
fn resolve_chrome_tmpdir(runtime_root: &Path) -> Option<PathBuf> {
    let preferred = runtime_root.join("tmp");
    let preferred_len = preferred.as_os_str().len();
    if preferred_len <= 76 && ensure_private_owned_dir(&preferred) {
        return Some(preferred);
    }
    let uid = nix::unistd::geteuid().as_raw();
    let user_tmp = std::env::temp_dir().join(format!("kira-cdp-tmp-{uid}"));
    if ensure_private_owned_dir(&user_tmp) {
        return Some(user_tmp);
    }
    if ensure_private_owned_dir(&preferred) {
        return Some(preferred);
    }
    None
}

fn ensure_private_owned_dir(path: &Path) -> bool {
    let expected_uid = nix::unistd::geteuid().as_raw();
    if let Ok(meta) = std::fs::symlink_metadata(path) {
        if meta.file_type().is_symlink() || !meta.is_dir() || meta.uid() != expected_uid {
            return false;
        }
    } else if std::fs::create_dir_all(path).is_err() {
        return false;
    }
    if std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o700)).is_err() {
        return false;
    }
    match std::fs::symlink_metadata(path) {
        Ok(meta) => {
            !meta.file_type().is_symlink()
                && meta.is_dir()
                && meta.uid() == expected_uid
                && (meta.mode() & 0o777) == 0o700
        }
        Err(_) => false,
    }
}

fn create_cloexec_pipe(label: &str) -> Result<(OwnedFd, OwnedFd), LauncherError> {
    #[cfg(target_os = "linux")]
    {
        pipe2(OFlag::O_CLOEXEC)
            .map_err(|e| LauncherError::Pipe(format!("pipe2({label}) failed: {e}")))
    }
    #[cfg(not(target_os = "linux"))]
    {
        let (r, w) = pipe().map_err(|e| LauncherError::Pipe(format!("pipe({label}) failed: {e}")))?;
        set_cloexec(&r)?;
        set_cloexec(&w)?;
        Ok((r, w))
    }
}

/// Manages a lazily spawned `Xvfb` process if the configured X11 display is not already active.
pub struct XvfbGuard {
    display: String,
    child: Option<Child>,
}

impl XvfbGuard {
    /// Checks if an X11 Unix socket is backed by a genuinely listening X server (not a stale dead socket).
    fn is_live_x11_socket(sock: &Path) -> bool {
        std::os::unix::net::UnixStream::connect(sock).is_ok()
    }

    pub async fn ensure_running(x_display: &str, screen_spec: &str) -> Result<Self, LauncherError> {
        let sock = display_socket_path(x_display);
        if Self::is_live_x11_socket(&sock) {
            debug!("reusing existing live Xvfb display {x_display}");
            return Ok(Self {
                display: x_display.to_string(),
                child: None,
            });
        }
        // Clean stale dead socket & lock file left over from an earlier killed/restarted Xvfb process.
        if sock.exists() {
            let _ = std::fs::remove_file(&sock);
        }
        let lock = display_lock_path(x_display);
        if lock.exists() {
            let _ = std::fs::remove_file(&lock);
        }

        // If the preferred display socket/lock couldn't be removed (e.g. owned by another user),
        // fall back to scanning an ephemeral display slot `:99`..`:129`.
        let chosen_display = if !sock.exists() && !lock.exists() {
            x_display.to_string()
        } else {
            let mut found = None;
            for num in 95..130 {
                let candidate = format!(":{num}");
                let c_sock = display_socket_path(&candidate);
                if Self::is_live_x11_socket(&c_sock) {
                    debug!("reusing existing live Xvfb display {candidate}");
                    return Ok(Self {
                        display: candidate,
                        child: None,
                    });
                }
                if c_sock.exists() {
                    let _ = std::fs::remove_file(&c_sock);
                }
                let c_lock = display_lock_path(&candidate);
                if c_lock.exists() {
                    let _ = std::fs::remove_file(&c_lock);
                }
                if !c_sock.exists() && !c_lock.exists() {
                    found = Some(candidate);
                    break;
                }
            }
            found.ok_or_else(|| LauncherError::XvfbFailed("no free Xvfb display slot available".into()))?
        };

        let chosen_sock = display_socket_path(&chosen_display);
        let xvfb_bin = discover_xvfb_binary()
            .ok_or_else(|| LauncherError::XvfbFailed("Xvfb binary not found".into()))?;
        let args = build_xvfb_args(&chosen_display, screen_spec);
        let child = Command::new(xvfb_bin)
            .args(&args)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .kill_on_drop(true)
            .spawn()
            .map_err(|e| LauncherError::XvfbFailed(e.to_string()))?;

        // Wait up to 3s for Xvfb Unix socket to actively accept connections.
        for _ in 0..30 {
            if Self::is_live_x11_socket(&chosen_sock) {
                info!("started Xvfb on {chosen_display} ({screen_spec})");
                return Ok(Self {
                    display: chosen_display,
                    child: Some(child),
                });
            }
            tokio::time::sleep(Duration::from_millis(100)).await;
        }
        Err(LauncherError::XvfbFailed(format!(
            "timed out waiting for Xvfb socket {}",
            chosen_sock.display()
        )))
    }

    pub fn display(&self) -> &str {
        &self.display
    }

    pub async fn shutdown(&mut self) {
        if let Some(mut child) = self.child.take() {
            let _ = child.start_kill();
            let _ = child.wait().await;
        }
    }
}

/// Live Chrome + SSRF Proxy + optional Xvfb + encrypted profile instance.
pub struct RunningBrowser {
    pub cdp: Arc<CdpClient>,
    pub mounted: MountedProfile,
    pub proxy: Option<SsrfProxyServer>,
    pub xvfb: Option<XvfbGuard>,
    chrome_child: Child,
    last_activity: Mutex<Instant>,
}

impl RunningBrowser {
    /// Launches Chrome wired to a freshly started loopback [`SsrfProxyServer`] and `\0`-framed
    /// `--remote-debugging-pipe` (`fd 3`/`fd 4`).
    pub async fn launch(
        vault: &Arc<ProfileVault>,
        profile_key: &ProfileKey,
        config: &LauncherConfig,
        resolver: Option<Arc<dyn HostResolver>>,
    ) -> Result<Self, LauncherError> {
        let chrome_bin = discover_chrome_binary(config.chrome_binary.as_deref())
            .ok_or(LauncherError::ChromeNotFound)?;

        let vault_open = Arc::clone(vault);
        let key_open = profile_key.clone();
        let mounted = tokio::task::spawn_blocking(move || vault_open.open_profile(&key_open))
            .await
            .map_err(|e| LauncherError::Pipe(format!("profile open task failed: {e}")))??;
        cleanup_stale_profile_locks(&mounted.user_data_dir);
        let resolver = resolver.unwrap_or_else(|| Arc::new(TokioHostResolver));
        let proxy = match SsrfProxyServer::start(resolver, config.ssrf_policy.clone()).await {
            Ok(p) => p,
            Err(err) => {
                let vault_seal = Arc::clone(vault);
                let mounted_seal = mounted.clone();
                let _ = tokio::task::spawn_blocking(move || vault_seal.seal_profile(&mounted_seal)).await;
                return Err(LauncherError::Io(err));
            }
        };

        let mut effective_config = config.clone();
        let xvfb = if effective_config.headless {
            None
        } else {
            match XvfbGuard::ensure_running(&effective_config.xvfb_display, &effective_config.screen_spec).await {
                Ok(x) => Some(x),
                Err(err) => {
                    warn!(
                        error = %err,
                        "Xvfb unavailable; falling back to --headless=new for Chrome launch"
                    );
                    effective_config.headless = true;
                    None
                }
            }
        };

        let args = build_chrome_args(&mounted, proxy.local_addr().port(), &effective_config);

        // Create atomic O_CLOEXEC Unix pipes for `--remote-debugging-pipe`:
        // Chrome reads from FD 3 (`chrome_read`), Chrome writes to FD 4 (`chrome_write`).
        let (chrome_read, parent_write) = create_cloexec_pipe("fd3")?;
        let (parent_read, chrome_write) = create_cloexec_pipe("fd4")?;

        let c_read_raw = chrome_read.as_raw_fd();
        let c_write_raw = chrome_write.as_raw_fd();

        let mut cmd = Command::new(&chrome_bin);
        cmd.args(&args)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::piped())
            .kill_on_drop(true);
        if let Some(ref x) = xvfb {
            cmd.env("DISPLAY", x.display());
        }
        // Keep Chrome's `--disable-dev-shm-usage` shared-memory & IPC temp files off host `/tmp`
        // (which can fill up to 100% on shared VPS hosts and crash Chromium's Zygote with ENOSPC).
        // Use a short directory under the daemon's own `runtime_root` (keeping Unix socket paths
        // well below Linux's 108-byte `sun_path` limit), falling back to `/var/tmp` if deeply nested.
        if let Some(chrome_tmp) = resolve_chrome_tmpdir(vault.runtime_root()) {
            cmd.env("TMPDIR", &chrome_tmp);
            cmd.env("TEMP", &chrome_tmp);
            cmd.env("TMP", &chrome_tmp);
        }

        // SAFETY: Only async-signal-safe syscalls (`dup`, `dup2`, `fcntl`, `close`) are called
        // inside `pre_exec` to bind the child pipe ends strictly to FD 3 and FD 4.
        unsafe {
            cmd.pre_exec(move || {
                let r = c_read_raw;
                let mut w = c_write_raw;
                let mut moved_w = None;
                if w == 3 {
                    let fresh = dup(w)
                        .map_err(|e| std::io::Error::from_raw_os_error(e as i32))?;
                    moved_w = Some(fresh);
                    w = fresh;
                }
                if r != 3 {
                    dup2(r, 3)
                        .map_err(|e| std::io::Error::from_raw_os_error(e as i32))?;
                }
                if w != 4 {
                    dup2(w, 4)
                        .map_err(|e| std::io::Error::from_raw_os_error(e as i32))?;
                }
                fcntl(3, FcntlArg::F_SETFD(FdFlag::empty()))
                    .map_err(|e| std::io::Error::from_raw_os_error(e as i32))?;
                fcntl(4, FcntlArg::F_SETFD(FdFlag::empty()))
                    .map_err(|e| std::io::Error::from_raw_os_error(e as i32))?;
                if r > 4 {
                    let _ = close(r);
                }
                if w > 4 {
                    let _ = close(w);
                }
                if let Some(orig) = moved_w {
                    if orig != w && orig > 4 {
                        let _ = close(orig);
                    }
                }
                Ok(())
            });
        }

        let mut chrome_child = match cmd.spawn() {
            Ok(child) => child,
            Err(err) => {
                proxy.shutdown().await;
                if let Some(mut x) = xvfb {
                    x.shutdown().await;
                }
                let vault_seal = Arc::clone(vault);
                let mounted_seal = mounted.clone();
                let _ = tokio::task::spawn_blocking(move || vault_seal.seal_profile(&mounted_seal))
                    .await;
                return Err(LauncherError::Io(err));
            }
        };

        // Drain Chrome stderr asynchronously so the pipe never stalls and startup crashes log clearly.
        if let Some(stderr) = chrome_child.stderr.take() {
            tokio::spawn(async move {
                use tokio::io::{AsyncBufReadExt, BufReader};
                let mut lines = BufReader::new(stderr).lines();
                let mut logged = 0usize;
                while let Ok(Some(line)) = lines.next_line().await {
                    if logged < 12
                        && (line.contains("FATAL")
                            || line.contains("sandbox")
                            || line.contains("crash")
                            || line.contains("ERROR:content")
                            || line.contains("Zygote")
                            || line.contains("No space"))
                    {
                        warn!(target: "kira_cdp::chrome", "{line}");
                        logged += 1;
                    }
                }
            });
        }

        // Close child pipe ends in parent immediately so EOF works when Chrome exits.
        drop(chrome_read);
        drop(chrome_write);

        let cdp = CdpClient::from_pipe_fds(parent_write, parent_read)?;

        Ok(Self {
            cdp,
            mounted,
            proxy: Some(proxy),
            xvfb,
            chrome_child,
            last_activity: Mutex::new(Instant::now()),
        })
    }

    /// Returns `true` while both the Chrome child process and its CDP transport are still live.
    pub fn is_alive(&mut self) -> bool {
        if self.cdp.is_closed() {
            return false;
        }
        matches!(self.chrome_child.try_wait(), Ok(None))
    }

    pub async fn touch_activity(&self) {
        *self.last_activity.lock().await = Instant::now();
    }

    pub async fn idle_duration(&self) -> Duration {
        self.last_activity.lock().await.elapsed()
    }

    /// Gracefully closes Chrome, seals the encrypted profile back to disk, shuts down the
    /// loopback SSRF proxy and optional Xvfb, returning runtime RAM usage to 0 MB.
    pub async fn hibernate(mut self, vault: &Arc<ProfileVault>) -> Result<(), LauncherError> {
        let _ = tokio::time::timeout(
            Duration::from_secs(3),
            self.cdp.send("Browser.close", serde_json::json!({})),
        )
        .await;
        self.cdp.shutdown().await;

        if tokio::time::timeout(Duration::from_secs(5), self.chrome_child.wait())
            .await
            .is_err()
        {
            warn!("Chrome did not exit cleanly within 5s; forcing kill before profile seal");
            let _ = self.chrome_child.start_kill();
            let _ = tokio::time::timeout(Duration::from_secs(3), self.chrome_child.wait()).await;
        }

        if let Some(proxy) = self.proxy.take() {
            proxy.shutdown().await;
        }
        if let Some(mut xvfb) = self.xvfb.take() {
            xvfb.shutdown().await;
        }
        let vault_seal = Arc::clone(vault);
        let mounted_seal = self.mounted.clone();
        tokio::task::spawn_blocking(move || vault_seal.seal_profile(&mounted_seal))
            .await
            .map_err(|e| LauncherError::Pipe(format!("profile seal task failed: {e}")))??;
        Ok(())
    }
}

impl Drop for RunningBrowser {
    fn drop(&mut self) {
        let _ = self.chrome_child.start_kill();
        let _ = self.chrome_child.try_wait();
    }
}

/// Evaluates whether an idle session should hibernate now.
pub fn should_hibernate(idle_elapsed: Duration, threshold: Duration, takeover_active: bool) -> bool {
    if takeover_active {
        // Never abruptly kill a live human login session; apply a generous 3x safety ceiling.
        return idle_elapsed >= threshold.saturating_mul(3);
    }
    idle_elapsed >= threshold
}

#[cfg(not(target_os = "linux"))]
fn set_cloexec(fd: &OwnedFd) -> Result<(), LauncherError> {
    fcntl(fd.as_raw_fd(), FcntlArg::F_SETFD(FdFlag::FD_CLOEXEC))
        .map_err(|e| LauncherError::Pipe(format!("F_SETFD(FD_CLOEXEC) failed: {e}")))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::profile_vault::{VaultBackend, VaultMasterKey};
    use tempfile::TempDir;

    #[test]
    fn chrome_args_enforce_pipe_ssrf_proxy_ram_limits_and_zero_tcp_debug_port() {
        let v_dir = TempDir::new().unwrap();
        let r_dir = TempDir::new().unwrap();
        let vault = ProfileVault::new(
            v_dir.path(),
            r_dir.path(),
            VaultMasterKey::generate(),
            VaultBackend::EncryptedTarTmpfs,
        )
        .unwrap();
        let key = ProfileKey::new("space1", "prof1").unwrap();
        let mounted = vault.open_profile(&key).unwrap();
        let cfg = LauncherConfig::default();

        let args = build_chrome_args(&mounted, 41234, &cfg);

        assert!(args.iter().any(|a| a == "--remote-debugging-pipe"));
        assert!(args.iter().all(|a| !a.starts_with("--remote-debugging-port")));
        assert!(args.iter().any(|a| a == "--password-store=basic"));
        assert!(args.iter().any(|a| a == "--proxy-server=http://127.0.0.1:41234"));
        assert!(args.iter().any(|a| a == "--proxy-bypass-list=<-loopback>"));
        assert!(args
            .iter()
            .any(|a| a == "--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE 127.0.0.1"));
        assert!(args
            .iter()
            .any(|a| a == "--force-webrtc-ip-handling-policy=disable_non_proxied_udp"));
        assert!(args.iter().any(|a| a == "--disable-quic"));
        assert!(args.iter().any(|a| a == "--disable-dev-shm-usage"));
        assert!(args.iter().any(|a| a == "--disable-gpu"));
        assert!(args.iter().any(|a| a == "--renderer-process-limit=2"));
        assert!(args
            .iter()
            .any(|a| a == "--js-flags=--max-old-space-size=384"));
        assert!(args
            .iter()
            .any(|a| a.starts_with("--user-data-dir=")));
        assert!(args
            .iter()
            .any(|a| a.starts_with("--disk-cache-dir=")));

        let xvfb = build_xvfb_args(":99", "1280x960x24");
        assert_eq!(
            xvfb,
            vec![":99", "-screen", "0", "1280x960x24", "-nolisten", "tcp", "-noreset"]
        );

        let _ = vault.delete_profile(&key, Some(&mounted));
    }

    #[test]
    fn hibernation_policy_respects_idle_threshold_and_human_takeover() {
        let threshold = Duration::from_secs(12 * 60);
        assert!(!should_hibernate(Duration::from_secs(60), threshold, false));
        assert!(should_hibernate(Duration::from_secs(12 * 60), threshold, false));
        assert!(!should_hibernate(Duration::from_secs(12 * 60), threshold, true));
        assert!(should_hibernate(Duration::from_secs(36 * 60), threshold, true));
    }
}
