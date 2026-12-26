#!/usr/bin/env bash
# Builds `daemon/kira-ssh-bridge` as static libraries (`libkira_ssh_bridge.a`) for iOS targets.
# Mirrors `core/database/native/build-sqlite3mc.sh` for Linux DarwinKit (`XTOOL_KONAN_TARGET`)
# and native macOS (`xcrun`) builds.
#
# Usage: build-kira-ssh.sh <output-dir>
# Output: <output-dir>/{iosArm64,iosSimulatorArm64}/libkira_ssh_bridge.a
set -euo pipefail

out="$1"
repo_root="$(cd "$(dirname "$0")/../../.." && pwd)"
daemon_ref="${KIRA_DAEMON_REF:-v0.1.0}"
daemon_repo="${KIRA_DAEMON_REPO:-https://github.com/kira-bots/kira-daemon.git}"
src_dir="${KIRA_SSH_SRC_DIR:-$out/.kira-daemon-src-$daemon_ref}"
if [[ ! -f "$src_dir/Cargo.toml" ]]; then
  rm -rf "$src_dir"
  mkdir -p "$(dirname "$src_dir")"
  git clone --depth 1 --branch "$daemon_ref" "$daemon_repo" "$src_dir"
fi
manifest="$src_dir/Cargo.toml"
ios_min="${IOS_MIN:-17.0}"
cargo_target_dir="${KIRA_SSH_CARGO_TARGET_DIR:-$out/.cargo-target}"

export PATH="${CARGO_HOME:-$HOME/.cargo}/bin:$HOME/.cargo/bin:$PATH"

ensure_rust_target() {
  local rust_target="$1"
  if command -v rustup >/dev/null 2>&1; then
    if ! rustup target list --installed | grep -qx "$rust_target"; then
      rustup target add "$rust_target"
    fi
  fi
}

install_archive() {
  local src="$1" dest_dir="$2"
  test -f "$src"
  mkdir -p "$dest_dir"
  local tmp
  tmp="$(mktemp "$dest_dir/.libkira_ssh_bridge.a.XXXXXX")"
  cp "$src" "$tmp"
  mv -f "$tmp" "$dest_dir/libkira_ssh_bridge.a"
}

if [[ -n "${XTOOL_KONAN_TARGET:-}" ]]; then
  : "${XTOOL_INPUT_DIGEST:?toolchain and SDK content digest required}"
  : "${SDKROOT:?Apple SDKROOT required}"
  : "${XTOOL_NATIVE_TOOL:?DarwinKit native-tool required}"

  case "$XTOOL_KONAN_TARGET" in
    ios_arm64)
      name="iosArm64"
      rust_target="aarch64-apple-ios"
      min_flag="-miphoneos-version-min=${ios_min}"
      ;;
    ios_simulator_arm64)
      name="iosSimulatorArm64"
      rust_target="aarch64-apple-ios-sim"
      min_flag="-mios-simulator-version-min=${ios_min}"
      ;;
    ios_x64)
      name="iosX64"
      rust_target="x86_64-apple-ios"
      min_flag="-mios-simulator-version-min=${ios_min}"
      ;;
    *)
      echo "Unsupported XTOOL_KONAN_TARGET: $XTOOL_KONAN_TARGET" >&2
      exit 2
      ;;
  esac

  ensure_rust_target "$rust_target"

  ar_bin="${LLVM_HOME:-/usr/lib/llvm-20}/bin/llvm-ar"
  if [[ ! -x "$ar_bin" ]]; then
    ar_bin="$(command -v llvm-ar || command -v ar)"
  fi

  work="$(mktemp -d "${TMPDIR:-/tmp}/kira-ssh-cc.XXXXXX")"
  trap 'rm -rf "$work"' EXIT
  cc_wrap="$work/cc-${rust_target}.sh"
  cat > "$cc_wrap" <<EOF
#!/usr/bin/env bash
set -euo pipefail
filtered=()
skip_next=0
for arg in "\$@"; do
  if [[ \$skip_next -eq 1 ]]; then
    skip_next=0
    continue
  fi
  if [[ "\$arg" == "--version" || "\$arg" == "-dumpversion" ]]; then
    exec "${XTOOL_NATIVE_TOOL}" clang-c "\$@"
  fi
  # XTOOL_NATIVE_TOOL already injects the Apple -target triple; strip -arch/--target from cc-rs to avoid clang conflicts.
  if [[ "\$arg" == "-arch" || "\$arg" == "-target" ]]; then
    skip_next=1
    continue
  fi
  if [[ "\$arg" == --target=* ]]; then
    continue
  fi
  filtered+=("\$arg")
done
exec "${XTOOL_NATIVE_TOOL}" clang-c -Qunused-arguments "\${filtered[@]}" -isysroot "${SDKROOT}" ${min_flag}
EOF
  chmod 755 "$cc_wrap"

  target_env="${rust_target//-/_}"
  target_upper="$(printf '%s' "$target_env" | tr '[:lower:]' '[:upper:]')"

  env \
    "CARGO_TARGET_DIR=$cargo_target_dir" \
    "IPHONEOS_DEPLOYMENT_TARGET=$ios_min" \
    "SDKROOT=$SDKROOT" \
    "CC_${target_env}=$cc_wrap" \
    "CFLAGS_${target_env}=-isysroot ${SDKROOT} ${min_flag}" \
    "AR_${target_env}=$ar_bin" \
    "CARGO_TARGET_${target_upper}_AR=$ar_bin" \
    cargo rustc \
      --manifest-path "$manifest" \
      -p kira-ssh-bridge \
      --release \
      --target "$rust_target" \
      --lib \
      --crate-type staticlib

  install_archive "$cargo_target_dir/$rust_target/release/libkira_ssh_bridge.a" "$out/$name"
  exit 0
fi

# Native macOS build using Apple Xcode SDKs via xcrun.
build_macos() {
  local name="$1" sdk="$2" rust_target="$3" min_flag="$4"
  ensure_rust_target "$rust_target"

  local sdk_path cc_bin ar_bin target_env target_upper
  sdk_path="$(xcrun --sdk "$sdk" --show-sdk-path)"
  cc_bin="$(xcrun --sdk "$sdk" --find clang)"
  ar_bin="$(xcrun --sdk "$sdk" --find ar)"
  target_env="${rust_target//-/_}"
  target_upper="$(printf '%s' "$target_env" | tr '[:lower:]' '[:upper:]')"

  env \
    "CARGO_TARGET_DIR=$cargo_target_dir" \
    "IPHONEOS_DEPLOYMENT_TARGET=$ios_min" \
    "SDKROOT=$sdk_path" \
    "CC_${target_env}=$cc_bin" \
    "CFLAGS_${target_env}=-isysroot ${sdk_path} ${min_flag}" \
    "AR_${target_env}=$ar_bin" \
    "CARGO_TARGET_${target_upper}_AR=$ar_bin" \
    cargo rustc \
      --manifest-path "$manifest" \
      -p kira-ssh-bridge \
      --release \
      --target "$rust_target" \
      --lib \
      --crate-type staticlib

  install_archive "$cargo_target_dir/$rust_target/release/libkira_ssh_bridge.a" "$out/$name"
}

build_macos iosSimulatorArm64 iphonesimulator aarch64-apple-ios-sim "-mios-simulator-version-min=${ios_min}"
build_macos iosArm64 iphoneos aarch64-apple-ios "-miphoneos-version-min=${ios_min}"
echo "Built libkira_ssh_bridge.a for iosSimulatorArm64 and iosArm64 in $out"
