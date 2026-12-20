#!/bin/sh
# Kira Daemon 1-line verified installer
# Usage: curl -fsSL https://raw.githubusercontent.com/kira-bots/kirabot/main/daemon/scripts/install.sh | sh
set -eu

RELEASE_BASE="${KIRA_RELEASE_BASE:-https://github.com/kira-bots/kirabot/releases/latest/download}"
KIRA_PORT="${KIRA_PORT:-8443}"
KIRA_BIND="${KIRA_BIND:-0.0.0.0:${KIRA_PORT}}"
KIRA_DATA_DIR="${KIRA_DATA_DIR:-$HOME/.kira-daemon}"
DEFAULT_LABEL="$(hostname 2>/dev/null || echo kira-daemon)"
case "$DEFAULT_LABEL" in
  ""|"(none)"|"localhost"|"localhost.localdomain") DEFAULT_LABEL="kira-daemon" ;;
esac
KIRA_LABEL="${KIRA_LABEL:-$DEFAULT_LABEL}"
if [ -n "${KIRA_BIN_DIR:-}" ]; then
  BIN_DIR="$KIRA_BIN_DIR"
elif [ "$(id -u)" = "0" ]; then
  BIN_DIR="/usr/local/bin"
else
  BIN_DIR="$HOME/.local/bin"
fi
BIN_PATH="$BIN_DIR/kira-daemon"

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

fetch "$RELEASE_BASE/SHA256SUMS" "$TMP_DIR/SHA256SUMS"
fetch "$RELEASE_BASE/$ASSET" "$TMP_DIR/kira-daemon.new"

EXPECTED_SHA="$(awk -v f="$ASSET" '$2 == f || $2 == ("*" f) { print $1; exit }' "$TMP_DIR/SHA256SUMS")"
if [ -z "$EXPECTED_SHA" ]; then
  echo "Error: $ASSET not found in SHA256SUMS" >&2
  exit 4
fi

if command -v sha256sum >/dev/null 2>&1; then
  ACTUAL_SHA="$(sha256sum "$TMP_DIR/kira-daemon.new" | awk '{ print $1 }')"
else
  ACTUAL_SHA="$(shasum -a 256 "$TMP_DIR/kira-daemon.new" | awk '{ print $1 }')"
fi

if [ "$ACTUAL_SHA" != "$EXPECTED_SHA" ]; then
  echo "Error: SHA-256 checksum mismatch! expected=$EXPECTED_SHA actual=$ACTUAL_SHA" >&2
  exit 5
fi

chmod 755 "$TMP_DIR/kira-daemon.new"
"$TMP_DIR/kira-daemon.new" --self-check >/dev/null

if [ -f "$BIN_PATH" ]; then
  mv -f "$BIN_PATH" "$BIN_PATH.prev"
fi
mv -f "$TMP_DIR/kira-daemon.new" "$BIN_PATH"

TS_ARGS=""
if command -v tailscale >/dev/null 2>&1; then
  TS_IP="$(tailscale ip -4 2>/dev/null | head -n 1 || true)"
  [ -n "$TS_IP" ] && TS_ARGS="$TS_ARGS --san $TS_IP"
  TS_DNS="$(tailscale status --json 2>/dev/null | sed -n 's/.*"DNSName"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -n 1 | sed 's/\.$//' || true)"
  [ -n "$TS_DNS" ] && TS_ARGS="$TS_ARGS --san $TS_DNS"
fi

# shellcheck disable=SC2086
"$BIN_PATH" init --bind "$KIRA_BIND" --data-dir "$KIRA_DATA_DIR" --label "$KIRA_LABEL" $TS_ARGS

if [ "$(uname -s)" = "Darwin" ]; then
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
  echo "Installed launchd service: $PLIST_PATH"
elif [ "$(id -u)" = "0" ] && [ -d /run/systemd/system ] && command -v systemctl >/dev/null 2>&1; then
  UNIT_PATH="/etc/systemd/system/kira-daemon.service"
  cat > "$UNIT_PATH" <<EOF
[Unit]
Description=Kira Bot Companion Daemon
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=$BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR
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
ExecStart=$BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR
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
  systemctl --user enable --now kira-daemon.service
  echo "Installed hardened systemd user service: kira-daemon.service"
else
  echo ""
  echo "systemd is not active here. Start kira-daemon with:"
  echo "  $BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR"
  echo "Or run in the background:"
  echo "  nohup $BIN_PATH serve --bind $KIRA_BIND --data-dir $KIRA_DATA_DIR > $KIRA_DATA_DIR/daemon.log 2>&1 &"
fi
