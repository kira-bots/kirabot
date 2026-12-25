#!/bin/sh
# Kira Daemon 1-line verified installer
# Usage: curl -fsSL https://raw.githubusercontent.com/kira-bots/kirabot/main/daemon/scripts/install.sh | sh
set -eu

RELEASE_BASE="${KIRA_RELEASE_BASE:-https://github.com/kira-bots/kirabot/releases/latest/download}"
KIRA_PORT="${KIRA_PORT:-8443}"
KIRA_BIND="${KIRA_BIND:-0.0.0.0:${KIRA_PORT}}"
if [ -n "${KIRA_DATA_DIR:-}" ]; then
  KIRA_DATA_DIR="$KIRA_DATA_DIR"
elif [ "$(id -u)" = "0" ]; then
  KIRA_DATA_DIR="/var/lib/kira-daemon"
else
  KIRA_DATA_DIR="$HOME/.kira-daemon"
fi
DEFAULT_LABEL="$(hostname 2>/dev/null || echo kira-daemon)"
case "$DEFAULT_LABEL" in
  ""|"(none)"|"localhost"|"localhost.localdomain") DEFAULT_LABEL="kira-daemon" ;;
esac
KIRA_LABEL="${KIRA_LABEL:-$DEFAULT_LABEL}"
if [ -n "${KIRA_BIN_DIR:-}" ]; then
  BIN_DIR="$KIRA_BIN_DIR"
elif [ "$(id -u)" = "0" ]; then
  BIN_DIR="/opt/kira/bin"
else
  BIN_DIR="$HOME/.local/bin"
fi
BIN_PATH="$BIN_DIR/kira-daemon"

xml_escape() {
  printf '%s' "$1" | sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g' -e 's/"/\&quot;/g' -e "s/'/\&apos;/g"
}

ensure_kira_user() {
  if [ "$(id -u)" != "0" ] || [ "$(uname -s)" != "Linux" ]; then
    return 0
  fi
  if ! id -u kira >/dev/null 2>&1; then
    if command -v useradd >/dev/null 2>&1; then
      useradd --system --user-group --home-dir "$KIRA_DATA_DIR" --shell /usr/sbin/nologin kira 2>/dev/null || true
    elif command -v adduser >/dev/null 2>&1; then
      adduser --system --group --home "$KIRA_DATA_DIR" kira 2>/dev/null || true
    fi
  fi
}

UNAME_SM="$(uname -sm)"
case "$UNAME_SM" in
  "Linux x86_64")                ASSET="kira-daemon-x86_64-unknown-linux-musl" ;;
  "Linux aarch64"|"Linux arm64") ASSET="kira-daemon-aarch64-unknown-linux-musl" ;;
  "Darwin arm64")                ASSET="kira-daemon-aarch64-apple-darwin" ;;
  "Darwin x86_64")               ASSET="kira-daemon-x86_64-apple-darwin" ;;
  *)
    echo "Unsupported OS/architecture: $UNAME_SM" >&2
    exit 2
    ;;
esac

echo "Installing kira-daemon ($ASSET)..."
mkdir -p "$BIN_DIR" "$KIRA_DATA_DIR"
chmod 700 "$KIRA_DATA_DIR"

TMP_DIR="$KIRA_DATA_DIR/.install-tmp.$$"
mkdir -p "$TMP_DIR"
trap 'rm -rf "$TMP_DIR"' EXIT

fetch() {
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL "$1" -o "$2"
  elif command -v wget >/dev/null 2>&1; then
    wget -qO "$2" "$1"
  else
    echo "Error: curl or wget is required." >&2
    exit 3
  fi
}

stop_existing_daemon() {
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
}

fetch "$RELEASE_BASE/SHA256SUMS" "$TMP_DIR/SHA256SUMS"
EXPECTED_SHA="$(awk -v f="$ASSET" '$2 == f || $2 == ("*" f) { print $1; exit }' "$TMP_DIR/SHA256SUMS")"
if [ -z "$EXPECTED_SHA" ]; then
  echo "Error: $ASSET not found in SHA256SUMS" >&2
  exit 4
fi

hash_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{ print $1 }'
  else
    shasum -a 256 "$1" | awk '{ print $1 }'
  fi
}

NEED_DOWNLOAD="1"
if [ -x "$BIN_PATH" ] && [ "${KIRA_FORCE_REINSTALL:-0}" != "1" ]; then
  CURRENT_SHA="$(hash_file "$BIN_PATH" 2>/dev/null || true)"
  if [ "$CURRENT_SHA" = "$EXPECTED_SHA" ] && "$BIN_PATH" --self-check >/dev/null 2>&1; then
    echo "kira-daemon is already up to date ($("$BIN_PATH" --version 2>/dev/null || echo verified)); skipping download."
    NEED_DOWNLOAD="0"
  fi
