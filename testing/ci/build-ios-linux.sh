#!/usr/bin/env bash
# Builds Kira's iOS app (KiraShared.framework + Compose resources + Kira.app)
# on ubuntu-24.04 using ios-linux/darwinkit v1.1.11 and our private GHCR Apple SDK package.
# Set IOS_TARGET_MODE=device for arm64-apple-ios (physical iPhone .app ready for signing),
# or leave default IOS_TARGET_MODE=simulator for arm64-apple-ios-simulator (x86sim).
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
DARWINKIT="${DARWINKIT_DIR:-$ROOT/.darwinkit}"
KOTLIN_VERSION="${KOTLIN_VERSION:-2.4.21}"
IOS_MIN="${IOS_MIN:-17.0}"
XCODE_APP="${XCODE_APP:-/mnt/darwinkit/Xcode.app}"
IOS_TARGET_MODE="${IOS_TARGET_MODE:-simulator}"
WORK="${RUNNER_TEMP:-/tmp}/kira-ios-linux"
mkdir -p "$WORK"

case "$IOS_TARGET_MODE" in
  simulator)
    KONAN_TARGET="ios_simulator_arm64"
    RUST_IOS_TARGET="aarch64-apple-ios-sim"
    PLATFORM_DIR="iPhoneSimulator.platform"
    SDK_GLOB="iPhoneSimulator[0-9]*.sdk"
    SWIFT_SUBDIR="iphonesimulator"
    XTOOL_TRIPLE="arm64-apple-ios-simulator"
    BUNDLE_ID="${IOS_BUNDLE_ID:-dev.kira.app.uitest}"
    DISPLAY_NAME="${IOS_DISPLAY_NAME:-Kira}"
    SWIFT_DEFINES='["DEBUG", "UI_TEST"]'
    IOS_UITEST_SEED="${IOS_UITEST_SEED:-true}"
    ;;
  device)
    KONAN_TARGET="ios_arm64"
    RUST_IOS_TARGET="aarch64-apple-ios"
    PLATFORM_DIR="iPhoneOS.platform"
    SDK_GLOB="iPhoneOS[0-9]*.sdk"
    SWIFT_SUBDIR="iphoneos"
    XTOOL_TRIPLE="arm64-apple-ios"
    BUNDLE_ID="${IOS_BUNDLE_ID:-dev.kira.app.debug}"
    DISPLAY_NAME="${IOS_DISPLAY_NAME:-KiraBot Debug}"
    SWIFT_DEFINES='["DEBUG"]'
    IOS_UITEST_SEED="${IOS_UITEST_SEED:-false}"
    ;;
  *)
    echo "Unsupported IOS_TARGET_MODE: $IOS_TARGET_MODE (expected simulator or device)" >&2
    exit 2
    ;;
esac

test -d "$DARWINKIT/integrations/kotlin-linux-apple"
test -d "$XCODE_APP/Contents/Developer"

# 1. Ensure LLVM 20 / libclang and Swift toolchain are installed for Kotlin/Native + xtool.
if [[ ! -e /usr/lib/llvm-20/lib/libclang.so ]]; then
  sudo apt-get -o Acquire::Retries=3 update -qq
  sudo apt-get -o DPkg::Lock::Timeout=60 install -y -qq --no-install-recommends \
    clang-20 llvm-20 lld-20 libclang-20-dev zstd unzip zip >/dev/null
  so=$(find /usr/lib/llvm-20/lib /usr/lib/x86_64-linux-gnu -maxdepth 1 \( -name 'libclang-20.so*' -o -name 'libclang.so*' \) | head -1)
  test -n "$so"
  sudo ln -sf "$so" /usr/lib/llvm-20/lib/libclang.so
fi
export LLVM_HOME="/usr/lib/llvm-20"
export PATH="$PATH:$LLVM_HOME/bin"
if ! command -v swiftc >/dev/null 2>&1; then
  GITHUB_WORKSPACE="$DARWINKIT" bash "$DARWINKIT/qualification/scripts/setup/swift-linux.sh"
  export PATH="$HOME/.local/share/swift/usr/bin:$PATH"
fi

# Ensure Cargo / Rustup and the Apple iOS target are available for libkira_ssh_bridge.a cinterop.
export CARGO_HOME="${CARGO_HOME:-$HOME/.cargo}"
export RUSTUP_HOME="${RUSTUP_HOME:-$HOME/.rustup}"
export PATH="$CARGO_HOME/bin:$PATH"
if ! command -v cargo >/dev/null 2>&1 || ! command -v rustup >/dev/null 2>&1; then
  echo "Error: cargo/rustup not found on PATH (required for libkira_ssh_bridge.a)" >&2
  exit 1
