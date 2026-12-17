#!/usr/bin/env bash
# Builds Kira's iOS Simulator app (KiraShared.framework + Compose resources + Kira.app)
# on ubuntu-24.04 using ios-linux/darwinkit v1.1.5 and our private GHCR Apple SDK package.
set -euo pipefail
umask 077

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
DARWINKIT="${DARWINKIT_DIR:-$ROOT/.darwinkit}"
KOTLIN_VERSION="${KOTLIN_VERSION:-2.4.21}"
IOS_MIN="${IOS_MIN:-17.0}"
XCODE_APP="${XCODE_APP:-/mnt/darwinkit/Xcode.app}"
WORK="${RUNNER_TEMP:-/tmp}/kira-ios-linux"
mkdir -p "$WORK"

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

# 2. Build Kotlin/Native 2.4.21 overlay and prepare Linux->ios_simulator_arm64 Konan toolchain.
base="$DARWINKIT/integrations/kotlin-linux-apple"
dev="$XCODE_APP/Contents/Developer"
sdk="$(find "$dev/Platforms/iPhoneSimulator.platform/Developer/SDKs" -maxdepth 1 -name 'iPhoneSimulator[0-9]*.sdk' | sort -V | tail -1)"
test -d "$sdk"

export XTOOL_KONAN_TARGET="ios_simulator_arm64"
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
  -L"$WORK/tc/apple/lib/swift/iphonesimulator"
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

# 4. Generate temporary Info.plist + xtool.yml v2 (cleaned up on exit so repo stays spotless).
cd "$ROOT"
INFO_PLIST="$WORK/Info.plist"
cat > "$INFO_PLIST" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleDevelopmentRegion</key><string>en</string>
  <key>CFBundleDisplayName</key><string>Kira</string>
  <key>CFBundleExecutable</key><string>Kira</string>
  <key>CFBundleIdentifier</key><string>dev.kira.app.uitest</string>
  <key>CFBundleInfoDictionaryVersion</key><string>6.0</string>
  <key>CFBundleName</key><string>Kira</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>1.0.0-rc.2</string>
  <key>CFBundleVersion</key><string>1</string>
  <key>KiraUiTestSeed</key><true/>
  <key>KiraVisualTour</key><false/>
  <key>KiraOAuthCallbackHost</key><string>links.kira.invalid</string>
  <key>LSRequiresIPhoneOS</key><true/>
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
  <key>NSMicrophoneUsageDescription</key><string>Kira uses the microphone when you record voice messages or start a live voice session.</string>
  <key>NSCalendarsUsageDescription</key><string>Kira reads upcoming events from your device calendars to show your Today schedule.</string>
  <key>NSCalendarsFullAccessUsageDescription</key><string>Kira reads upcoming events from your device calendars to show your Today schedule.</string>
  <key>NSLocalNetworkUsageDescription</key><string>Kira connects to local AI model servers and T3 Code machines on your local network.</string>
  <key>NSFaceIDUsageDescription</key><string>Kira uses Face ID to unlock your encrypted local vault.</string>
  <key>NSAppTransportSecurity</key>
  <dict>
    <key>NSAllowsArbitraryLoads</key><false/>
    <key>NSAllowsLocalNetworking</key><true/>
  </dict>
  <key>UIBackgroundModes</key>
  <array>
    <string>fetch</string>
    <string>processing</string>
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

cat > "$ROOT/xtool.yml" <<YAML
version: 2
product: Kira
bundleID: "dev.kira.app.uitest"
host:
  moduleName: "Kira"
  deploymentTarget: "${IOS_MIN}"
  marketingVersion: "1.0.0-rc.2"
  buildVersion: "1"
  sources: ["app/ios/Kira/KiraIOSApp.swift"]
  debugSwiftDefines: ["DEBUG", "UI_TEST"]
  infoPath: "${INFO_PLIST}"
  entitlementsPath: "testing/ci/ios-uitest.entitlements"
  simulatorEntitlementsOverrides:
    application-identifier: "KIRATEST00.dev.kira.app.uitest"
    keychain-access-groups:
      - "KIRATEST00.dev.kira.app.uitest"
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
YAML

echo "=== Building Kira.app via xtool dev build (arm64-apple-ios-simulator) ==="
rm -rf "$ROOT/xtool"
unset XTOOL_ACTOOL XTOOL_IBTOOL
xtool dev build --configuration debug --triple arm64-apple-ios-simulator --receipt "$WORK/xtool-receipt.json"
test -d "$ROOT/xtool/Kira.app"

APP_OUT="$WORK/Kira.app"
rm -rf "$APP_OUT"
cp -a "$ROOT/xtool/Kira.app" "$APP_OUT"

# Ad-hoc sign with simulator keychain entitlements so KeychainSecretStore works inside x86sim.
rcodesign sign --entitlements-xml-path "$ROOT/testing/ci/ios-uitest.entitlements" "$APP_OUT"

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