fi

if [ "$NEED_DOWNLOAD" = "1" ]; then
  fetch "$RELEASE_BASE/$ASSET" "$TMP_DIR/kira-daemon.new"
  ACTUAL_SHA="$(hash_file "$TMP_DIR/kira-daemon.new")"
  if [ "$ACTUAL_SHA" != "$EXPECTED_SHA" ]; then
    echo "Error: SHA-256 checksum mismatch! expected=$EXPECTED_SHA actual=$ACTUAL_SHA" >&2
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

TS_ARGS=""
TS_IP=""
TS_DNS=""
if command -v tailscale >/dev/null 2>&1; then
  TS_IP="$(tailscale ip -4 2>/dev/null | head -n 1 || true)"
  [ -n "$TS_IP" ] && TS_ARGS="$TS_ARGS --san $TS_IP"
  TS_DNS="$(tailscale status --json 2>/dev/null | sed -n 's/.*"DNSName"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n 1 | sed 's/\.$//' || true)"
  [ -n "$TS_DNS" ] && TS_ARGS="$TS_ARGS --san $TS_DNS"
fi

is_valid_ipv4() {
  printf '%s' "$1" | awk -F. '
    NF != 4 { exit 1 }
    {
      for (i = 1; i <= 4; i++) {
        if ($i !~ /^[0-9]+$/ || ($i + 0) < 0 || ($i + 0) > 255) exit 1
      }
    }
    END { exit 0 }
  '
}

PUBLIC_HOST="$(printf '%s' "${KIRA_PUBLIC_HOST:-}" | tr -d '[:space:]')"
DEFAULT_RELAY_URL="https://kira-daemon-relay.abdofahmymr14.workers.dev"
if [ "${KIRA_NO_RELAY:-0}" = "1" ]; then
  RELAY_URL=""
elif [ "${KIRA_RELAY_URL+set}" = "set" ]; then
  RELAY_URL="$(printf '%s' "$KIRA_RELAY_URL" | tr -d '[:space:]')"
  case "$(printf '%s' "$RELAY_URL" | tr '[:upper:]' '[:lower:]')" in
    ""|none|off|disabled|0) RELAY_URL="" ;;
  esac
else
  RELAY_URL="$DEFAULT_RELAY_URL"
fi
BEHIND_PROXY="${KIRA_BEHIND_PROXY:-0}"
case "$PUBLIC_HOST" in
  https://*) BEHIND_PROXY="1" ;;
esac
if [ -z "$PUBLIC_HOST" ] && [ -z "$TS_IP" ] && [ "${KIRA_DETECT_PUBLIC_IP:-1}" != "0" ]; then
  if command -v curl >/dev/null 2>&1; then
    DETECTED_IP="$(curl -4 -fsS --max-time 3 https://api.ipify.org 2>/dev/null || curl -4 -fsS --max-time 3 https://ifconfig.me 2>/dev/null || true)"
    DETECTED_IP="$(printf '%s' "$DETECTED_IP" | tr -d '[:space:]')"
    if [ -n "$DETECTED_IP" ] && is_valid_ipv4 "$DETECTED_IP"; then
      PUBLIC_HOST="$DETECTED_IP"
    fi
  fi
fi

