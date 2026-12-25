use crate::config::{
    detect_local_services, detect_primary_lan_ip, detect_tailscale_addresses, DaemonConfig,
    DAEMON_BUILD_ID, DAEMON_LONG_VERSION, DAEMON_VERSION, DEFAULT_BIND_ADDR, DEFAULT_OLLAMA_URL,
    DEFAULT_RELAY_URL,
};
use crate::crypto::{
    now_unix_secs, DaemonVault, HostIdentity, TlsMaterial, VaultMetadata, PAIRING_NONCE_TTL_SECS,
};
use crate::db::DaemonDb;
use crate::server::{serve, AppState};
use clap::{Parser, Subcommand};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::io::Read;
use std::net::SocketAddr;
use std::path::PathBuf;
use std::sync::Arc;
use zeroize::Zeroizing;

#[derive(Debug, Parser)]
#[command(
    name = "kira-daemon",
    version = DAEMON_LONG_VERSION,
    about = "Kira Bot 24/7 self-hosted companion daemon"
)]
pub struct Cli {
    /// Runs built-in cryptographic, SQLite WAL/FULL, and TLS self-checks and exits 0 if healthy.
    #[arg(long = "self-check", global = true)]
    pub self_check: bool,

    #[command(subcommand)]
    pub command: Option<Commands>,
}

#[derive(Debug, Subcommand)]
pub enum Commands {
    /// Starts the HTTPS + multiplexed WebSocket daemon, 24/7 routine scheduler, and MCP supervisor.
    Serve {
        #[arg(long, default_value = DEFAULT_BIND_ADDR, env = "KIRA_DAEMON_BIND")]
        bind: SocketAddr,
        #[arg(long, env = "KIRA_DAEMON_DATA_DIR")]
        data_dir: Option<PathBuf>,
        #[arg(long, env = "KIRA_DAEMON_LABEL")]
        label: Option<String>,
        #[arg(long)]
        no_mdns: bool,
        #[arg(long = "san")]
        sans: Vec<String>,
        #[arg(long, env = "KIRA_PUBLIC_HOST")]
        public_host: Option<String>,
        /// Listen on plain HTTP behind a TLS-terminating reverse proxy (e.g. Oblien Preview URL, Cloudflare Tunnel, nginx). Ed25519 auth & E2EE remain enforced.
        #[arg(long, env = "KIRA_BEHIND_PROXY")]
        behind_proxy: bool,
        /// Optional Kira Link E2EE relay base URL (defaults to Kira's zero-knowledge relay; pass `none` or `--no-relay` to disable).
        #[arg(long, env = "KIRA_RELAY_URL")]
        relay_url: Option<String>,
        /// Disable outbound Kira Link E2EE relay connectivity (use direct LAN / Tailscale / reverse proxy only).
        #[arg(long, env = "KIRA_NO_RELAY")]
        no_relay: bool,
        #[arg(long, env = "KIRA_DAEMON_DEBUG_LOGS_TOKEN")]
        debug_logs_token: Option<String>,
        #[arg(long, default_value = DEFAULT_OLLAMA_URL, env = "KIRA_OLLAMA_URL")]
        ollama_url: String,
        /// Optional outbound HTTP or SOCKS5 proxy for the daemon's Chrome browser (e.g. `http://user:pass@host:port` or `socks5://host:port`).
        #[arg(long, env = "KIRA_BROWSER_PROXY")]
        browser_proxy: Option<String>,
        #[arg(long, env = "KIRA_RELEASE_PUBKEY_HEX")]
        release_pubkey: Option<String>,
        #[arg(long, env = "KIRA_DB_KEY_HEX")]
        db_key_hex: Option<String>,
    },