fi
if ! rustup target list --installed | grep -qx "$RUST_IOS_TARGET"; then
  rustup target add "$RUST_IOS_TARGET"
fi

# 2. Build Kotlin/Native 2.4.21 overlay and prepare Linux->Apple Konan toolchain.
base="$DARWINKIT/integrations/kotlin-linux-apple"
dev="$XCODE_APP/Contents/Developer"
sdk="$(find "$dev/Platforms/$PLATFORM_DIR/Developer/SDKs" -maxdepth 1 -name "$SDK_GLOB" | sort -V | tail -1)"
test -d "$sdk"

export XTOOL_KONAN_TARGET="$KONAN_TARGET"
export XTOOL_WORK="$WORK/konan-work"
export KONAN_DATA_DIR="$WORK/konan-data"
mkdir -p "$XTOOL_WORK" "$KONAN_DATA_DIR" "$WORK/patch" "$WORK/tc"

KOTLIN_VERSION="$KOTLIN_VERSION" XTOOL_WORK="$WORK/patch" bash "$base/scripts/build-fast.sh"
cp "$WORK/patch/patched-utils.jar" "$XTOOL_WORK/patched-utils.jar"

bash "$DARWINKIT/qualification/scripts/setup/xtool-linker.sh" "$WORK/tc/darwin-toolset"
LD64_LLD="$WORK/tc/darwin-toolset/bin/ld64.lld" bash "$base/scripts/toolchain.sh" \
  "$WORK/tc/apple" "$LLVM_HOME" "$dev/Toolchains/XcodeDefault.xctoolchain/usr"

# Rewrite hardcoded /Applications/Xcode.app paths emitted by third-party klibs and add Swift runtime paths.
cat > "$WORK/tc/apple/bin/ld" <<EOF
#!/usr/bin/env bash
set -euo pipefail
args=()
for a in "\$@"; do
  a="\${a//\/Applications\/Xcode.app/$XCODE_APP}"
  args+=("\$a")
done
exec "$WORK/tc/darwin-toolset/bin/ld64.lld" "\${args[@]}" \
  -L"$sdk/usr/lib/swift" \
  -L"$WORK/tc/apple/lib/swift/$SWIFT_SUBDIR"
EOF
chmod 755 "$WORK/tc/apple/bin/ld"

export KOTLIN_VERSION="$KOTLIN_VERSION"
export IOS_MIN="$IOS_MIN"
export SDKROOT="$sdk"
export XTOOL_APPLE_SDKROOT="$sdk"
export APPLE_TOOLCHAIN="$WORK/tc/apple"
export LD64_LLD="$WORK/tc/darwin-toolset/bin/ld64.lld"
export KOTLIN_LINUX_APPLE="$base"
export XTOOL_NATIVE_TOOL="$base/scripts/native-tool"
export XTOOL_INPUT_DIGEST="$(printf '%s|%s|%s' "$XTOOL_KONAN_TARGET" "$SDKROOT" "$KOTLIN_VERSION" | sha256sum | cut -d' ' -f1)"
export XTOOL_FIXTURE_CENTRAL_MIRROR=1

echo "=== Preparing DarwinKit Kotlin/Native $KOTLIN_VERSION overlay (SDK $(basename "$sdk")) ==="
bash "$base/scripts/prepare.sh"

# 3. Install slim Apple SDK into xtool (aligns SwiftShims + SDK cleanly).
export XDG_CONFIG_HOME="$WORK/xdg/config"
export XDG_CACHE_HOME="$WORK/xdg/cache"
export XDG_DATA_HOME="$WORK/xdg/data"
mkdir -p "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME" "$XDG_DATA_HOME"

echo "=== Installing slim Apple SDK into xtool ==="
xtool sdk install --slim "$XCODE_APP"
xtool sdk status

# Workaround for ios-linux/darwinkit#55: OriginalHostCompiler promotes every LC_LINKER_OPTION
# autolink framework from static KMP archives (including Xcode 26's header-only/SubFramework
# UIUtilities) into a hard CLI `-framework <name>`. Wrap ld64.lld to add SubFrameworks if linkable
# and drop non-linkable autolinked frameworks so ld64.lld keeps its normal warning behavior.
REAL_XTOOL_LLD="$(find "$XDG_CONFIG_HOME/swiftpm" -name ld64.lld -type f 2>/dev/null | head -1 || true)"
if [[ -z "$REAL_XTOOL_LLD" ]]; then
  REAL_XTOOL_LLD="$WORK/tc/darwin-toolset/bin/ld64.lld"
