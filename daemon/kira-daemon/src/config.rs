use serde::{Deserialize, Serialize};
use std::net::SocketAddr;
use std::path::PathBuf;

pub const DAEMON_VERSION: &str = env!("CARGO_PKG_VERSION");
pub const DAEMON_BUILD_ID: &str = env!("KIRA_DAEMON_BUILD_ID");
pub const DAEMON_LONG_VERSION: &str =
    concat!(env!("CARGO_PKG_VERSION"), " (", env!("KIRA_DAEMON_BUILD_ID"), ")");
pub const DEFAULT_BIND_ADDR: &str = "0.0.0.0:8443";
pub const DEFAULT_OLLAMA_URL: &str = "http://127.0.0.1:11434";
pub const DEFAULT_RELAY_URL: &str = "https://kira-daemon-relay.abdofahmymr14.workers.dev";
pub const MDNS_SERVICE_TYPE: &str = "_kirad._tcp.local.";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct DaemonConfig {
    pub bind_addr: SocketAddr,
    pub data_dir: PathBuf,
    pub label: String,
    pub enable_mdns: bool,
    pub extra_sans: Vec<String>,
    pub public_host: Option<String>,
    #[serde(default)]
    pub relay_url: Option<String>,
    #[serde(default)]
    pub behind_proxy: bool,
    pub debug_logs_token: Option<String>,
    pub ollama_base_url: String,
    #[serde(default)]
    pub browser_proxy: Option<String>,
    pub release_pubkey_hex: Option<String>,
    pub db_encryption_key_hex: Option<String>,
}

impl DaemonConfig {
    pub fn default_data_dir() -> PathBuf {
        if let Ok(dir) = std::env::var("KIRA_DAEMON_DATA_DIR") {
            if !dir.trim().is_empty() {
                return PathBuf::from(dir);
            }
        }
        if let Ok(home) = std::env::var("HOME") {
            return PathBuf::from(home).join(".kira-daemon");
        }
        PathBuf::from("./.kira-daemon")
    }

    pub fn default_label() -> String {
        if let Ok(host) = std::env::var("HOSTNAME") {
            let trimmed = host.trim();
            if !trimmed.is_empty() {
                return trimmed.to_string();
            }
        }
        if let Ok(contents) = std::fs::read_to_string("/etc/hostname") {
            let trimmed = contents.trim();
            if !trimmed.is_empty() {
                return trimmed.to_string();
            }
        }
        "kira-daemon".to_string()
    }

    pub fn db_path(&self) -> PathBuf {
        self.data_dir.join("kira-daemon.sqlite")
    }

    pub fn host_key_path(&self) -> PathBuf {
        self.data_dir.join("host_identity.key")
    }

    pub fn tls_cert_path(&self) -> PathBuf {
        self.data_dir.join("tls_cert.pem")
    }

    pub fn tls_key_path(&self) -> PathBuf {
        self.data_dir.join("tls_key.pem")
    }

    pub fn vault_meta_path(&self) -> PathBuf {
        self.data_dir.join("vault.json")
    }

    pub fn os_arch() -> String {
        format!("{}-{}", std::env::consts::OS, std::env::consts::ARCH)
    }

    /// Collects non-secret host SANs (localhost, loopback, hostname, `.local`, LAN IPs, Tailscale IPs, plus extras).
    pub fn collect_sans(&self) -> Vec<String> {
        let mut sans = vec![
            "localhost".to_string(),
            "127.0.0.1".to_string(),
            "::1".to_string(),
        ];

        let host = Self::default_label();
        if !host.is_empty() && host != "localhost" {
            sans.push(host.clone());
            if !host.ends_with(".local") && !host.contains('.') {
                sans.push(format!("{host}.local"));
            }
        }

        if let Some(lan_ip) = detect_primary_lan_ip() {
            sans.push(lan_ip);
        }
        for ts in detect_tailscale_addresses() {
            sans.push(ts);
        }
        if let Some(public_host) = self
            .public_host
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            sans.push(public_host.to_string());
        }
        for extra in &self.extra_sans {
            let trimmed = extra.trim();
            if !trimmed.is_empty() {
                sans.push(trimmed.to_string());
            }
        }

        sans.sort();
        sans.dedup();
        sans
    }
}

/// Detects the primary non-loopback IPv4 LAN address via a non-transmitting UDP route probe.
pub fn detect_primary_lan_ip() -> Option<String> {
    let socket = std::net::UdpSocket::bind("0.0.0.0:0").ok()?;
    socket.connect("1.1.1.1:80").ok()?;
    let ip = socket.local_addr().ok()?.ip();
    if ip.is_loopback() || ip.is_unspecified() {
        None
    } else {
        Some(ip.to_string())
    }
}

/// Best-effort detection of Tailscale IPv4 / MagicDNS names (no error if Tailscale is absent).
pub fn detect_tailscale_addresses() -> Vec<String> {
    let mut out = Vec::new();
    if let Ok(output) = std::process::Command::new("tailscale")
        .args(["ip", "-4"])
        .output()
    {
        if output.status.success() {
            if let Ok(text) = String::from_utf8(output.stdout) {
                for line in text.lines() {
                    let ip = line.trim();
                    if !ip.is_empty() {
                        out.push(ip.to_string());
                    }
                }
            }
        }
    }
    if let Ok(output) = std::process::Command::new("tailscale")
        .args(["status", "--json"])
        .output()
    {
        if output.status.success() {
            if let Ok(v) = serde_json::from_slice::<serde_json::Value>(&output.stdout) {
                if let Some(dns) = v
                    .get("Self")
                    .and_then(|s| s.get("DNSName"))
                    .and_then(|d| d.as_str())
                {
                    let clean = dns.trim_end_matches('.');
                    if !clean.is_empty() {
                        out.push(clean.to_string());
                    }
                }
            }
        }
    }
    out
}

/// Best-effort discovery of useful local services (Ollama, Docker, Node/npx, uv/uvx, Tailscale).
pub fn detect_local_services(ollama_base_url: &str) -> Vec<String> {
    let mut services = Vec::new();
    for (bin, label) in [
        ("docker", "docker"),
        ("npx", "npx"),
        ("uvx", "uvx"),
        ("tailscale", "tailscale"),
        ("chromium", "chromium"),
        ("google-chrome", "chrome"),
    ] {
        if command_exists(bin) {
            services.push(label.to_string());
        }
    }
    // Check if local Ollama loopback TCP port responds quickly without blocking startup.
    if let Ok(url) = url::Url::parse(ollama_base_url) {
        if let (Some(host), Some(port)) = (url.host_str(), url.port_or_known_default()) {
            let addr = format!("{host}:{port}");
            if let Ok(mut addrs) = std::net::ToSocketAddrs::to_socket_addrs(&addr.as_str()) {
                if let Some(sock) = addrs.next() {
                    if std::net::TcpStream::connect_timeout(
                        &sock,
                        std::time::Duration::from_millis(80),
                    )
                    .is_ok()
                    {
                        services.push("ollama".to_string());
                    }
                }
            }
        }
    }
    services.sort();
    services.dedup();
    services
}

fn command_exists(bin: &str) -> bool {
    let Some(path_var) = std::env::var_os("PATH") else {
        return false;
    };
    for dir in std::env::split_paths(&path_var) {
        let candidate = dir.join(bin);
        if candidate.is_file() {
            return true;
        }
    }
    false
}