set -- init --bind "$KIRA_BIND" --data-dir "$KIRA_DATA_DIR" --label "$KIRA_LABEL"
SERVE_SAN_ARGS=""
PLIST_SAN_XML=""
if [ -n "$TS_IP" ]; then
  set -- "$@" --san "$TS_IP"
  SERVE_SAN_ARGS="${SERVE_SAN_ARGS:+$SERVE_SAN_ARGS }--san $TS_IP"
  TS_IP_XML="$(xml_escape "$TS_IP")"
  PLIST_SAN_XML="${PLIST_SAN_XML:+${PLIST_SAN_XML}
}    <string>--san</string><string>${TS_IP_XML}</string>"
fi
if [ -n "$TS_DNS" ]; then
  set -- "$@" --san "$TS_DNS"
  SERVE_SAN_ARGS="${SERVE_SAN_ARGS:+$SERVE_SAN_ARGS }--san $TS_DNS"
  TS_DNS_XML="$(xml_escape "$TS_DNS")"
  PLIST_SAN_XML="${PLIST_SAN_XML:+${PLIST_SAN_XML}
}    <string>--san</string><string>${TS_DNS_XML}</string>"
fi
if [ -n "$PUBLIC_HOST" ]; then
  SAN_HOST="$(printf '%s' "$PUBLIC_HOST" | sed -E 's#^https?://##; s#/.*$##; s#:[0-9]+$##')"
  set -- "$@" --public-host "$PUBLIC_HOST" --san "$SAN_HOST"
  SERVE_SAN_ARGS="${SERVE_SAN_ARGS:+$SERVE_SAN_ARGS }--san $SAN_HOST"
  SAN_HOST_XML="$(xml_escape "$SAN_HOST")"
  PLIST_SAN_XML="${PLIST_SAN_XML:+${PLIST_SAN_XML}
}    <string>--san</string><string>${SAN_HOST_XML}</string>"
fi
if [ "$BEHIND_PROXY" = "1" ]; then
  set -- "$@" --behind-proxy
  SERVE_SAN_ARGS="${SERVE_SAN_ARGS:+$SERVE_SAN_ARGS }--behind-proxy"
  PLIST_SAN_XML="${PLIST_SAN_XML:+${PLIST_SAN_XML}
}    <string>--behind-proxy</string>"
fi
if [ -n "$RELAY_URL" ]; then
  set -- "$@" --relay-url "$RELAY_URL"
  SERVE_SAN_ARGS="${SERVE_SAN_ARGS:+$SERVE_SAN_ARGS }--relay-url $RELAY_URL"
  RELAY_URL_XML="$(xml_escape "$RELAY_URL")"
  PLIST_SAN_XML="${PLIST_SAN_XML:+${PLIST_SAN_XML}
}    <string>--relay-url</string><string>${RELAY_URL_XML}</string>"
else
  set -- "$@" --no-relay
  SERVE_SAN_ARGS="${SERVE_SAN_ARGS:+$SERVE_SAN_ARGS }--no-relay"
  PLIST_SAN_XML="${PLIST_SAN_XML:+${PLIST_SAN_XML}
}    <string>--no-relay</string>"
fi

"$BIN_PATH" "$@"

if [ "$(uname -s)" = "Darwin" ]; then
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
    <string>--data-dir</string><string>$KIRA_DATA_DIR_XML</string>
${PLIST_SAN_XML}
  </array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
  <key>Umask</key><integer>63</integer>
</dict>
</plist>
EOF
  launchctl unload "$PLIST_PATH" 2>/dev/null || true
  launchctl load -w "$PLIST_PATH" 2>/dev/null || true
  echo "Installed launchd service: $PLIST_PATH"
elif [ "$(id -u)" = "0" ] && [ -d /run/systemd/system ] && command -v systemctl >/dev/null 2>&1; then
  ensure_kira_user
  SYSTEMD_USER_LINES=""
  if id -u kira >/dev/null 2>&1; then
    chown -R kira:kira "$KIRA_DATA_DIR"
    if [ "$BIN_DIR" = "/opt/kira/bin" ]; then
      chown -R kira:kira "$BIN_DIR"
      ln -sf "$BIN_PATH" /usr/local/bin/kira-daemon 2>/dev/null || true
    fi
    SYSTEMD_USER_LINES="User=kira
Group=kira"
  fi
  UNIT_PATH="/etc/systemd/system/kira-daemon.service"
  cat > "$UNIT_PATH" <<EOF
[Unit]
Description=Kira Bot Companion Daemon
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
${SYSTEMD_USER_LINES}
ExecStart=$BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR${SERVE_SAN_ARGS:+ $SERVE_SAN_ARGS}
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
  systemctl enable --now kira-daemon.service
  echo "Installed hardened systemd service: kira-daemon.service"
elif command -v systemctl >/dev/null 2>&1 && systemctl --user status >/dev/null 2>&1; then
  UNIT_DIR="$HOME/.config/systemd/user"
  mkdir -p "$UNIT_DIR"
  cat > "$UNIT_DIR/kira-daemon.service" <<EOF
[Unit]
Description=Kira Bot Companion Daemon
After=network-online.target

[Service]
Type=simple
ExecStart=$BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR${SERVE_SAN_ARGS:+ $SERVE_SAN_ARGS}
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
  systemctl --user enable --now kira-daemon.service
  echo "Installed hardened systemd user service: kira-daemon.service"
else
  echo ""
  echo "systemd is not active here. Start kira-daemon with:"
  echo "  $BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR${SERVE_SAN_ARGS:+ $SERVE_SAN_ARGS}"
  echo "Or run in the background:"
  echo "  nohup $BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR${SERVE_SAN_ARGS:+ $SERVE_SAN_ARGS} > $KIRA_DATA_DIR/daemon.log 2>&1 &"
