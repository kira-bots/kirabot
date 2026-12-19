#!/usr/bin/env bash
# Builds SQLite3MultipleCiphers + statically linked sqlite-vec as static libraries for the iOS targets
# (T-R1-DATA-01, architecture §5.1).
# Usage: build-sqlite3mc.sh <output-dir>
# Output: <output-dir>/{iosArm64,iosSimulatorArm64}/libsqlite3mc.a
#
# Both source archives are pinned by exact SHA-256 checksums.
set -euo pipefail

version="2.7.1"
sqlite="3.54.1"
asset="sqlite3mc-${version}-sqlite-${sqlite}-amalgamation.zip"
sha256="d6bc59678e015c5ac6d3ec5d7b657c351230b36c8052b185e446c9d52ba01af0"

vec_enabled="${KIRA_ENABLE_SQLITE_VEC:-1}"
vec_version="0.1.9"
vec_asset="sqlite-vec-${vec_version}-amalgamation.zip"
vec_sha256="b87cdda12112657ba5ab8842f0088a4090982eaf41f22b2bd6d495b81765a8c9"

out="$1"
build_digest="$(shasum -a 256 "$0" | cut -d' ' -f1)"
stamp="$out/.built-${version}-vec${vec_enabled}-${vec_version}-${build_digest}"
[[ -z "${XTOOL_KONAN_TARGET:-}" && -f "$stamp" ]] && exit 0

work="$out/src"
mkdir -p "$work"
# Archives live outside Gradle's build directory: Gradle clears a task's declared outputs under build/
# when the task has no history, so archives kept there never survive a CI cache restore.
# CI caches this directory (pr.yml, ui.yml); the digest checks below still decide what is used.
src_cache="${KIRA_SQLITE3MC_CACHE:-$HOME/.cache/kira-sqlite3mc}"
mkdir -p "$src_cache"

fetch_verified() {
  local target_file="$1" expected_sha="$2" url="$3"
  if [[ ! -f "$target_file" ]] || ! echo "${expected_sha}  $target_file" | shasum -a 256 -c - >/dev/null 2>&1; then
    # Release downloads sometimes fail mid-transfer (curl 56, HTTP 618). Retry the download only; the digest is checked after.
    curl -fsSL --retry 5 --retry-all-errors --retry-delay 5 --connect-timeout 30 -o "$target_file.part" "$url"
    mv "$target_file.part" "$target_file"
  fi
  echo "${expected_sha}  $target_file" | shasum -a 256 -c - >/dev/null
}

archive="$src_cache/$asset"
fetch_verified "$archive" "$sha256" \
  "https://github.com/utelle/SQLite3MultipleCiphers/releases/download/v${version}/${asset}"

rm -rf "$work/unpacked" && mkdir -p "$work/unpacked"
unzip -q -o "$archive" -d "$work/unpacked"
source_file="$(find "$work/unpacked" -name sqlite3mc_amalgamation.c | head -1)"
[[ -n "$source_file" ]] || { echo "sqlite3mc_amalgamation.c not found" >&2; exit 1; }
mc_include_dir="$(dirname "$source_file")"

vec_source_file=""
vec_include_dir=""
shim_file="$work/kira_sqlite_vec_init.c"
if [[ "$vec_enabled" == "1" ]]; then
  vec_archive="$src_cache/$vec_asset"
  fetch_verified "$vec_archive" "$vec_sha256" \
    "https://github.com/asg017/sqlite-vec/releases/download/v${vec_version}/${vec_asset}"
  rm -rf "$work/vec-unpacked" && mkdir -p "$work/vec-unpacked"
  unzip -q -o "$vec_archive" -d "$work/vec-unpacked"
  vec_source_file="$(find "$work/vec-unpacked" -name sqlite-vec.c | head -1)"
  [[ -n "$vec_source_file" ]] || { echo "sqlite-vec.c not found" >&2; exit 1; }
  vec_include_dir="$(dirname "$vec_source_file")"
  cat > "$shim_file" <<'EOF'
#include "sqlite3.h"
#include "sqlite-vec.h"

int kira_register_sqlite_vec(void) {
  return sqlite3_auto_extension((void (*)(void))sqlite3_vec_init);
}
EOF
else
  cat > "$shim_file" <<'EOF'
int kira_register_sqlite_vec(void) {
  return -1;
}
EOF
fi