fi
test -x "$REAL_XTOOL_LLD"
XTOOL_LD_WRAP="$WORK/tc/xtool-ld-wrap/ld64.lld"
mkdir -p "$(dirname "$XTOOL_LD_WRAP")"
cat > "$XTOOL_LD_WRAP" <<EOF
#!/usr/bin/env python3
import os, shlex, sys

real_lld = "${REAL_XTOOL_LLD}"

def expand_args(raw):
    out = []
    for a in raw:
        if a.startswith("@") and os.path.isfile(a[1:]):
            with open(a[1:], "r", encoding="utf-8") as fh:
                out.extend(shlex.split(fh.read()))
        else:
            out.append(a)
    return out

argv = expand_args(sys.argv[1:])
syslibroot = None
f_dirs = []
i = 0
while i < len(argv):
    a = argv[i]
    if a == "-syslibroot" and i + 1 < len(argv):
        syslibroot = argv[i + 1]
        i += 2
        continue
    if a == "-F" and i + 1 < len(argv):
        f_dirs.append(argv[i + 1])
        i += 2
        continue
    if a.startswith("-F") and len(a) > 2:
        f_dirs.append(a[2:])
    i += 1

def has_linkable(base_dir: str, fw: str) -> bool:
    fw_dir = os.path.join(base_dir, f"{fw}.framework")
    return (
        os.path.exists(os.path.join(fw_dir, f"{fw}.tbd"))
        or os.path.exists(os.path.join(fw_dir, fw))
    )

search_dirs = list(f_dirs)
if syslibroot:
    search_dirs.append(os.path.join(syslibroot, "System/Library/Frameworks"))
sub_dir = os.path.join(syslibroot, "System/Library/SubFrameworks") if syslibroot else None
need_sub_f = False

filtered = []
i = 0
while i < len(argv):
    if argv[i] == "-framework" and i + 1 < len(argv):
        fw = argv[i + 1]
        if any(has_linkable(d, fw) for d in search_dirs):
            filtered.extend(["-framework", fw])
        elif sub_dir and has_linkable(sub_dir, fw):
            need_sub_f = True
            filtered.extend(["-framework", fw])
        else:
            sys.stderr.write(f"[workaround ios-linux/darwinkit#55] dropping non-linkable autolink -framework {fw}\n")
        i += 2
        continue
    filtered.append(argv[i])
    i += 1

if need_sub_f and sub_dir:
    filtered = ["-F", sub_dir] + filtered
os.execv(real_lld, [real_lld] + filtered)
EOF
chmod 755 "$XTOOL_LD_WRAP"

# 4. Generate temporary Info.plist + xtool.yml v2 (cleaned up on exit so repo stays spotless).
cd "$ROOT"
SDK_VERSION="$(python3 -c 'import json, sys; print(json.load(open(sys.argv[1]))["Version"])' "$sdk/SDKSettings.json")"
INFO_PLIST="$WORK/Info.plist"
DEVICE_PLIST_FIELDS=""
if [[ "$IOS_TARGET_MODE" == "device" ]]; then
  DEVICE_PLIST_FIELDS=$(cat <<EOF
  <key>CFBundleSupportedPlatforms</key>
  <array>
    <string>iPhoneOS</string>
  </array>
  <key>DTPlatformName</key><string>iphoneos</string>
  <key>DTSDKName</key><string>iphoneos${SDK_VERSION}</string>
  <key>MinimumOSVersion</key><string>${IOS_MIN}</string>
  <key>UIDeviceFamily</key>
  <array>
    <integer>1</integer>
    <integer>2</integer>
  </array>
  <key>UIRequiredDeviceCapabilities</key>
  <array>
    <string>arm64</string>
  </array>
  <key>CFBundleIcons</key>
  <dict>
    <key>CFBundlePrimaryIcon</key>
    <dict>
      <key>CFBundleIconFiles</key>
      <array>
        <string>AppIcon60x60</string>
      </array>
      <key>CFBundleIconName</key><string>AppIcon</string>
    </dict>
  </dict>
EOF
)
fi

UITEST_SEED_PLIST_LINE=""
if [[ "$IOS_UITEST_SEED" == "true" ]]; then
  UITEST_SEED_PLIST_LINE="  <key>KiraUiTestSeed</key><true/>"
