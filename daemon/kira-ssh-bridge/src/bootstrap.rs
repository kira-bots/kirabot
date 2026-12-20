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
}

fn default_release_base_url() -> String {
    DEFAULT_RELEASE_BASE_URL.to_string()
}

fn default_port() -> u16 {
    8443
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

fn validate_safe_url(url: &str) -> Result<(), BootstrapError> {
    if !(url.starts_with("https://") || url.starts_with("http://127.0.0.1") || url.starts_with("http://localhost")) {
        return Err(BootstrapError::InvalidOption(
            "releaseBaseUrl".into(),
            "must start with https://".into(),
        ));
    }
    if url.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err(BootstrapError::InvalidOption(
            "releaseBaseUrl".into(),
            "must not contain whitespace or control chars".into(),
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
    let data_dir_expr = match opts.data_dir.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        Some(dir) => shell_quote(dir),
        None => "\"$HOME/.kira-daemon\"".to_string(),
    };
    let release_pubkey_arg = match opts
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
            format!(" --release-pubkey {}", shell_quote(hex_key))
        }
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
  BUNDLE_JSON="$("$BIN_PATH" init --bootstrap-json --bind "$KIRA_BIND" --data-dir "$KIRA_DATA_DIR" {label_arg} --public-host {host_q} --san {host_q})"
else
  # shellcheck disable=SC2086
  BUNDLE_JSON="$("$BIN_PATH" init --bootstrap-json --bind "$KIRA_BIND" --data-dir "$KIRA_DATA_DIR" {label_arg} $TS_ARGS)"
fi"#
            )
        }
        None => format!(
            r#"# shellcheck disable=SC2086
BUNDLE_JSON="$("$BIN_PATH" init --bootstrap-json --bind "$KIRA_BIND" --data-dir "$KIRA_DATA_DIR" {label_arg} $TS_ARGS)""#
        ),
    };

    let script = format!(
        r#"#!/bin/sh
set -eu

RELEASE_BASE={base_url_q}
KIRA_PORT={port}
KIRA_BIND={bind_q}
KIRA_DATA_DIR={data_dir_expr}
BIN_DIR="$HOME/.local/bin"
BIN_PATH="$BIN_DIR/kira-daemon"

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

# 3. Download and verify binary checksum + --self-check
mkdir -p "$BIN_DIR" "$KIRA_DATA_DIR"
chmod 700 "$KIRA_DATA_DIR"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

if command -v curl >/dev/null 2>&1; then
  curl -fsSL "$RELEASE_BASE/SHA256SUMS" -o "$TMP_DIR/SHA256SUMS"
  curl -fsSL "$RELEASE_BASE/$ASSET" -o "$TMP_DIR/kira-daemon.new"
elif command -v wget >/dev/null 2>&1; then
  wget -qO "$TMP_DIR/SHA256SUMS" "$RELEASE_BASE/SHA256SUMS"
  wget -qO "$TMP_DIR/kira-daemon.new" "$RELEASE_BASE/$ASSET"
else
  echo "Neither curl nor wget is installed" >&2
  exit 3
fi

EXPECTED_SHA="$(awk -v f="$ASSET" '$2 == f || $2 == ("*" f) {{ print $1; exit }}' "$TMP_DIR/SHA256SUMS")"
if [ -z "$EXPECTED_SHA" ]; then
  echo "Asset $ASSET not found in SHA256SUMS" >&2
  exit 4
fi
if command -v sha256sum >/dev/null 2>&1; then
  ACTUAL_SHA="$(sha256sum "$TMP_DIR/kira-daemon.new" | awk '{{ print $1 }}')"
else
  ACTUAL_SHA="$(shasum -a 256 "$TMP_DIR/kira-daemon.new" | awk '{{ print $1 }}')"
fi
if [ "$ACTUAL_SHA" != "$EXPECTED_SHA" ]; then
  echo "Checksum mismatch for $ASSET: expected $EXPECTED_SHA got $ACTUAL_SHA" >&2
  exit 5
fi

chmod 755 "$TMP_DIR/kira-daemon.new"
"$TMP_DIR/kira-daemon.new" --self-check >/dev/null
if [ -f "$BIN_PATH" ]; then
  mv -f "$BIN_PATH" "$BIN_PATH.prev"
fi
mv -f "$TMP_DIR/kira-daemon.new" "$BIN_PATH"

# 4. Initialize identity, TLS cert, DB and mint 5-min single-use pairing nonce
{public_host_init_block}

# 5. Detect init system and install hardened service unit
INIT_SYSTEM="standalone"
if [ "$(uname -s)" = "Darwin" ]; then
  INIT_SYSTEM="launchd"
  PLIST_DIR="$HOME/Library/LaunchAgents"
  PLIST_PATH="$PLIST_DIR/dev.kira.daemon.plist"
  mkdir -p "$PLIST_DIR"
  cat > "$PLIST_PATH" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>dev.kira.daemon</string>
  <key>ProgramArguments</key>
  <array>
    <string>$BIN_PATH</string>
    <string>serve</string>
    <string>--bind</string><string>$KIRA_BIND</string>
    <string>--data-dir</string><string>$KIRA_DATA_DIR</string>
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
ExecStart=$BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR{release_pubkey_arg}
Restart=on-failure
RestartSec=3
NoNewPrivileges=true
ProtectSystem=strict
ReadWritePaths=$KIRA_DATA_DIR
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
  cat > /etc/systemd/system/kira-daemon.service <<EOF
[Unit]
Description=Kira Bot Companion Daemon
After=network-online.target

[Service]
Type=simple
ExecStart=$BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR{release_pubkey_arg}
Restart=on-failure
RestartSec=3
NoNewPrivileges=true
ProtectSystem=strict
ReadWritePaths=$KIRA_DATA_DIR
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
  if [ -f "$KIRA_DATA_DIR/daemon.pid" ]; then
    OLD_PID="$(cat "$KIRA_DATA_DIR/daemon.pid" 2>/dev/null || true)"
    if [ -n "$OLD_PID" ]; then kill "$OLD_PID" 2>/dev/null || true; fi
  fi
  nohup "$BIN_PATH" serve --bind "$KIRA_BIND" --data-dir "$KIRA_DATA_DIR"{release_pubkey_arg} >> "$KIRA_DATA_DIR/daemon.log" 2>&1 < /dev/null &
  echo $! > "$KIRA_DATA_DIR/daemon.pid"
fi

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
}
