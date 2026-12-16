#!/usr/bin/env bash
# Builds SQLite3MultipleCiphers as static libraries for the iOS targets (T-R1-DATA-01, architecture §5.1).
# Usage: build-sqlite3mc.sh <output-dir>
# Output: <output-dir>/{iosArm64,iosSimulatorArm64}/libsqlite3mc.a
#
# The source archive is pinned by the SHA-256 digest GitHub publishes for the release asset.
set -euo pipefail

version="2.7.1"
sqlite="3.54.1"
asset="sqlite3mc-${version}-sqlite-${sqlite}-amalgamation.zip"
sha256="d6bc59678e015c5ac6d3ec5d7b657c351230b36c8052b185e446c9d52ba01af0"
out="$1"
build_digest="$(shasum -a 256 "$0" | cut -d' ' -f1)"
stamp="$out/.built-${version}-${build_digest}"
[[ -z "${XTOOL_KONAN_TARGET:-}" && -f "$stamp" ]] && exit 0

work="$out/src"
mkdir -p "$work"
# The archive lives outside Gradle's build directory: Gradle clears a task's declared outputs under build/
# when the task has no history, so an archive kept there never survives a CI cache restore.
# CI caches this directory (pr.yml, ui.yml); the digest check below still decides what is used.
src_cache="${KIRA_SQLITE3MC_CACHE:-$HOME/.cache/kira-sqlite3mc}"
mkdir -p "$src_cache"
archive="$src_cache/$asset"
if [[ ! -f "$archive" ]] || ! echo "${sha256}  $archive" | shasum -a 256 -c - >/dev/null 2>&1; then
  # Release downloads sometimes fail mid-transfer (curl 56, HTTP 618). Retry the download only; the digest is checked after.
  curl -fsSL --retry 5 --retry-all-errors --retry-delay 5 --connect-timeout 30 -o "$archive.part" \
    "https://github.com/utelle/SQLite3MultipleCiphers/releases/download/v${version}/${asset}"
  mv "$archive.part" "$archive"
fi
echo "${sha256}  $archive" | shasum -a 256 -c - >/dev/null
rm -rf "$work/unpacked" && mkdir -p "$work/unpacked"
unzip -q -o "$archive" -d "$work/unpacked"
source_file="$(find "$work/unpacked" -name sqlite3mc_amalgamation.c | head -1)"
[[ -n "$source_file" ]] || { echo "sqlite3mc_amalgamation.c not found" >&2; exit 1; }

# Security- and feature-relevant options:
# - SQLCipher scheme by default, matching the JVM driver (cipher=sqlcipher, legacy=4 set per connection too)
# - FTS5 for search; temp storage in memory so no plaintext temp files reach disk
# - secure delete overwrites freed pages; no extension loading; double-quoted strings disabled
# - namespace SQLite3MC's bundled ChaCha20 and Poly1305 symbols so its archive cannot
#   satisfy libsodium's calls from the app's attachment encryption code
flags=(
  -O2 -fembed-bitcode-marker -fvisibility=default
  -DCODEC_TYPE=CODEC_TYPE_SQLCIPHER
  -DSQLITE_ENABLE_FTS5
  -DSQLITE_THREADSAFE=1
  -DSQLITE_TEMP_STORE=3
  -DSQLITE_SECURE_DELETE=1
  -DSQLITE_OMIT_LOAD_EXTENSION=1
  -DSQLITE_DQS=0
  -DSQLITE_DEFAULT_FOREIGN_KEYS=1
  -DSQLITE_ENABLE_SNAPSHOT=1
  -Dcrypto_stream_chacha20_xor_ic=kira_sqlite3mc_chacha20_xor_ic
  -Dcrypto_stream_chacha20_ietf_ext_xor_ic=kira_sqlite3mc_chacha20_ietf_ext_xor_ic
  -Dcrypto_stream_chacha20_ietf_xor_ic=kira_sqlite3mc_chacha20_ietf_xor_ic
  -Dcrypto_stream_chacha20_pick_best_implementation=kira_sqlite3mc_chacha20_pick_best_implementation
  -Dcrypto_stream_chacha20_ref_implementation=kira_sqlite3mc_chacha20_ref_implementation
  -Dcrypto_stream_chacha20_dolbeau_neon_implementation=kira_sqlite3mc_chacha20_neon_implementation
  -Dcrypto_onetimeauth_poly1305_donna_implementation=kira_sqlite3mc_poly1305_donna_implementation
)

build() {
  local name="$1" sdk="$2" target="$3"
  local dir="$out/$name"
  mkdir -p "$dir"
  xcrun --sdk "$sdk" clang -c "$source_file" -o "$dir/sqlite3mc.o" \
    -target "$target" -isysroot "$(xcrun --sdk "$sdk" --show-sdk-path)" "${flags[@]}"
  local unnamespaced
  unnamespaced="$(xcrun --sdk "$sdk" nm -gUj "$dir/sqlite3mc.o" | awk '/^_+(crypto_|sodium_)/')"
  if [[ -n "$unnamespaced" ]]; then
    printf 'Unexpected libsodium symbols in %s: %s\n' "$name" "$unnamespaced" >&2
    return 1
  fi
  rm -f "$dir/libsqlite3mc.a"
  xcrun --sdk "$sdk" ar rcs "$dir/libsqlite3mc.a" "$dir/sqlite3mc.o"
  rm -f "$dir/sqlite3mc.o"
}

if [[ -n "${XTOOL_KONAN_TARGET:-}" ]]; then
  : "${XTOOL_INPUT_DIGEST:?toolchain and SDK content digest required}"
  case "$XTOOL_KONAN_TARGET" in
    ios_arm64) name=iosArm64 ;;
    ios_simulator_arm64) name=iosSimulatorArm64 ;;
    ios_x64) name=iosX64 ;;
    *) exit 2 ;;
  esac
  dest="$out/$name"
  mkdir -p "$dest"
  "${XTOOL_NATIVE_TOOL:?}" clang-c -c "$source_file" -o "$dest/sqlite3mc.o" "${flags[@]}"
  symbols=$("$LLVM_HOME/bin/llvm-nm" --defined-only --extern-only --just-symbol-name "$dest/sqlite3mc.o")
  if awk '/^_+(crypto_|sodium_)/ { bad=1 } END { exit !bad }' <<< "$symbols"; then
    echo "Unexpected unnamespaced crypto symbol in selected slice" >&2
    exit 1
  fi
  tmp=$(mktemp -d "$dest/.archive.XXXXXX")
  trap 'rm -rf "$tmp"' EXIT
  "$LLVM_HOME/bin/llvm-ar" rcs "$tmp/libsqlite3mc.a" "$dest/sqlite3mc.o"
  mv "$tmp/libsqlite3mc.a" "$dest/libsqlite3mc.a"
  exit 0
fi

build iosSimulatorArm64 iphonesimulator arm64-apple-ios15.0-simulator
build iosArm64 iphoneos arm64-apple-ios15.0
touch "$stamp"
echo "SQLite3MultipleCiphers ${version} (SQLite ${sqlite}) built in $out"