    /// Initializes host identity, SPKI-pinned TLS certificate, database, and mints a 5-min pairing nonce.
    Init {
        /// Outputs machine-readable JSON pairing bundle (`BootstrapBundle`) to stdout.
        #[arg(long)]
        bootstrap_json: bool,
        #[arg(long, default_value = DEFAULT_BIND_ADDR, env = "KIRA_DAEMON_BIND")]
        bind: SocketAddr,
        #[arg(long, env = "KIRA_DAEMON_DATA_DIR")]
        data_dir: Option<PathBuf>,
        #[arg(long, env = "KIRA_DAEMON_LABEL")]
        label: Option<String>,
        #[arg(long = "san")]
        sans: Vec<String>,
        #[arg(long, env = "KIRA_PUBLIC_HOST")]
        public_host: Option<String>,
        /// Emit a CA-verified reverse-proxy pairing bundle (`tlsMode=ca`, `&tls=ca`) for Oblien/Cloudflare/nginx frontends.
        #[arg(long, env = "KIRA_BEHIND_PROXY")]
        behind_proxy: bool,
        /// Optional Kira Link E2EE relay base URL embedded in the pairing URI (`&relay=`); defaults to Kira's zero-knowledge relay unless `--no-relay` or `KIRA_RELAY_URL=none` is set.
        #[arg(long, env = "KIRA_RELAY_URL")]
        relay_url: Option<String>,
        /// Disable embedding the default Kira Link E2EE relay URL in the pairing URI.
        #[arg(long, env = "KIRA_NO_RELAY")]
        no_relay: bool,
        #[arg(long, default_value = DEFAULT_OLLAMA_URL, env = "KIRA_OLLAMA_URL")]
        ollama_url: String,
        /// Optional passphrase env var name to initialize an Argon2id-wrapped vault (`vault.json`).
        #[arg(long)]
        passphrase_env: Option<String>,
    },

    /// Verifies and unlocks an Argon2id-protected daemon vault (never stores K_presence).
    Unlock {
        #[arg(long, env = "KIRA_DAEMON_DATA_DIR")]
        data_dir: Option<PathBuf>,
        #[arg(long)]
        passphrase_env: Option<String>,
        #[arg(long)]
        passphrase_stdin: bool,
    },

    /// Runs the built-in self-hosted zero-knowledge Kira Link E2EE relay (`kira-link-v1`).
    Relay {
        #[arg(long, default_value = "0.0.0.0:8787", env = "KIRA_RELAY_BIND")]
        bind: SocketAddr,
    },

    /// Runs built-in self-checks (equivalent to `--self-check`).
    SelfCheck,
}