fi

cat > "$INFO_PLIST" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleDevelopmentRegion</key><string>en</string>
  <key>CFBundleDisplayName</key><string>${DISPLAY_NAME}</string>
  <key>CFBundleExecutable</key><string>Kira</string>
  <key>CFBundleIdentifier</key><string>${BUNDLE_ID}</string>
  <key>CFBundleInfoDictionaryVersion</key><string>6.0</string>
  <key>CFBundleName</key><string>Kira</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>1.0.0-rc.2</string>
  <key>CFBundleVersion</key><string>1</string>
${UITEST_SEED_PLIST_LINE}
  <key>KiraVisualTour</key><false/>
  <key>KiraOAuthCallbackHost</key><string>links.kira.invalid</string>
  <key>LSRequiresIPhoneOS</key><true/>
${DEVICE_PLIST_FIELDS}
  <key>UILaunchScreen</key><dict/>
  <key>UIApplicationSceneManifest</key>
  <dict>
    <key>UIApplicationSupportsMultipleScenes</key><false/>
  </dict>
  <key>UISupportedInterfaceOrientations</key>
  <array>
    <string>UIInterfaceOrientationPortrait</string>
    <string>UIInterfaceOrientationLandscapeLeft</string>
    <string>UIInterfaceOrientationLandscapeRight</string>
  </array>
  <key>UISupportedInterfaceOrientations~ipad</key>
  <array>
    <string>UIInterfaceOrientationPortrait</string>
    <string>UIInterfaceOrientationPortraitUpsideDown</string>
    <string>UIInterfaceOrientationLandscapeLeft</string>
    <string>UIInterfaceOrientationLandscapeRight</string>
  </array>
  <key>CADisableMinimumFrameDurationOnPhone</key><true/>
  <key>NSCameraUsageDescription</key><string>Kira uses the camera when you take a photo to attach to a chat.</string>
  <key>NSPhotoLibraryUsageDescription</key><string>Kira accesses selected photos when you attach images to a chat.</string>
  <key>NSMicrophoneUsageDescription</key><string>Kira uses the microphone when you record voice messages or start a live voice session.</string>
  <key>NSCalendarsUsageDescription</key><string>Kira reads upcoming events from your device calendars to show your Today schedule.</string>
  <key>NSCalendarsFullAccessUsageDescription</key><string>Kira reads upcoming events from your device calendars to show your Today schedule.</string>
  <key>NSLocalNetworkUsageDescription</key><string>Kira connects to local AI model servers and T3 Code machines on your local network.</string>
  <key>NSFaceIDUsageDescription</key><string>Kira uses Face ID to unlock your encrypted local vault.</string>
  <key>CFBundleURLTypes</key>
  <array>
    <dict>
      <key>CFBundleTypeRole</key><string>Editor</string>
      <key>CFBundleURLName</key><string>dev.kira.app</string>
      <key>CFBundleURLSchemes</key>
      <array>
        <string>kira</string>
      </array>
    </dict>
  </array>
  <key>NSAppTransportSecurity</key>
  <dict>
    <key>NSAllowsArbitraryLoads</key><false/>
    <key>NSAllowsLocalNetworking</key><true/>
  </dict>
  <key>UIBackgroundModes</key>
  <array>
    <string>fetch</string>
    <string>processing</string>
    <string>remote-notification</string>
  </array>
  <key>BGTaskSchedulerPermittedIdentifiers</key>
  <array>
    <string>dev.kira.bg.notification_refill</string>
    <string>dev.kira.bg.t3_poll</string>
    <string>dev.kira.bg.trash_purge</string>
    <string>dev.kira.bg.attachment_gc</string>
  </array>
</dict>
</plist>
PLIST

cleanup_xtool_files() {
  rm -f "$ROOT/xtool.yml"
  rm -rf "$ROOT/xtool" "$ROOT/.xtool-tmp"
}
trap cleanup_xtool_files EXIT

SIM_ENTITLEMENTS_YAML=""
if [[ "$IOS_TARGET_MODE" == "simulator" ]]; then
  SIM_ENTITLEMENTS_YAML=$(cat <<EOF
  entitlementsPath: "testing/ci/ios-uitest.entitlements"
  simulatorEntitlementsOverrides:
    application-identifier: "KIRATEST00.${BUNDLE_ID}"
    keychain-access-groups:
      - "KIRATEST00.${BUNDLE_ID}"
EOF
)
fi

