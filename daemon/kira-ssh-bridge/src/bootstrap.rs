use serde::{Deserialize, Serialize};
use thiserror::Error;

pub const BOOTSTRAP_JSON_BEGIN: &str = "---KIRA_BOOTSTRAP_JSON_BEGIN---";
pub const BOOTSTRAP_JSON_END: &str = "---KIRA_BOOTSTRAP_JSON_END---";
pub const DEFAULT_RELEASE_BASE_URL: &str =
    "https://github.com/kira-bots/kirabot/releases/latest/download";

#[derive(Debug, Error)]
pub enum BootstrapError {
    #[error("invalid bootstrap option '{0}': {1}")]
    InvalidOption(String, String),
    #[error("bootstrap JSON markers not found in remote stdout")]
    MarkersNotFound,
    #[error("failed to parse bootstrap JSON bundle: {0}")]
    InvalidBundleJson(String),
    #[error("missing required field '{0}' in pairing bundle")]
    MissingField(&'static str),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BootstrapOptions {
    #[serde(default = "default_release_base_url", alias = "release_base_url")]
    pub release_base_url: String,
    #[serde(default = "default_port")]
    pub port: u16,
    #[serde(default)]
    pub label: Option<String>,
    #[serde(default, alias = "data_dir")]
    pub data_dir: Option<String>,
    #[serde(default, alias = "expected_release_pubkey_hex")]
    pub expected_release_pubkey_hex: Option<String>,
    #[serde(default, alias = "public_host")]
    pub public_host: Option<String>,
    #[serde(default, alias = "relay_url")]
    pub relay_url: Option<String>,
    #[serde(default = "default_expected_version", alias = "expected_version")]
    pub expected_version: Option<String>,
    #[serde(default, alias = "force_reinstall")]
    pub force_reinstall: bool,
}

fn default_release_base_url() -> String {
    DEFAULT_RELEASE_BASE_URL.to_string()
}

fn default_port() -> u16 {
    8443
}

fn default_expected_version() -> Option<String> {
    Some(env!("CARGO_PKG_VERSION").to_string())
}

impl Default for BootstrapOptions {
    fn default() -> Self {
        Self {
            release_base_url: default_release_base_url(),
            port: default_port(),
            label: None,
            data_dir: None,
            expected_release_pubkey_hex: None,
            public_host: None,
            relay_url: None,
            expected_version: default_expected_version(),
            force_reinstall: false,
        }
    }
}

/// Parsed pairing bundle emitted by `kira-daemon init --bootstrap-json` on the remote host.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PairingBundle {
    #[serde(alias = "node_id")]
    pub node_id: String,
    pub label: String,
    pub version: String,
    #[serde(alias = "os_arch")]
    pub os_arch: String,
    #[serde(alias = "endpoint_url")]
    pub endpoint_url: String,
    #[serde(default, alias = "tailscale_url")]
    pub tailscale_url: Option<String>,
    #[serde(default, alias = "relay_url")]
    pub relay_url: Option<String>,
    #[serde(alias = "spki_sha256")]
    pub spki_sha256: String,
    #[serde(alias = "host_pubkey_hex")]
    pub host_pubkey_hex: String,
    #[serde(alias = "pairing_nonce")]
    pub pairing_nonce: String,
    #[serde(default, alias = "expires_at_secs")]
    pub expires_at_secs: i64,
    #[serde(alias = "pairing_url")]
    pub pairing_url: String,
    #[serde(default, alias = "detected_services")]
    pub detected_services: Vec<String>,
}

/// POSIX single-quote escaping: wraps in `'...'` and replaces `'` with `'\''`.
pub fn shell_quote(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len() + 2);
    out.push('\'');
    for ch in raw.chars() {
        if ch == '\'' {
            out.push_str("'\\''");
        } else {
            out.push(ch);
        }
    }
    out.push('\'');
    out
}

/// XML character-entity escaping for launchd `.plist` string values.
pub fn xml_escape(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&apos;"),
            c => out.push(c),
        }
    }
    out
}

fn is_exact_loopback_http(url: &str) -> bool {
    let Some(rest) = url.strip_prefix("http://") else {
        return false;
    };
    let authority = rest.split('/').next().unwrap_or("");
    if authority.contains('@') {
        return false;
    }
    for host in ["localhost", "127.0.0.1"] {
        if let Some(after_host) = rest.strip_prefix(host) {
            if after_host.is_empty() || after_host.starts_with('/') {
                return true;
            }
            if let Some(port_and_rest) = after_host.strip_prefix(':') {
                let port_str = port_and_rest.split('/').next().unwrap_or("");
                if !port_str.is_empty() && port_str.parse::<u16>().is_ok() {
                    return true;
                }
            }
        }
    }
    false
}