fn default_tls_mode() -> String {
    "spki".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BootstrapBundle {
    pub node_id: String,
    pub label: String,
    pub version: String,
    #[serde(default)]
    pub build_id: String,
    pub os_arch: String,
    pub endpoint_url: String,
    pub tailscale_url: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub relay_url: Option<String>,
    pub spki_sha256: String,
    #[serde(default = "default_tls_mode")]
    pub tls_mode: String,
    pub host_pubkey_hex: String,
    pub pairing_nonce: String,
    pub expires_at_secs: i64,
    pub pairing_url: String,
    pub detected_services: Vec<String>,
}

pub async fn run_cli(cli: Cli) -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    if cli.self_check {
        return run_self_check();
    }

    match cli.command {
        Some(Commands::SelfCheck) => run_self_check(),
        Some(Commands::Relay { bind }) => crate::relay::serve_relay(bind).await,
        Some(Commands::Init {
            bootstrap_json,
            bind,
            data_dir,
            label,
            sans,
            public_host,
            behind_proxy,
            relay_url,
            no_relay,
            ollama_url,
            passphrase_env,
        }) => {
            let norm_public = normalize_optional_string(public_host);
            let norm_relay = resolve_relay_url(relay_url, no_relay);
            let effective_proxy = behind_proxy
                || norm_public
                    .as_deref()
                    .map(|h| h.starts_with("https://"))
                    .unwrap_or(false);
            let cfg = DaemonConfig {
                bind_addr: bind,
                data_dir: data_dir.unwrap_or_else(DaemonConfig::default_data_dir),
                label: label.unwrap_or_else(DaemonConfig::default_label),
                enable_mdns: false,
                extra_sans: sans,
                public_host: norm_public,
                behind_proxy: effective_proxy,
                relay_url: norm_relay,
                debug_logs_token: None,
                ollama_base_url: ollama_url,
                browser_proxy: None,
                release_pubkey_hex: None,
                db_encryption_key_hex: None,
            };
            let bundle = init_daemon(&cfg, passphrase_env.as_deref()).await?;
            if bootstrap_json {
                println!("{}", serde_json::to_string(&bundle)?);
            } else {
                println!("Kira Daemon initialized!");
                println!("  Node ID:     {}", bundle.node_id);
                println!("  Endpoint:    {}", bundle.endpoint_url);
                if let Some(ts) = &bundle.tailscale_url {
                    println!("  Tailscale:   {ts}");
                }
                if let Some(relay) = &bundle.relay_url {
                    println!("  Kira Link:   {relay}");
                }
                println!("  SPKI SHA256: {}", bundle.spki_sha256);
                println!("  Pairing URL: {}", bundle.pairing_url);
            }
            Ok(())
        }
        Some(Commands::Unlock {
            data_dir,
            passphrase_env,
            passphrase_stdin,
        }) => {
            let dir = data_dir.unwrap_or_else(DaemonConfig::default_data_dir);
            let identity = HostIdentity::load_or_generate(&dir.join("host_identity.key"))?;
            let meta_path = dir.join("vault.json");
            if !meta_path.exists() {
                return Err("vault.json not found; daemon is using local-key mode or not initialized".into());
            }
            let meta: VaultMetadata = serde_json::from_str(&std::fs::read_to_string(&meta_path)?)?;
            let pass = read_passphrase(passphrase_env.as_deref(), passphrase_stdin)?;
            let vault = DaemonVault::new_locked(identity.node_id.clone());
            vault.unlock_with_passphrase(&meta, &pass)?;
            println!(
                "{}",
                json!({
                    "status": "unlocked",
                    "nodeId": identity.node_id,
                    "mode": meta.mode,
                })
            );
            Ok(())
        }
        Some(Commands::Serve {
            bind,
            data_dir,
            label,
            no_mdns,
            sans,
            public_host,
            behind_proxy,
            relay_url,
            no_relay,
            debug_logs_token,
            ollama_url,
            browser_proxy,
            release_pubkey,
            db_key_hex,
        }) => {
            let cfg = DaemonConfig {
                bind_addr: bind,
                data_dir: data_dir.unwrap_or_else(DaemonConfig::default_data_dir),
                label: label.unwrap_or_else(DaemonConfig::default_label),
                enable_mdns: !no_mdns,
                extra_sans: sans,
                public_host: normalize_optional_string(public_host),
                behind_proxy,
                relay_url: resolve_relay_url(relay_url, no_relay),
                debug_logs_token: normalize_optional_string(debug_logs_token),
                ollama_base_url: ollama_url,
                browser_proxy: normalize_optional_string(browser_proxy),
                release_pubkey_hex: release_pubkey,
                db_encryption_key_hex: db_key_hex,
            };
            ensure_private_data_dir(&cfg.data_dir)?;
            let identity = HostIdentity::load_or_generate(&cfg.host_key_path())?;
            let db = DaemonDb::open_file(&cfg.db_path(), cfg.db_encryption_key_hex.as_deref())?;
            let allow_regenerate = db.list_paired_devices().await?.is_empty();
            let collected_sans = cfg.collect_sans();
            let tls = TlsMaterial::load_or_generate(
                &cfg.tls_cert_path(),
                &cfg.tls_key_path(),
                &identity.node_id,
                &collected_sans,
                allow_regenerate,
            )?;
            let vault = Arc::new(DaemonVault::load_or_init_local(
                &cfg.data_dir,
                &identity.node_id,
            )?);
            let browser_handler: Option<Arc<dyn crate::browser_hook::DaemonBrowserHandler>> =
                match vault.derive_subkey("browser-profiles", "kira-cdp") {
                    Ok(subkey) => {
                        let vault_dir = cfg.data_dir.join("browser_profiles");
                        let tmpfs_dir = std::env::var_os("XDG_RUNTIME_DIR")
                            .filter(|v| !v.is_empty())
                            .map(|dir| PathBuf::from(dir).join("kira-browser"))
                            .unwrap_or_else(|| cfg.data_dir.join("browser_runtime"));
                        match kira_cdp::profile_vault::ProfileVault::new(
                            vault_dir,
                            tmpfs_dir,
                            kira_cdp::profile_vault::VaultMasterKey::from_bytes(*subkey),
                            kira_cdp::profile_vault::VaultBackend::Auto,
                        ) {
                            Ok(profile_vault) => {
                                let mut launcher_cfg = kira_cdp::launcher::LauncherConfig::default();
                                launcher_cfg.ssrf_policy.blocked_ports.insert(cfg.bind_addr.port());
                                launcher_cfg.ssrf_policy.blocked_ports.insert(8443);
                                if let Some(ref proxy) = cfg.browser_proxy {
                                    launcher_cfg.ssrf_policy.upstream_proxy = Some(proxy.clone());
                                }
                                let service = kira_cdp::session::BrowserService::new(
                                    Arc::new(profile_vault),
                                    launcher_cfg,
                                    None,
                                );
                                let _hibernation = service
                                    .spawn_hibernation_loop(std::time::Duration::from_secs(60));
                                Some(Arc::new(crate::browser_hook::KiraCdpBrowserHandler::new(
                                    service,
                                )))
                            }
                            Err(err) => {
                                tracing::warn!(error = %err, "failed to initialize kira-cdp profile vault; browser disabled");
                                None
                            }
                        }
                    }
                    Err(err) => {
                        tracing::warn!(error = %err, "vault locked; kira-cdp browser handler disabled");
                        None
                    }
                };
            let state = AppState::new(cfg, identity, tls, vault, db, browser_handler);
            serve(state).await
        }
        None => {
            println!("Use `kira-daemon serve`, `kira-daemon init --bootstrap-json`, `kira-daemon unlock`, or `kira-daemon --self-check`.");
            Ok(())
        }
    }
}