# Security- and feature-relevant options:
# - SQLCipher scheme by default, matching the JVM driver (cipher=sqlcipher, legacy=4 set per connection too)
# - FTS5 for search; temp storage in memory so no plaintext temp files reach disk
# - secure delete overwrites freed pages; dynamic extension loading remains disabled (-DSQLITE_OMIT_LOAD_EXTENSION=1)
# - sqlite-vec is compiled statically (-DSQLITE_CORE -DSQLITE_VEC_STATIC) and registered via sqlite3_auto_extension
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

vec_flags=(
  -O2 -fembed-bitcode-marker -fvisibility=default
  -DSQLITE_CORE
  -DSQLITE_VEC_STATIC
  -DSQLITE_OMIT_LOAD_EXTENSION=1
  "-I${mc_include_dir}"
)
if [[ -n "$vec_include_dir" ]]; then
  vec_flags+=("-I${vec_include_dir}")
fi

build() {
  local name="$1" sdk="$2" target="$3"
  local dir="$out/$name"
  local sdk_path
  sdk_path="$(xcrun --sdk "$sdk" --show-sdk-path)"
  mkdir -p "$dir"
  xcrun --sdk "$sdk" clang -c "$source_file" -o "$dir/sqlite3mc.o" \
    -target "$target" -isysroot "$sdk_path" "${flags[@]}"
  local objs=("$dir/sqlite3mc.o")
  if [[ "$vec_enabled" == "1" ]]; then
    xcrun --sdk "$sdk" clang -c "$vec_source_file" -o "$dir/sqlite-vec.o" \
      -target "$target" -isysroot "$sdk_path" "${vec_flags[@]}"
    objs+=("$dir/sqlite-vec.o")
  fi
  xcrun --sdk "$sdk" clang -c "$shim_file" -o "$dir/kira_sqlite_vec_init.o" \
    -target "$target" -isysroot "$sdk_path" "${vec_flags[@]}"
  objs+=("$dir/kira_sqlite_vec_init.o")

  local unnamespaced
  unnamespaced="$(xcrun --sdk "$sdk" nm -gUj "${objs[@]}" | awk '/^_+(crypto_|sodium_)/')"
  if [[ -n "$unnamespaced" ]]; then
    printf 'Unexpected libsodium symbols in %s: %s\n' "$name" "$unnamespaced" >&2
    return 1
  fi
  rm -f "$dir/libsqlite3mc.a"
  xcrun --sdk "$sdk" ar rcs "$dir/libsqlite3mc.a" "${objs[@]}"
  rm -f "${objs[@]}"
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
  objs=("$dest/sqlite3mc.o")
  if [[ "$vec_enabled" == "1" ]]; then
    "${XTOOL_NATIVE_TOOL:?}" clang-c -c "$vec_source_file" -o "$dest/sqlite-vec.o" "${vec_flags[@]}"
    objs+=("$dest/sqlite-vec.o")
  fi
  "${XTOOL_NATIVE_TOOL:?}" clang-c -c "$shim_file" -o "$dest/kira_sqlite_vec_init.o" "${vec_flags[@]}"
  objs+=("$dest/kira_sqlite_vec_init.o")

  symbols=$("$LLVM_HOME/bin/llvm-nm" --defined-only --extern-only --just-symbol-name "${objs[@]}")
  if awk '/^_+(crypto_|sodium_)/ { bad=1 } END { exit !bad }' <<< "$symbols"; then
    echo "Unexpected unnamespaced crypto symbol in selected slice" >&2
    exit 1
  fi
  tmp=$(mktemp -d "$dest/.archive.XXXXXX")
  trap 'rm -rf "$tmp"' EXIT
  "$LLVM_HOME/bin/llvm-ar" rcs "$tmp/libsqlite3mc.a" "${objs[@]}"
  mv "$tmp/libsqlite3mc.a" "$dest/libsqlite3mc.a"
  rm -f "${objs[@]}"
  exit 0
fi

build iosSimulatorArm64 iphonesimulator arm64-apple-ios15.0-simulator
build iosArm64 iphoneos arm64-apple-ios15.0
touch "$stamp"
echo "SQLite3MultipleCiphers ${version} (SQLite ${sqlite}) + sqlite-vec ${vec_version} (enabled=${vec_enabled}) built in $out"