fn validate_safe_url(url: &str) -> Result<(), BootstrapError> {
    if url.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err(BootstrapError::InvalidOption(
            "releaseBaseUrl".into(),
            "must not contain whitespace or control chars".into(),
        ));
    }
    let valid_https = url
        .strip_prefix("https://")
        .is_some_and(|rest| !rest.is_empty() && !rest.starts_with('/'));
    if !(valid_https || is_exact_loopback_http(url)) {
        return Err(BootstrapError::InvalidOption(
            "releaseBaseUrl".into(),
            "must start with https:// (or exact http://localhost[:/] / http://127.0.0.1[:/])".into(),
        ));
    }
    Ok(())
}

fn validate_safe_data_dir(dir: &str) -> Result<(), BootstrapError> {
    if dir.is_empty() {
        return Err(BootstrapError::InvalidOption(
            "dataDir".into(),
            "must not be empty".into(),
        ));
    }
    if dir.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err(BootstrapError::InvalidOption(
            "dataDir".into(),
            "must not contain whitespace, newlines, or control chars".into(),
        ));
    }
    Ok(())
}

/// Generates a safe, idempotent POSIX sh provisioning script that:
/// 1. Detects `uname -sm` (`linux-x86_64`, `linux-aarch64`, `darwin-arm64`, `darwin-x86_64`)
/// 2. Detects init system (`systemd --user`, `systemd`, `launchd`, or standalone)
/// 3. Detects Tailscale IP & MagicDNS name
/// 4. Downloads `kira-daemon` + `SHA256SUMS` and verifies SHA-256 checksum & `--self-check`
/// 5. Installs hardened service unit (`NoNewPrivileges=true`, `ProtectSystem=strict`, `PrivateTmp=true`, `UMask=0077`)
/// 6. Runs `kira-daemon init --bootstrap-json` and emits demarcated JSON markers
pub fn generate_bootstrap_script(opts: &BootstrapOptions) -> Result<String, BootstrapError> {
    validate_safe_url(&opts.release_base_url)?;
    if opts.port == 0 {
        return Err(BootstrapError::InvalidOption(
            "port".into(),
            "port must be 1..=65535".into(),
        ));
    }

    let base_url_q = shell_quote(opts.release_base_url.trim_end_matches('/'));
    let bind_q = shell_quote(&format!("0.0.0.0:{}", opts.port));
    let label_arg = match opts.label.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        Some(lbl) => format!("--label {}", shell_quote(lbl)),
        None => String::new(),
    };
    let data_dir_block = match opts.data_dir.as_deref() {
        Some(raw) if !raw.is_empty() => {
            validate_safe_data_dir(raw)?;
            format!("KIRA_DATA_DIR={}", shell_quote(raw))
        }
        _ => r#"if [ "$(id -u)" = "0" ]; then
  KIRA_DATA_DIR="/var/lib/kira-daemon"
else
  KIRA_DATA_DIR="$HOME/.kira-daemon"
fi"#
        .to_string(),
    };
    let (release_pubkey_arg, release_pubkey_plist_xml) = match opts
        .expected_release_pubkey_hex
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        Some(hex_key) => {
            if hex_key.len() != 64 || !hex_key.bytes().all(|b| b.is_ascii_hexdigit()) {
                return Err(BootstrapError::InvalidOption(
                    "expectedReleasePubkeyHex".into(),
                    "must be 64 hex chars (32-byte Ed25519 public key)".into(),
                ));
            }
            (
                format!(" --release-pubkey {}", shell_quote(hex_key)),
                format!(
                    "\n    <string>--release-pubkey</string><string>{}</string>",
                    xml_escape(hex_key)
                ),
            )
        }
        None => (String::new(), String::new()),
    };

    let relay_url_arg = match opts
        .relay_url
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        Some(relay) => {
            validate_safe_url(relay)?;
            format!(" --relay-url {}", shell_quote(relay.trim_end_matches('/')))
        }
        None => String::new(),
    };
    let relay_plist_xml = match opts
        .relay_url
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        Some(relay) => format!(
            "\n    <string>--relay-url</string><string>{}</string>",
            xml_escape(relay.trim_end_matches('/'))
        ),
        None => String::new(),
    };

    let public_host_init_block = match opts
        .public_host
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        Some(host) => {
            if host.chars().any(|c| c.is_control() || c.is_whitespace()) {
                return Err(BootstrapError::InvalidOption(
                    "publicHost".into(),
                    "must not contain whitespace or control chars".into(),
                ));
            }
            let host_q = shell_quote(host);
            format!(
                r#"if [ -z "$TS_ARGS" ]; then
  BUNDLE_JSON="$("$BIN_PATH" init --bootstrap-json --bind "$KIRA_BIND" --data-dir "$KIRA_DATA_DIR" {label_arg} --public-host {host_q} --san {host_q}{relay_url_arg})"
else
  # shellcheck disable=SC2086
  BUNDLE_JSON="$("$BIN_PATH" init --bootstrap-json --bind "$KIRA_BIND" --data-dir "$KIRA_DATA_DIR" {label_arg} $TS_ARGS{relay_url_arg})"
fi"#
            )
        }
        None => format!(
            r#"# shellcheck disable=SC2086
BUNDLE_JSON="$("$BIN_PATH" init --bootstrap-json --bind "$KIRA_BIND" --data-dir "$KIRA_DATA_DIR" {label_arg} $TS_ARGS{relay_url_arg})""#
        ),
    };

    let expected_version_q = shell_quote(
        opts.expected_version
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(env!("CARGO_PKG_VERSION")),
    );
    let force_reinstall_flag = if opts.force_reinstall { "1" } else { "0" };

    let script = format!(
        r#"#!/bin/sh
set -eu

RELEASE_BASE={base_url_q}
KIRA_PORT={port}
KIRA_BIND={bind_q}
{data_dir_block}
EXPECTED_VER={expected_version_q}
FORCE_REINSTALL={force_reinstall_flag}
if [ "$(id -u)" = "0" ]; then
  BIN_DIR="/opt/kira/bin"
else
  BIN_DIR="$HOME/.local/bin"
fi
BIN_PATH="$BIN_DIR/kira-daemon"
# Reuse existing installed binary location if already present in PATH or alternate bin dir
if [ ! -x "$BIN_PATH" ]; then
  if [ -x "$HOME/.local/bin/kira-daemon" ]; then
    BIN_PATH="$HOME/.local/bin/kira-daemon"
    BIN_DIR="$HOME/.local/bin"
  elif [ -x "/usr/local/bin/kira-daemon" ] && [ -w "/usr/local/bin" ]; then
    BIN_PATH="/usr/local/bin/kira-daemon"
    BIN_DIR="/usr/local/bin"
  fi
fi

xml_escape() {{
  printf '%s' "$1" | sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g' -e 's/"/\&quot;/g' -e "s/'/\&apos;/g"
}}

# 1. Detect OS & architecture via uname -sm
UNAME_SM="$(uname -sm)"
case "$UNAME_SM" in
  "Linux x86_64")  ASSET="kira-daemon-x86_64-unknown-linux-musl" ;;
  "Linux aarch64"|"Linux arm64") ASSET="kira-daemon-aarch64-unknown-linux-musl" ;;
  "Darwin arm64")  ASSET="kira-daemon-aarch64-apple-darwin" ;;
  "Darwin x86_64") ASSET="kira-daemon-x86_64-apple-darwin" ;;
  *) echo "Unsupported platform: $UNAME_SM" >&2; exit 2 ;;