pub async fn init_daemon(
    cfg: &DaemonConfig,
    passphrase_env: Option<&str>,
) -> Result<BootstrapBundle, Box<dyn std::error::Error + Send + Sync>> {
    ensure_private_data_dir(&cfg.data_dir)?;
    let identity = HostIdentity::load_or_generate(&cfg.host_key_path())?;
    let db = DaemonDb::open_file(&cfg.db_path(), cfg.db_encryption_key_hex.as_deref())?;
    let allow_regenerate = db.list_paired_devices().await?.is_empty();
    let sans = cfg.collect_sans();
    let tls = TlsMaterial::load_or_generate(
        &cfg.tls_cert_path(),
        &cfg.tls_key_path(),
        &identity.node_id,
        &sans,
        allow_regenerate,
    )?;

    if let Some(env_name) = passphrase_env {
        let pass = Zeroizing::new(std::env::var(env_name)?);
        let (_vault, meta) =
            DaemonVault::init_with_passphrase(&identity.node_id, &pass, 65_536, 3, 1)?;
        std::fs::write(cfg.vault_meta_path(), serde_json::to_vec_pretty(&meta)?)?;
    } else {
        let _ = DaemonVault::load_or_init_local(&cfg.data_dir, &identity.node_id)?;
    }

    let nonces = crate::crypto::PairingNonceStore::new();
    let minted = nonces.mint(now_unix_secs(), PAIRING_NONCE_TTL_SECS);
    db.upsert_meta(
        "bootstrap_pairing_nonce".to_string(),
        json!({
            "nonce": minted.nonce,
            "expires_at_secs": minted.expires_at_secs,
        })
        .to_string(),
    )
    .await?;

    let port = cfg.bind_addr.port();
    let ts_addrs = detect_tailscale_addresses();
    let tailscale_url = ts_addrs.first().map(|h| format_https_endpoint(h, port));
    let explicit_public = cfg
        .public_host
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToString::to_string);
    let used_public_or_tailscale = explicit_public.is_some() || !ts_addrs.is_empty();
    let primary_host = explicit_public
        .or_else(|| ts_addrs.first().cloned())
        .or_else(detect_primary_lan_ip)
        .unwrap_or_else(|| "127.0.0.1".to_string());
    let norm_relay = cfg
        .relay_url
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.trim_end_matches('/').to_string());
    if !used_public_or_tailscale && norm_relay.is_none() && is_rfc1918_or_loopback(&primary_host) {
        eprintln!(
            "WARNING: kira-daemon chose private/loopback host '{primary_host}'. Phones outside this LAN will time out unless you configure --relay-url / KIRA_RELAY_URL (recommended for NAT/Oblien), --public-host / KIRA_PUBLIC_HOST, or Tailscale."
        );
    }
    let endpoint_url = if primary_host.starts_with("https://") || primary_host.starts_with("http://") {
        primary_host.trim_end_matches('/').to_string()
    } else if cfg.behind_proxy {
        format!("https://{}", primary_host.trim_end_matches('/'))
    } else {
        format_https_endpoint(&primary_host, port)
    };
    let tls_mode = if cfg.behind_proxy { "ca" } else { "spki" }.to_string();

    let mut pairing_url = url::Url::parse("kira://pair")?;
    {
        let mut qp = pairing_url.query_pairs_mut();
        qp.append_pair("url", &endpoint_url)
            .append_pair("node", &identity.node_id)
            .append_pair("label", &cfg.label)
            .append_pair("spki", &tls.spki_sha256)
            .append_pair("pubkey", &identity.pubkey_hex)
            .append_pair("nonce", &minted.nonce);
        if tls_mode == "ca" {
            qp.append_pair("tls", "ca");
        }
        if let Some(ref relay) = norm_relay {
            qp.append_pair("relay", relay);
        }
    }

    Ok(BootstrapBundle {
        node_id: identity.node_id,
        label: cfg.label.clone(),
        version: DAEMON_VERSION.to_string(),
        build_id: DAEMON_BUILD_ID.to_string(),
        os_arch: DaemonConfig::os_arch(),
        endpoint_url,
        tailscale_url,
        relay_url: norm_relay,
        spki_sha256: tls.spki_sha256,
        tls_mode,
        host_pubkey_hex: identity.pubkey_hex,
        pairing_nonce: minted.nonce,
        expires_at_secs: minted.expires_at_secs,
        pairing_url: pairing_url.to_string(),
        detected_services: detect_local_services(&cfg.ollama_base_url),
    })
}

