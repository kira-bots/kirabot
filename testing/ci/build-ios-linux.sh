#!/usr/bin/env bash
# Builds Kira's iOS Simulator app (KiraShared.framework + Kira.app) on ubuntu-24.04 using ios-linux/darwinkit.
# Expects:
#   - darwinkit checked out at .darwinkit (v1.1.5)
#   - setup-toolchain + setup-apple-sdk already run (SDKROOT, xtool, x86sim, rcodesign on PATH)
#   - XCODE_APP pointing at staged Xcode.app (or SDKROOT pointing at iPhoneSimulator*.sdk)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
DARWINKIT="${DARWINKIT_DIR:-$ROOT/.darwinkit}"
KOTLIN_VERSION="${KOTLIN_VERSION:-2.4.21}"
WORK="${RUNNER_TEMP:-/tmp}/kira-ios-linux"
mkdir -p "$WORK"

export XTOOL_KONAN_TARGET="ios_simulator_arm64"
export XTOOL_WORK="$WORK/konan-work"
mkdir -p "$XTOOL_WORK"

# 1. Install LLVM 20 / libclang for Kotlin/Native Linux-to-Apple cinterop if missing.
if [[ ! -e /usr/lib/llvm-20/lib/libclang.so ]]; then
  sudo apt-get -o Acquire::Retries=3 update -qq
  sudo apt-get -o DPkg::Lock::Timeout=60 install -y -qq --no-install-recommends \
    clang-20 llvm-20 lld-20 libclang-20-dev zstd unzip zip >/dev/null
  so=$(find /usr/lib/llvm-20/lib /usr/lib/x86_64-linux-gnu -maxdepth 1 \( -name 'libclang-20.so*' -o -name 'libclang.so*' \) | head -1)
  test -n "$so"
  sudo ln -sf "$so" /usr/lib/llvm-20/lib/libclang.so
fi
export LLVM_HOME="/usr/lib/llvm-20"

# 2. Build the versioned Kotlin/Native native-utils overlay & prepare patched Konan distribution.
KOTLIN_VERSION="$KOTLIN_VERSION" XTOOL_WORK="$WORK/patch" "$DARWINKIT/integrations/kotlin-linux-apple/scripts/build-fast.sh"
cp "$WORK/patch/patched-utils.jar" "$XTOOL_WORK/patched-utils.jar"

if [[ -n "${XCODE_APP:-}" && -d "$XCODE_APP/Contents/Developer" ]]; then
  dev="$XCODE_APP/Contents/Developer"
  sdk=$(find "$dev/Platforms/iPhoneSimulator.platform/Developer/SDKs" -maxdepth 1 -name 'iPhoneSimulator[0-9]*.sdk' | sort -V | tail -1)
  test -d "$sdk"
  export SDKROOT="$sdk"
  tc="$WORK/tc"
  bash "$DARWINKIT/qualification/scripts/setup/xtool-linker.sh" "$tc/darwin-toolset"
  LD64_LLD="$tc/darwin-toolset/bin/ld64.lld" bash "$DARWINKIT/integrations/kotlin-linux-apple/scripts/toolchain.sh" \
    "$tc/apple" "$LLVM_HOME" "$dev/Toolchains/XcodeDefault.xctoolchain/usr"
  export APPLE_TOOLCHAIN="$tc/apple"
  export LD64_LLD="$tc/darwin-toolset/bin/ld64.lld"
fi

export XTOOL_INPUT_DIGEST="$(printf '%s|%s|%s' "$XTOOL_KONAN_TARGET" "${SDKROOT:-}" "$KOTLIN_VERSION" | sha256sum | cut -d' ' -f1)"
export XTOOL_NATIVE_TOOL="$DARWINKIT/integrations/kotlin-linux-apple/scripts/native-tool"

"$DARWINKIT/integrations/kotlin-linux-apple/scripts/prepare.sh"

# 3. Compile KiraShared.framework for iosSimulatorArm64 (including sqlite3mc cinterop) on Linux.
cd "$ROOT"
./gradlew \
  -I "$DARWINKIT/integrations/kotlin-linux-apple/scripts/export.init.gradle" \
  :app:shared:linkDebugFrameworkIosSimulatorArm64 \
  --no-configuration-cache

FRAMEWORK="$ROOT/app/shared/build/bin/iosSimulatorArm64/debugFramework/KiraShared.framework"
test -d "$FRAMEWORK"

# 4. Build Kira.app wrapper around KiraShared.framework via x86sim swiftbuild / xcodebuild and sign with rcodesign.
mkdir -p "$ROOT/app/shared/build/xcode-frameworks/UITest/iphonesimulator"
rm -rf "$ROOT/app/shared/build/xcode-frameworks/UITest/iphonesimulator/KiraShared.framework"
cp -R "$FRAMEWORK" "$ROOT/app/shared/build/xcode-frameworks/UITest/iphonesimulator/KiraShared.framework"

x86sim dev setup swiftbuild || true

APP_OUT="$WORK/Kira.app"
rm -rf "$APP_OUT"
mkdir -p "$APP_OUT/Frameworks"
cp -R "$FRAMEWORK" "$APP_OUT/Frameworks/KiraShared.framework"

# Compile KiraIOSApp.swift against KiraShared.framework for arm64-apple-ios17.0-simulator
x86sim tool swiftc \
  -target arm64-apple-ios17.0-simulator \
  -sdk "$SDKROOT" \
  -DDEBUG -DUI_TEST \
  -F "$APP_OUT/Frameworks" \
  -Xlinker -rpath -Xlinker @executable_path/Frameworks \
  -framework KiraShared -framework SwiftUI -framework UIKit \
  "$ROOT/app/ios/Kira/KiraIOSApp.swift" \
  -o "$APP_OUT/Kira"

cat > "$APP_OUT/Info.plist" <<'PLIST'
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
  <key>LSRequiresIPhoneOS</key><true/>
  <key>MinimumOSVersion</key><string>17.0</string>
  <key>UIDeviceFamily</key><array><integer>1</integer><integer>2</integer></array>
  <key>UILaunchScreen</key><dict/>
  <key>NSAppTransportSecurity</key>
  <dict>
    <key>NSAllowsArbitraryLoads</key><false/>
    <key>NSAllowsLocalNetworking</key><true/>
  </dict>
  <key>NSMicrophoneUsageDescription</key><string>Kira uses the microphone when you record voice messages or start a live voice session.</string>
  <key>NSCalendarsUsageDescription</key><string>Kira reads upcoming events from your device calendars to show your Today schedule.</string>
  <key>NSFaceIDUsageDescription</key><string>Kira uses Face ID to unlock your encrypted local vault.</string>
</dict>
</plist>
PLIST

rcodesign sign --entitlements-xml-path "$ROOT/testing/ci/ios-uitest.entitlements" "$APP_OUT"
echo "Built and signed $APP_OUT"
if [[ -n "${GITHUB_ENV:-}" ]]; then
  echo "KIRA_APP=$APP_OUT" >> "$GITHUB_ENV"
fi