esac

# 2. Detect Tailscale IP / MagicDNS if present
TS_ARGS=""
if command -v tailscale >/dev/null 2>&1; then
  TS_IP="$(tailscale ip -4 2>/dev/null | head -n 1 || true)"
  if [ -n "$TS_IP" ]; then
    TS_ARGS="$TS_ARGS --san $TS_IP"
  fi
  TS_DNS="$(tailscale status --json 2>/dev/null | sed -n 's/.*"DNSName"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n 1 | sed 's/\.$//' || true)"
  if [ -n "$TS_DNS" ]; then
    TS_ARGS="$TS_ARGS --san $TS_DNS"
  fi
fi

# Helper: cleanly stop any running kira-daemon instance before binary swap or restart (avoids ETXTBSY)
stop_existing_daemon() {{
  if [ "$(uname -s)" = "Darwin" ] && [ -f "$HOME/Library/LaunchAgents/dev.kira.daemon.plist" ]; then
    launchctl unload "$HOME/Library/LaunchAgents/dev.kira.daemon.plist" 2>/dev/null || true
  fi
  if command -v systemctl >/dev/null 2>&1; then
    if systemctl --user status kira-daemon.service >/dev/null 2>&1; then
      systemctl --user stop kira-daemon.service 2>/dev/null || true
    fi
    if [ -d /run/systemd/system ] && [ "$(id -u)" = "0" ] && systemctl status kira-daemon.service >/dev/null 2>&1; then
      systemctl stop kira-daemon.service 2>/dev/null || true
    fi
  fi
  if [ -f "$KIRA_DATA_DIR/daemon.pid" ]; then
    OLD_PID="$(cat "$KIRA_DATA_DIR/daemon.pid" 2>/dev/null || true)"
    if [ -n "$OLD_PID" ] && kill -0 "$OLD_PID" 2>/dev/null; then
      kill "$OLD_PID" 2>/dev/null || true
      WAIT_I=0
      while [ "$WAIT_I" -lt 30 ] && kill -0 "$OLD_PID" 2>/dev/null; do
        sleep 0.1
        WAIT_I=$((WAIT_I + 1))
      done
      if kill -0 "$OLD_PID" 2>/dev/null; then
        kill -9 "$OLD_PID" 2>/dev/null || true
      fi
    fi
  fi
}}