/// Runs deterministic crypto, SQLite WAL/FULL, and rustls ring self-checks (invoked during OTA `--self-check`).
pub fn run_self_check() -> Result<(), Box<dyn std::error::Error + Send + Sync>> {
    #[allow(deprecated)]
    let _ = rustls::crypto::ring::default_provider().install_default();

    // 1. Ed25519 sign + verify
    let id = HostIdentity::from_seed([0x42u8; 32]);
    let sig = id.sign(b"kira-self-check");
    crate::crypto::verify_ed25519_hex(&id.pubkey_hex, b"kira-self-check", &sig)?;

    // 2. XChaCha20-Poly1305 + BLAKE2b vault roundtrip
    let vault = DaemonVault::new_unlocked(id.node_id.clone(), [0x24u8; 32]);
    let sealed = vault.seal_grant("self_check", "byok", b"ok")?;
    let opened = vault.open_grant("self_check", "byok", &sealed)?;
    if opened.as_slice() != b"ok" {
        return Err("vault self-check roundtrip mismatch".into());
    }

    // 3. rcgen TLS + SPKI SHA-256 extraction
    let tls = TlsMaterial::generate(&id.node_id, &["localhost".into(), "127.0.0.1".into()])?;
    if tls.spki_sha256.len() != 64 {
        return Err("SPKI fingerprint length invalid".into());
    }

    // 4. SQLite in-memory WAL/FULL schema check
    let _db = DaemonDb::open_in_memory()?;

    println!(
        "{}",
        json!({
            "status": "ok",
            "version": DAEMON_VERSION,
            "buildId": DAEMON_BUILD_ID,
            "osArch": DaemonConfig::os_arch(),
            "crypto": "ed25519+xchacha20poly1305+blake2b+argon2id+rustls-ring",
            "sqlite": "bundled-wal-full",
        })
    );
    Ok(())
}

fn ensure_private_data_dir(dir: &std::path::Path) -> std::io::Result<()> {
    std::fs::create_dir_all(dir)?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(dir, std::fs::Permissions::from_mode(0o700))?;
    }
    Ok(())
}

