#!/usr/bin/env bash
# Pull the strictly private GHCR Apple SDK package onto an ubuntu-24.04 runner,
# verify SHA-256 digests, unpack Xcode.app with 0700 permissions, and export
# XCODE_APP + DARWINKIT_INPUTS_DIR to GITHUB_ENV.
set -euo pipefail
umask 077

ORAS_VERSION="1.4.0"
ORAS_LINUX_AMD64_SHA256="d8e1dce2fd8ce996f1d901845b688eb0cf505a6082897606f053825bb47935d1"

IMAGE_REF="${1:-ghcr.io/kira-bots/darwinkit-apple-sdk:xcode-26}"
DEST_ROOT="${2:-/mnt/darwinkit}"
KEEP_SYSTEM_RESOURCES="${KEEP_SYSTEM_RESOURCES:-true}"

if [[ -z "${GHCR_TOKEN:-${GITHUB_TOKEN:-}}" ]]; then
    echo "FATAL: GITHUB_TOKEN or GHCR_TOKEN is required to pull private package $IMAGE_REF" >&2
    exit 1
fi

if [[ ! -d "$DEST_ROOT" ]]; then
    sudo install -d -m 700 -o "$(id -u)" -g "$(id -g)" "$DEST_ROOT"
fi
chmod 700 "$DEST_ROOT"

TOOLS_DIR="$DEST_ROOT/tools"
INPUTS_DIR="$DEST_ROOT/inputs"
XCODE_APP="$DEST_ROOT/Xcode.app"
mkdir -m 700 -p "$TOOLS_DIR" "$INPUTS_DIR" "$XCODE_APP"

ORAS_BIN="$TOOLS_DIR/oras"
if [[ ! -x "$ORAS_BIN" ]]; then
    ORAS_TGZ="$TOOLS_DIR/oras_${ORAS_VERSION}_linux_amd64.tar.gz"
    curl -fsSL --retry 3 \
        "https://github.com/oras-project/oras/releases/download/v${ORAS_VERSION}/oras_${ORAS_VERSION}_linux_amd64.tar.gz" \
        -o "$ORAS_TGZ"
    echo "${ORAS_LINUX_AMD64_SHA256}  ${ORAS_TGZ}" | sha256sum -c - >/dev/null
    tar -xzf "$ORAS_TGZ" -C "$TOOLS_DIR" oras
    rm -f "$ORAS_TGZ"
    chmod 700 "$ORAS_BIN"
fi

AUTH_USER="${GITHUB_ACTOR:-x-access-token}"
AUTH_TOKEN="${GHCR_TOKEN:-$GITHUB_TOKEN}"
printf '%s\n' "$AUTH_TOKEN" | "$ORAS_BIN" login ghcr.io -u "$AUTH_USER" --password-stdin >/dev/null
trap '"$ORAS_BIN" logout ghcr.io >/dev/null 2>&1 || true' EXIT

rm -rf "$INPUTS_DIR"
mkdir -m 700 -p "$INPUTS_DIR"
"$ORAS_BIN" pull "$IMAGE_REF" -o "$INPUTS_DIR"

(
    cd "$INPUTS_DIR"
    sha256sum -c sdk.sha256
    sha256sum -c package.sha256
)

rm -rf "$XCODE_APP"
mkdir -m 700 -p "$XCODE_APP"
tar --warning=no-unknown-keyword --zstd -xf "$INPUTS_DIR/xcode-sdk-input.tar.zst" -C "$XCODE_APP"
rm -f "$INPUTS_DIR/xcode-sdk-input.tar.zst"

if [[ "$KEEP_SYSTEM_RESOURCES" != "true" ]]; then
    rm -f "$INPUTS_DIR/XcodeSystemResources.pkg"
fi

if [[ -n "${GITHUB_ENV:-}" ]]; then
    {
        echo "XCODE_APP=$XCODE_APP"
        echo "DARWINKIT_INPUTS_DIR=$INPUTS_DIR"
    } >> "$GITHUB_ENV"
fi

cat "$INPUTS_DIR/manifest.json"