# 3. SHA-256 + build-aware upgrade check: fetch SHA256SUMS first so stale same-semver builds ALWAYS upgrade
mkdir -p "$BIN_DIR" "$KIRA_DATA_DIR"
chmod 700 "$KIRA_DATA_DIR"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

hash_file() {{
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{{ print $1 }}'
  else
    shasum -a 256 "$1" | awk '{{ print $1 }}'
  fi
}}

if command -v curl >/dev/null 2>&1; then
  curl -fsSL "$RELEASE_BASE/SHA256SUMS" -o "$TMP_DIR/SHA256SUMS"
elif command -v wget >/dev/null 2>&1; then
  wget -qO "$TMP_DIR/SHA256SUMS" "$RELEASE_BASE/SHA256SUMS"
else
  echo "Neither curl nor wget is installed" >&2
  exit 3
fi

EXPECTED_SHA="$(awk -v f="$ASSET" '$2 == f || $2 == ("*" f) {{ print $1; exit }}' "$TMP_DIR/SHA256SUMS")"
if [ -z "$EXPECTED_SHA" ]; then
  echo "Asset $ASSET not found in SHA256SUMS" >&2
  exit 4
fi

INSTALLED_VER=""
NEED_DOWNLOAD="1"
DAEMON_STATUS="installed"
if [ -x "$BIN_PATH" ]; then
  INSTALLED_VER="$("$BIN_PATH" --version 2>/dev/null | awk '{{ print $2 }}' | tr -d '[:space:]' || true)"
  CURRENT_SHA="$(hash_file "$BIN_PATH" 2>/dev/null || true)"
  if [ "$FORCE_REINSTALL" != "1" ] && [ -n "$CURRENT_SHA" ] && [ "$CURRENT_SHA" = "$EXPECTED_SHA" ]; then
    if "$BIN_PATH" --self-check >/dev/null 2>&1; then
      NEED_DOWNLOAD="0"
      DAEMON_STATUS="up_to_date"
    fi
  elif [ -n "$INSTALLED_VER" ]; then
    DAEMON_STATUS="upgraded"
  fi
fi

if [ "$NEED_DOWNLOAD" = "1" ]; then
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL "$RELEASE_BASE/$ASSET" -o "$TMP_DIR/kira-daemon.new"
  else
    wget -qO "$TMP_DIR/kira-daemon.new" "$RELEASE_BASE/$ASSET"
  fi

  ACTUAL_SHA="$(hash_file "$TMP_DIR/kira-daemon.new")"
  if [ "$ACTUAL_SHA" != "$EXPECTED_SHA" ]; then
    echo "Checksum mismatch for $ASSET: expected $EXPECTED_SHA got $ACTUAL_SHA" >&2
    exit 5
  fi

  chmod 755 "$TMP_DIR/kira-daemon.new"
  "$TMP_DIR/kira-daemon.new" --self-check >/dev/null
  stop_existing_daemon
  if [ -f "$BIN_PATH" ]; then
    mv -f "$BIN_PATH" "$BIN_PATH.prev"
  fi
  mv -f "$TMP_DIR/kira-daemon.new" "$BIN_PATH"
fi