fn normalize_optional_string(value: Option<String>) -> Option<String> {
    value
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

fn format_https_endpoint(host: &str, port: u16) -> String {
    let clean = host.trim().trim_matches(|c| c == '[' || c == ']');
    if clean.contains(':') {
        format!("https://[{clean}]:{port}")
    } else {
        format!("https://{clean}:{port}")
    }
}

pub(crate) fn is_rfc1918_or_loopback(host: &str) -> bool {
    let clean = host.trim().trim_matches(|c| c == '[' || c == ']');
    if clean.eq_ignore_ascii_case("localhost") {
        return true;
    }
    match clean.parse::<std::net::IpAddr>() {
        Ok(std::net::IpAddr::V4(v4)) => v4.is_private() || v4.is_loopback(),
        Ok(std::net::IpAddr::V6(v6)) => v6.is_loopback(),
        Err(_) => false,
    }
}

fn read_passphrase(
    env_var: Option<&str>,
    from_stdin: bool,
) -> Result<Zeroizing<String>, Box<dyn std::error::Error + Send + Sync>> {
    if let Some(name) = env_var {
        return Ok(Zeroizing::new(std::env::var(name)?));
    }
    if from_stdin {
        let mut buf = String::new();
        std::io::stdin().read_to_string(&mut buf)?;
        return Ok(Zeroizing::new(buf.trim_end_matches(['\r', '\n']).to_string()));
    }
    Err("specify --passphrase-env <VAR> or --passphrase-stdin".into())
}

fn resolve_relay_url(relay_url: Option<String>, no_relay: bool) -> Option<String> {
    if no_relay {
        return None;
    }
    match relay_url {
        Some(raw) => {
            let trimmed = raw.trim();
            if trimmed.is_empty()
                || trimmed.eq_ignore_ascii_case("none")
                || trimmed.eq_ignore_ascii_case("off")
                || trimmed.eq_ignore_ascii_case("disabled")
                || trimmed == "0"
            {
                None
            } else {
                Some(trimmed.trim_end_matches('/').to_string())
            }
        }
        None => Some(DEFAULT_RELAY_URL.to_string()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn resolve_relay_url_uses_builtin_default_and_honors_overrides() {
        assert_eq!(resolve_relay_url(None, false).as_deref(), Some(DEFAULT_RELAY_URL));
        assert_eq!(
            resolve_relay_url(Some("https://custom-relay.example/".into()), false).as_deref(),
            Some("https://custom-relay.example")
        );
        assert_eq!(resolve_relay_url(None, true), None);
        assert_eq!(resolve_relay_url(Some("none".into()), false), None);
        assert_eq!(resolve_relay_url(Some("off".into()), false), None);
        assert_eq!(resolve_relay_url(Some("".into()), false), None);
    }

    #[tokio::test]
    async fn init_daemon_emits_valid_bootstrap_bundle_with_pairing_uri() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = DaemonConfig {
            bind_addr: "127.0.0.1:8443".parse().unwrap(),
            data_dir: dir.path().to_path_buf(),
            label: "unit-test-box".into(),
            enable_mdns: false,
            extra_sans: vec!["100.64.0.9".into()],
            public_host: Some("203.0.113.42".into()),
            behind_proxy: false,
            relay_url: None,
            debug_logs_token: None,
            ollama_base_url: "http://127.0.0.1:11434".into(),
            browser_proxy: None,
            release_pubkey_hex: None,
            db_encryption_key_hex: None,
        };
        let bundle = init_daemon(&cfg, None).await.expect("init");
        assert!(bundle.node_id.starts_with("node_"));
        assert_eq!(bundle.endpoint_url, "https://203.0.113.42:8443");
        assert_eq!(bundle.spki_sha256.len(), 64);
        assert_eq!(bundle.host_pubkey_hex.len(), 64);
        assert_eq!(bundle.pairing_nonce.len(), 64);
        assert!(bundle.pairing_url.starts_with("kira://pair?"));
        assert!(bundle.pairing_url.contains(&bundle.spki_sha256));

        assert!(is_rfc1918_or_loopback("10.0.0.1"));
        assert!(is_rfc1918_or_loopback("172.16.0.5"));
        assert!(is_rfc1918_or_loopback("172.31.255.1"));
        assert!(is_rfc1918_or_loopback("192.168.1.10"));
        assert!(is_rfc1918_or_loopback("127.0.0.1"));
        assert!(is_rfc1918_or_loopback("::1"));
        assert!(!is_rfc1918_or_loopback("172.32.0.1"));
        assert!(!is_rfc1918_or_loopback("203.0.113.42"));
        assert!(!is_rfc1918_or_loopback("100.64.0.9"));
        assert_eq!(bundle.tls_mode, "spki");
        assert!(!bundle.pairing_url.contains("tls=ca"));
    }

    #[tokio::test]
    async fn init_daemon_behind_proxy_preserves_oblien_preview_url_and_sets_ca_tls_mode() {
        let dir = tempfile::tempdir().unwrap();
        let cfg = DaemonConfig {
            bind_addr: "0.0.0.0:8443".parse().unwrap(),
            data_dir: dir.path().to_path_buf(),
            label: "oblien-box".into(),
            enable_mdns: false,
            extra_sans: vec![],
            public_host: Some("https://a1b2c3.preview.oblien.com/".into()),
            behind_proxy: true,
            relay_url: Some("https://relay.kira.dev/".into()),
            debug_logs_token: None,
            ollama_base_url: "http://127.0.0.1:11434".into(),
            browser_proxy: None,
            release_pubkey_hex: None,
            db_encryption_key_hex: None,
        };
        let bundle = init_daemon(&cfg, None).await.expect("init behind proxy");
        assert_eq!(bundle.endpoint_url, "https://a1b2c3.preview.oblien.com");
        assert_eq!(bundle.tls_mode, "ca");
        assert_eq!(bundle.relay_url.as_deref(), Some("https://relay.kira.dev"));
        assert!(bundle.pairing_url.contains("tls=ca"));
        assert!(bundle.pairing_url.contains("relay=https%3A%2F%2Frelay.kira.dev"));
        assert!(bundle.pairing_url.contains("a1b2c3.preview.oblien.com"));
        assert!(!bundle.pairing_url.contains("8443"));
    }
}