fi

open_firewall_port() {
  # When Kira Link E2EE Relay is active, outbound connectivity needs zero inbound ports;
  # skip opening host firewall ports unless the user explicitly sets KIRA_OPEN_FIREWALL=1.
  if [ -n "$RELAY_URL" ] && [ "${KIRA_OPEN_FIREWALL:-0}" != "1" ]; then
    return 0
  fi
  if [ "${KIRA_OPEN_FIREWALL:-1}" = "0" ] || [ "$(uname -s)" != "Linux" ]; then
    return 0
  fi
  FW_SUDO=""
  if [ "$(id -u)" != "0" ]; then
    if command -v sudo >/dev/null 2>&1 && sudo -n true 2>/dev/null; then
      FW_SUDO="sudo -n"
    else
      echo "Firewall: run as root or open inbound TCP port ${KIRA_PORT} manually if a host firewall is active."
      return 0
    fi
  fi

  FW_OPENED=""
  if command -v ufw >/dev/null 2>&1 && $FW_SUDO ufw status 2>/dev/null | grep -qi "Status: active"; then
    if $FW_SUDO ufw allow "${KIRA_PORT}/tcp" >/dev/null 2>&1; then
      FW_OPENED="${FW_OPENED} ufw"
    fi
  fi
  if command -v firewall-cmd >/dev/null 2>&1 && $FW_SUDO firewall-cmd --state >/dev/null 2>&1; then
    if $FW_SUDO firewall-cmd --permanent --add-port="${KIRA_PORT}/tcp" >/dev/null 2>&1 \
      && $FW_SUDO firewall-cmd --reload >/dev/null 2>&1; then
      FW_OPENED="${FW_OPENED} firewalld"
    fi
  fi
  if [ -z "$FW_OPENED" ] && command -v iptables >/dev/null 2>&1; then
    if ! $FW_SUDO iptables -C INPUT -p tcp --dport "${KIRA_PORT}" -j ACCEPT 2>/dev/null; then
      if $FW_SUDO iptables -S INPUT 2>/dev/null | grep -Eq '(-P INPUT (DROP|REJECT)|-j (DROP|REJECT))'; then
        if $FW_SUDO iptables -I INPUT -p tcp --dport "${KIRA_PORT}" -j ACCEPT 2>/dev/null; then
          FW_OPENED="${FW_OPENED} iptables"
          if command -v netfilter-persistent >/dev/null 2>&1; then
            $FW_SUDO netfilter-persistent save >/dev/null 2>&1 || true
          fi
        fi
      fi
    else
      FW_OPENED="${FW_OPENED} iptables(existing)"
    fi
  fi

  if [ -n "$FW_OPENED" ]; then
    echo "Firewall: opened inbound TCP port ${KIRA_PORT} (${FW_OPENED# })."
  fi
}

open_firewall_port

ENDPOINT_HOST="${PUBLIC_HOST:-${TS_IP:-<server-ip>}}"
case "$ENDPOINT_HOST" in
  https://*|http://*) DISPLAY_ENDPOINT="${ENDPOINT_HOST%/}" ;;
  *) DISPLAY_ENDPOINT="https://${ENDPOINT_HOST}:${KIRA_PORT}" ;;
esac
echo ""
echo "Endpoint: ${DISPLAY_ENDPOINT}"
if [ -n "$RELAY_URL" ]; then
  echo "Kira Link Relay: ${RELAY_URL} (zero-knowledge E2EE active — works behind NAT/firewalls without opening inbound ports)."
elif [ -n "$PUBLIC_HOST" ] && command -v curl >/dev/null 2>&1; then
  sleep 1
  if curl -sk --max-time 3 "${DISPLAY_ENDPOINT}/v1/host" >/dev/null 2>&1; then
    echo "Reachability: OK — ${DISPLAY_ENDPOINT} is directly reachable from the internet."
  else
    echo "Warning: kira-daemon is listening on port ${KIRA_PORT}, but ${DISPLAY_ENDPOINT} was not directly reachable."
    echo "If this host is behind NAT or a cloud firewall (e.g. Oblien, Docker, home router), re-run with KIRA_RELAY_URL=<your-relay-url> for zero-inbound-port Kira Link E2EE connectivity."
  fi
else
  echo "Firewall: ensure inbound TCP port ${KIRA_PORT} is allowed, or set KIRA_RELAY_URL=<your-relay-url> for NAT-friendly Kira Link E2EE connectivity."
fi