# 4. Initialize identity, TLS cert, DB and mint 5-min single-use pairing nonce (preserves existing data)
{public_host_init_block}

# 5. Detect init system and install/restart hardened service unit
INIT_SYSTEM="standalone"
if [ "$(uname -s)" = "Darwin" ]; then
  INIT_SYSTEM="launchd"
  PLIST_DIR="$HOME/Library/LaunchAgents"
  PLIST_PATH="$PLIST_DIR/dev.kira.daemon.plist"
  mkdir -p "$PLIST_DIR"
  BIN_PATH_XML="$(xml_escape "$BIN_PATH")"
  KIRA_BIND_XML="$(xml_escape "$KIRA_BIND")"
  KIRA_DATA_DIR_XML="$(xml_escape "$KIRA_DATA_DIR")"
  cat > "$PLIST_PATH" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>dev.kira.daemon</string>
  <key>ProgramArguments</key>
  <array>
    <string>$BIN_PATH_XML</string>
    <string>serve</string>
    <string>--bind</string><string>$KIRA_BIND_XML</string>
    <string>--data-dir</string><string>$KIRA_DATA_DIR_XML</string>{release_pubkey_plist_xml}{relay_plist_xml}
  </array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>Umask</key><integer>63</integer>
</dict>
</plist>
EOF
  launchctl unload "$PLIST_PATH" 2>/dev/null || true
  launchctl load -w "$PLIST_PATH" 2>/dev/null || true
elif command -v systemctl >/dev/null 2>&1 && systemctl --user status >/dev/null 2>&1; then
  INIT_SYSTEM="systemd-user"
  UNIT_DIR="$HOME/.config/systemd/user"
  mkdir -p "$UNIT_DIR"
  cat > "$UNIT_DIR/kira-daemon.service" <<EOF
[Unit]
Description=Kira Bot Companion Daemon
After=network-online.target

[Service]
Type=simple
ExecStart=$BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR{release_pubkey_arg}{relay_url_arg}
Restart=on-failure
RestartSec=3
NoNewPrivileges=true
ProtectSystem=strict
ReadWritePaths=$KIRA_DATA_DIR $BIN_DIR
PrivateTmp=true
UMask=0077

[Install]
WantedBy=default.target
EOF
  systemctl --user daemon-reload
  systemctl --user enable kira-daemon.service
  systemctl --user restart kira-daemon.service
elif [ -d /run/systemd/system ] && command -v systemctl >/dev/null 2>&1 && [ "$(id -u)" = "0" ]; then
  INIT_SYSTEM="systemd-system"
  if ! id -u kira >/dev/null 2>&1; then
    if command -v useradd >/dev/null 2>&1; then
      useradd --system --user-group --home-dir "$KIRA_DATA_DIR" --shell /usr/sbin/nologin kira 2>/dev/null || true
    elif command -v adduser >/dev/null 2>&1; then
      adduser --system --group --home "$KIRA_DATA_DIR" kira 2>/dev/null || true
    fi
  fi
  if id -u kira >/dev/null 2>&1; then
    chown -R kira:kira "$KIRA_DATA_DIR"
    if [ "$BIN_DIR" = "/opt/kira/bin" ]; then
      chown -R kira:kira "$BIN_DIR"
      ln -sf "$BIN_PATH" /usr/local/bin/kira-daemon 2>/dev/null || true
    fi
  fi
  cat > /etc/systemd/system/kira-daemon.service <<EOF
[Unit]
Description=Kira Bot Companion Daemon
After=network-online.target

[Service]
Type=simple
User=kira
Group=kira
ExecStart=$BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR{release_pubkey_arg}{relay_url_arg}
Restart=on-failure
RestartSec=3
NoNewPrivileges=true
ProtectSystem=strict
ReadWritePaths=$KIRA_DATA_DIR $BIN_DIR
PrivateTmp=true
UMask=0077

[Install]
WantedBy=multi-user.target
EOF
  systemctl daemon-reload
  systemctl enable kira-daemon.service
  systemctl restart kira-daemon.service
else
  INIT_SYSTEM="standalone"
  stop_existing_daemon
  nohup "$BIN_PATH" serve --bind "$KIRA_BIND" --data-dir "$KIRA_DATA_DIR"{release_pubkey_arg}{relay_url_arg} >> "$KIRA_DATA_DIR/daemon.log" 2>&1 < /dev/null &
  echo $! > "$KIRA_DATA_DIR/daemon.pid"
fi

