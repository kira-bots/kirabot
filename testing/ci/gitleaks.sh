#!/usr/bin/env bash
# Downloads a pinned gitleaks release, verifies its checksum, and scans the full git history.
set -euo pipefail
version="8.30.1"
case "$(uname -s)-$(uname -m)" in
  Linux-x86_64) asset="gitleaks_${version}_linux_x64.tar.gz"; sum="551f6fc83ea457d62a0d98237cbad105af8d557003051f41f3e7ca7b3f2470eb" ;;
  Darwin-arm64) asset="gitleaks_${version}_darwin_arm64.tar.gz"; sum="b40ab0ae55c505963e365f271a8d3846efbc170aa17f2607f13df610a9aeb6a5" ;;
  *) echo "unsupported platform" >&2; exit 2 ;;
esac
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
curl -fsSL -o "$work/$asset" "https://github.com/gitleaks/gitleaks/releases/download/v${version}/${asset}"
echo "${sum}  $work/$asset" | shasum -a 256 -c -
tar -xzf "$work/$asset" -C "$work" gitleaks
# --redact keeps any finding's value out of the CI log. Before the first commit, scan the working tree.
if git rev-parse --verify -q HEAD >/dev/null; then
  "$work/gitleaks" git -v --redact --no-banner --config .gitleaks.toml .
else
  "$work/gitleaks" dir -v --redact --no-banner --config .gitleaks.toml .
fi