cat > "$ROOT/xtool.yml" <<YAML
version: 2
product: Kira
bundleID: "${BUNDLE_ID}"
host:
  moduleName: "Kira"
  deploymentTarget: "${IOS_MIN}"
  marketingVersion: "1.0.0-rc.2"
  buildVersion: "1"
  sources: ["app/ios/Kira/KiraIOSApp.swift", "app/ios/Kira/KiraLiveBrowserBridge.swift"]
  debugSwiftDefines: ${SWIFT_DEFINES}
  extraSwiftFlags: ["-use-ld=lld", "-ld-path=${XTOOL_LD_WRAP}"]
  infoPath: "${INFO_PLIST}"
${SIM_ENTITLEMENTS_YAML}
frameworks:
  - producer: "gradle"
    wrapper: "testing/ci/xtool-gradle-bridge"
    root: "."
    module: ":app:shared"
    name: "KiraShared"
    linkage: "static"
    bundleID: "dev.kira.shared"
    gradleArgs:
      - ":core:database:cinteropSqlite3mc{GradleTarget}"
      - ":integrations:daemon-client:cinteropKiraSsh{GradleTarget}"
    preLinkTasks:
      - ":app:shared:compileKotlin{GradleTarget}"
    preLinkGradleArgs:
      - "--max-workers=1"
      - "--no-configuration-cache"
      - "-Pkotlin.disableSwiftPMImport=true"
    linkGradleArgs:
      - "--max-workers=1"
      - "--no-configuration-cache"
      - "-Dorg.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8"
      - "-Pkotlin.native.disableCompilerDaemon=true"
      - "-Pkotlin.native.jvmArgs=-Xmx5g"
      - "-Pkotlin.disableSwiftPMImport=true"
    retryTransientRepoFailures: true
    composeResourcesTask: ":app:shared:{gradleTarget}AggregateResources"
    composeResourcesPath: "app/shared/build/kotlin-multiplatform-resources/aggregated-resources/{gradleTarget}"
resources:
  - app/ios/Kira/PrivacyInfo.xcprivacy
  - app/ios/Kira/kira_chime.caf
YAML

echo "=== Building Kira.app via xtool dev build (${XTOOL_TRIPLE}) ==="
rm -rf "$ROOT/xtool"
unset XTOOL_ACTOOL XTOOL_IBTOOL
xtool dev build --configuration debug --triple "$XTOOL_TRIPLE" --receipt "$WORK/xtool-receipt.json"
test -d "$ROOT/xtool/Kira.app"

APP_OUT="$WORK/Kira.app"
rm -rf "$APP_OUT"
cp -a "$ROOT/xtool/Kira.app" "$APP_OUT"

if [[ "$IOS_TARGET_MODE" == "device" ]]; then
  # Bundle AppIcon PNGs from Assets.xcassets so KiraBot Debug shows a crisp Home Screen icon.
  python3 - "$ROOT/app/ios/Kira/Assets.xcassets/AppIcon.appiconset/Kira-default.png" "$APP_OUT" <<'PY'
import os, shutil, sys
src, app_dir = sys.argv[1], sys.argv[2]
if os.path.isfile(src):
    try:
        from PIL import Image
        img = Image.open(src).convert("RGBA")
        for name, sz in (("AppIcon60x60@2x.png", 120), ("AppIcon60x60@3x.png", 180), ("AppIcon76x76@2x~ipad.png", 152)):
            img.resize((sz, sz), Image.Resampling.LANCZOS).save(os.path.join(app_dir, name))
    except Exception:
        shutil.copy2(src, os.path.join(app_dir, "AppIcon60x60@3x.png"))
PY
else
  # Ad-hoc sign with simulator keychain entitlements so KeychainSecretStore works inside x86sim.
  rcodesign sign --entitlements-xml-path "$ROOT/testing/ci/ios-uitest.entitlements" "$APP_OUT"
fi

echo "=== Verifying built Kira.app Mach-O & Compose resources ==="
test -x "$APP_OUT/Kira"
"$LLVM_HOME/bin/llvm-readobj" --file-headers --macho-version-min "$APP_OUT/Kira"
ls -la "$APP_OUT"
if [[ -d "$APP_OUT/compose-resources" ]]; then
  echo "Verified compose-resources bundled inside $APP_OUT/compose-resources"
fi

echo "Built and signed $APP_OUT"
if [[ -n "${GITHUB_ENV:-}" ]]; then
  echo "KIRA_APP=$APP_OUT" >> "$GITHUB_ENV"
fi