# Verify daemon is listening on KIRA_PORT before returning pairing bundle (up to 5s)
HEALTH_TRIES=0
while [ "$HEALTH_TRIES" -lt 25 ]; do
  if command -v ss >/dev/null 2>&1 && ss -H -ltn "sport = :$KIRA_PORT" 2>/dev/null | grep -q ":$KIRA_PORT"; then
    break
  elif command -v curl >/dev/null 2>&1 && curl -ksS --max-time 1 "https://127.0.0.1:$KIRA_PORT/v1/host" >/dev/null 2>&1; then
    break
  fi
  sleep 0.2
  HEALTH_TRIES=$((HEALTH_TRIES + 1))
done

# 6. Open OS firewall port automatically on Linux VPS hosts (best-effort)
if [ "$(uname -s)" = "Linux" ]; then
  FW_SUDO=""
  if [ "$(id -u)" = "0" ]; then
    FW_SUDO=""
  elif command -v sudo >/dev/null 2>&1 && sudo -n true 2>/dev/null; then
    FW_SUDO="sudo -n"
  else
    FW_SUDO="SKIP"
  fi
  if [ "$FW_SUDO" != "SKIP" ]; then
    FW_OPENED=""
    if command -v ufw >/dev/null 2>&1 && $FW_SUDO ufw status 2>/dev/null | grep -qi "Status: active"; then
      $FW_SUDO ufw allow "$KIRA_PORT/tcp" >/dev/null 2>&1 && FW_OPENED="ufw" || true
    fi
    if command -v firewall-cmd >/dev/null 2>&1 && $FW_SUDO firewall-cmd --state >/dev/null 2>&1; then
      if $FW_SUDO firewall-cmd --permanent --add-port="$KIRA_PORT/tcp" >/dev/null 2>&1 \
        && $FW_SUDO firewall-cmd --reload >/dev/null 2>&1; then
        FW_OPENED="${{FW_OPENED:+$FW_OPENED,}}firewalld"
      fi
    fi
    if [ -z "$FW_OPENED" ] && command -v iptables >/dev/null 2>&1; then
      if ! $FW_SUDO iptables -C INPUT -p tcp --dport "$KIRA_PORT" -j ACCEPT 2>/dev/null; then
        if $FW_SUDO iptables -S INPUT 2>/dev/null | grep -Eq '(-P INPUT (DROP|REJECT)|-j (DROP|REJECT))'; then
          if $FW_SUDO iptables -I INPUT -p tcp --dport "$KIRA_PORT" -j ACCEPT 2>/dev/null; then
            FW_OPENED="iptables"
            if command -v netfilter-persistent >/dev/null 2>&1; then
              $FW_SUDO netfilter-persistent save >/dev/null 2>&1 || true
            fi
          fi
        fi
      fi
    fi
    if [ -n "$FW_OPENED" ]; then
      echo "KIRA_FIREWALL_OPENED=$FW_OPENED"
    fi
  fi
fi

echo "KIRA_DAEMON_STATUS=$DAEMON_STATUS"
echo "KIRA_PREV_VERSION=$INSTALLED_VER"
echo "KIRA_INIT_SYSTEM=$INIT_SYSTEM"
echo "{begin}"
printf '%s\n' "$BUNDLE_JSON"
echo "{end}"
"#,
        port = opts.port,
        begin = BOOTSTRAP_JSON_BEGIN,
        end = BOOTSTRAP_JSON_END,
    );

    Ok(script)
}

/// Extracts and validates the JSON `PairingBundle` emitted between the bootstrap markers.
pub fn parse_bootstrap_output(stdout: &str) -> Result<PairingBundle, BootstrapError> {
    let start_idx = stdout
        .find(BOOTSTRAP_JSON_BEGIN)
        .ok_or(BootstrapError::MarkersNotFound)?;
    let after_begin = &stdout[start_idx + BOOTSTRAP_JSON_BEGIN.len()..];
    let end_idx = after_begin
        .find(BOOTSTRAP_JSON_END)
        .ok_or(BootstrapError::MarkersNotFound)?;
    let raw_json = after_begin[..end_idx].trim();

    let bundle: PairingBundle = serde_json::from_str(raw_json)
        .map_err(|e| BootstrapError::InvalidBundleJson(e.to_string()))?;

    if bundle.node_id.trim().is_empty() {
        return Err(BootstrapError::MissingField("nodeId"));
    }
    if bundle.spki_sha256.trim().len() != 64 {
        return Err(BootstrapError::MissingField("spkiSha256"));
    }
    if bundle.host_pubkey_hex.trim().len() != 64 {
        return Err(BootstrapError::MissingField("hostPubkeyHex"));
    }
    if bundle.pairing_nonce.trim().is_empty() {
        return Err(BootstrapError::MissingField("pairingNonce"));
    }
    if bundle.endpoint_url.trim().is_empty() {
        return Err(BootstrapError::MissingField("endpointUrl"));
    }
    Ok(bundle)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn generates_hardened_script_and_escapes_shell_injection() {
        let opts = BootstrapOptions {
            release_base_url: "https://releases.example.com/v1".into(),
            port: 9443,
            label: Some("Home's $(rm -rf /)".into()),
            data_dir: None,
            expected_release_pubkey_hex: None,
            public_host: Some("203.0.113.77".into()),
            ..Default::default()
        };
        let script = generate_bootstrap_script(&opts).expect("generate script");
        assert!(script.contains("uname -sm"));
        assert!(script.contains("systemctl --user"));
        assert!(script.contains("launchd"));
        assert!(script.contains("tailscale ip -4"));
        assert!(script.contains("NoNewPrivileges=true"));
        assert!(script.contains("ProtectSystem=strict"));
        assert!(script.contains("kira-daemon"));
        // Label must be safely single-quoted so `$(rm -rf /)` cannot execute.
        assert!(script.contains("--label 'Home'\\''s $(rm -rf /)'"));
        // Public host is passed to init with --public-host and --san when Tailscale is absent.
        assert!(script.contains("--public-host '203.0.113.77' --san '203.0.113.77'"));
        // Auto-opens OS firewall port on Linux VPS hosts and guards systemd check with /run/systemd/system.
        assert!(script.contains("KIRA_PORT=9443"));
        assert!(script.contains("ufw allow \"$KIRA_PORT/tcp\""));
        assert!(script.contains("firewall-cmd --permanent --add-port=\"$KIRA_PORT/tcp\""));
        assert!(script.contains("[ -d /run/systemd/system ]"));

        // Rejects whitespace/control injection in public_host.
        let bad_host = BootstrapOptions {
            public_host: Some("1.2.3.4; rm -rf /".into()),
            ..Default::default()
        };
        assert!(generate_bootstrap_script(&bad_host).is_err());

        // Rejects insecure cleartext remote URL.
        let bad = BootstrapOptions {
            release_base_url: "http://evil.example.com/bin".into(),
            ..Default::default()
        };
        assert!(generate_bootstrap_script(&bad).is_err());
    }

    #[test]
    fn parses_demarcated_pairing_bundle_and_rejects_incomplete() {
        let spki = "a".repeat(64);
        let pk = "b".repeat(64);
        let stdout = format!(
            "Downloading...\nKIRA_INIT_SYSTEM=systemd-user\n{BOOTSTRAP_JSON_BEGIN}\n{{\"nodeId\":\"node_1234\",\"label\":\"vps-1\",\"version\":\"0.1.0\",\"osArch\":\"linux-x86_64\",\"endpointUrl\":\"https://100.64.0.1:8443\",\"tailscaleUrl\":\"https://100.64.0.1:8443\",\"spkiSha256\":\"{spki}\",\"hostPubkeyHex\":\"{pk}\",\"pairingNonce\":\"nonce_xyz\",\"expiresAtSecs\":1799999999,\"pairingUrl\":\"kira://pair?url=https%3A%2F%2F100.64.0.1%3A8443\",\"detectedServices\":[\"docker\",\"tailscale\"]}}\n{BOOTSTRAP_JSON_END}\nDone.\n"
        );
        let bundle = parse_bootstrap_output(&stdout).expect("parse bundle");
        assert_eq!(bundle.node_id, "node_1234");
        assert_eq!(bundle.spki_sha256, spki);
        assert_eq!(bundle.host_pubkey_hex, pk);
        assert_eq!(bundle.detected_services, vec!["docker", "tailscale"]);

        // Missing markers fails cleanly.
        assert!(matches!(
            parse_bootstrap_output("no markers here"),
            Err(BootstrapError::MarkersNotFound)
        ));
    }

    #[test]
    fn script_supports_idempotent_up_to_date_skip_and_clean_version_upgrade() {
        let opts = BootstrapOptions {
            release_base_url: "https://releases.example.com/v1".into(),
            port: 8443,
            expected_version: Some("0.1.0".into()),
            ..Default::default()
        };
        let script = generate_bootstrap_script(&opts).expect("generate script");
        assert!(script.contains("EXPECTED_VER='0.1.0'"));
        assert!(script.contains("DAEMON_STATUS=\"up_to_date\""));
        assert!(script.contains("DAEMON_STATUS=\"upgraded\""));
        assert!(script.contains("stop_existing_daemon()"));
        assert!(script.contains("if [ \"$NEED_DOWNLOAD\" = \"1\" ]; then"));
        assert!(script.contains("KIRA_DAEMON_STATUS=$DAEMON_STATUS"));
        // Clean stop must occur before binary swap to prevent Linux ETXTBSY.
        let stop_pos = script.find("stop_existing_daemon\n  if [ -f \"$BIN_PATH\" ]");
        assert!(stop_pos.is_some(), "must stop running daemon before replacing binary");
    }

    #[test]
    fn bootstrap_script_uses_v1_host_xml_escapes_plist_and_hardens_systemd_user_and_ota_paths() {
        let opts = BootstrapOptions {
            release_base_url: "https://releases.example.com/v1".into(),
            port: 8443,
            relay_url: Some("https://relay.example.com/?a=1&b=<tag>".into()),
            ..Default::default()
        };
        let script = generate_bootstrap_script(&opts).expect("generate script");
        assert!(script.contains("/v1/host"), "health probe must use /v1/host");
        assert!(!script.contains("/v1/health"), "must not probe non-existent /v1/health");
        assert!(
            script.contains("https://relay.example.com/?a=1&amp;b=&lt;tag&gt;"),
            "launchd plist must XML-escape relay URL"
        );
        assert!(script.contains("User=kira"));
        assert!(script.contains("Group=kira"));
        assert!(script.contains("ReadWritePaths=$KIRA_DATA_DIR $BIN_DIR"));
    }

    #[test]
    fn validate_safe_url_blocks_loopback_prefix_bypass_and_allows_exact_loopback() {
        assert!(validate_safe_url("https://releases.example.com/v1").is_ok());
        assert!(validate_safe_url("http://localhost").is_ok());
        assert!(validate_safe_url("http://localhost/").is_ok());
        assert!(validate_safe_url("http://localhost:8080/v1").is_ok());
        assert!(validate_safe_url("http://127.0.0.1").is_ok());
        assert!(validate_safe_url("http://127.0.0.1/bin").is_ok());
        assert!(validate_safe_url("http://127.0.0.1:9000/releases").is_ok());

        for bad in [
            "http://localhost.evil.com/bin",
            "http://127.0.0.1.evil.com/bin",
            "http://localhost@evil.com/bin",
            "http://127.0.0.1@evil.com/bin",
            "http://localhost:notaport/bin",
            "http://localhost:/bin",
            "http://example.com/bin",
            "https://",
            "https://example.com/bin\nrm -rf /",
        ] {
            assert!(
                validate_safe_url(bad).is_err(),
                "expected validate_safe_url to reject '{bad}'"
            );
        }
    }

    #[test]
    fn bootstrap_rejects_data_dir_injection_defaults_root_to_var_lib_and_wires_macos_release_pubkey() {
        for bad_dir in [
            "/var/lib/kira\nExecStartPre=/bin/evil",
            "/var/lib/kira\r\nUser=root",
            "/tmp/my dir with spaces",
            "   ",
            "/tmp/tab\tdir",
        ] {
            let opts = BootstrapOptions {
                data_dir: Some(bad_dir.into()),
                ..Default::default()
            };
            assert!(
                generate_bootstrap_script(&opts).is_err(),
                "expected data_dir '{bad_dir:?}' to be rejected"
            );
        }

        let pubkey_hex = "a".repeat(64);
        let opts = BootstrapOptions {
            release_base_url: "https://releases.example.com/v1".into(),
            port: 8443,
            data_dir: None,
            expected_release_pubkey_hex: Some(pubkey_hex.clone()),
            ..Default::default()
        };
        let script = generate_bootstrap_script(&opts).expect("generate script");
        assert!(
            script.contains("KIRA_DATA_DIR=\"/var/lib/kira-daemon\""),
            "root bootstrap must default KIRA_DATA_DIR to /var/lib/kira-daemon"
        );
        assert!(
            script.contains(&format!(
                "<string>--release-pubkey</string><string>{pubkey_hex}</string>"
            )),
            "macOS launchd plist must pass --release-pubkey for parity with Linux"
        );
    }
}
