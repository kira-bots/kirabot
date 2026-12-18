#!/usr/bin/env python3
"""Sign a Linux-built arm64-apple-ios Kira.app with an Apple Development certificate + profile,
package it as an .ipa, and install (+ launch) it on a physical iPhone over Tailscale via
ui-test-actions v5.5.0's RemotePhysicalIosDriver (backend_mode="native", wan_tuning=True).
"""
from __future__ import annotations

import base64
import gzip
import ipaddress
import json
import os
import plistlib
import shutil
import stat
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path
from typing import Any


def _mask(value: str) -> None:
    clean = (value or "").strip()
    if clean and "\n" not in clean and "\r" not in clean:
        print(f"::add-mask::{clean}", flush=True)


def _wipe_and_unlink(path: Path) -> None:
    try:
        if path.is_file():
            size = path.stat().st_size
            with open(path, "r+b") as fh:
                fh.write(b"\x00" * size)
                fh.flush()
            path.unlink()
    except OSError:
        pass


def _decode_b64(raw: str, label: str) -> bytes:
    cleaned = "".join(raw.split())
    if not cleaned:
        raise SystemExit(f"Missing required base64 payload for {label}.")
    try:
        return base64.b64decode(cleaned)
    except Exception as exc:
        raise SystemExit(f"Invalid base64 payload for {label}: {exc}") from exc


def _load_signing_materials() -> tuple[bytes, str, bytes]:
    """Load (p12_bytes, p12_password, mobileprovision_bytes) from individual env secrets
    or fall back to ui-test-actions's consolidated UITA_IOS_SIGNING_BUNDLE.
    """
    cert_b64 = os.environ.get("IOS_DEV_CERTIFICATE_BASE64", "").strip()
    cert_pass = os.environ.get("IOS_DEV_CERTIFICATE_PASSWORD", "")
    prof_b64 = os.environ.get("IOS_DEV_PROVISIONING_PROFILE_BASE64", "").strip()

    if cert_b64 and prof_b64:
        return (
            _decode_b64(cert_b64, "IOS_DEV_CERTIFICATE_BASE64"),
            cert_pass,
            _decode_b64(prof_b64, "IOS_DEV_PROVISIONING_PROFILE_BASE64"),
        )

    bundle_raw = os.environ.get("UITA_IOS_SIGNING_BUNDLE", "").strip()
    if not bundle_raw:
        raise SystemExit(
            "Provide IOS_DEV_CERTIFICATE_BASE64 + IOS_DEV_PROVISIONING_PROFILE_BASE64 "
            "or UITA_IOS_SIGNING_BUNDLE."
        )

    decoded = _decode_b64(bundle_raw, "UITA_IOS_SIGNING_BUNDLE")
    if decoded[:2] == b"\x1f\x8b":
        decoded = gzip.decompress(decoded)
    doc = json.loads(decoded.decode("utf-8"))
    p12_b64 = doc.get("p12_b64") or doc.get("cert_p12_b64") or doc.get("certificate_p12_b64") or ""
    pw = doc.get("p12_password") or doc.get("password") or ""
    p_b64 = (
        doc.get("fixture_profile_b64")
        or doc.get("app_profile_b64")
        or doc.get("profile_b64")
        or ""
    )
    if not p12_b64 or not p_b64:
        raise SystemExit("UITA_IOS_SIGNING_BUNDLE is missing p12 or provisioning profile entries.")
    return _decode_b64(p12_b64, "bundle.p12"), str(pw), _decode_b64(p_b64, "bundle.profile")


def _extract_profile_plist(profile_bytes: bytes) -> dict[str, Any]:
    start = profile_bytes.find(b"<?xml")
    end = profile_bytes.find(b"</plist>")
    if start < 0 or end < 0:
        raise SystemExit("Could not locate XML plist inside .mobileprovision CMS payload.")
    doc = plistlib.loads(profile_bytes[start : end + len(b"</plist>")])
    if not isinstance(doc, dict):
        raise SystemExit("Provisioning profile plist root is not a dictionary.")
    return doc


def _build_entitlements(profile: dict[str, Any], bundle_id: str, expected_team: str) -> bytes:
    teams = profile.get("TeamIdentifier") or []
    if not teams:
        raise SystemExit("Provisioning profile is missing TeamIdentifier.")
    team_id = str(teams[0]).strip()
    if expected_team and team_id != expected_team:
        raise SystemExit(f"Team ID mismatch: expected {expected_team!r}, profile has {team_id!r}.")

    raw_ent = dict(profile.get("Entitlements") or {})
    if raw_ent.get("get-task-allow") is not True:
        raise SystemExit("Provisioning profile must have get-task-allow=true (Apple Development profile).")

    app_id = str(raw_ent.get("application-identifier") or "")
    concrete_app_id = f"{team_id}.{bundle_id}"
    if app_id.endswith(".*"):
        prefix = app_id[:-1]
        if not concrete_app_id.startswith(prefix):
            raise SystemExit(f"Bundle ID {bundle_id!r} does not match profile pattern {app_id!r}.")
    elif app_id != concrete_app_id:
        raise SystemExit(f"Bundle ID {bundle_id!r} does not match explicit profile {app_id!r}.")

    entitlements: dict[str, Any] = {
        "application-identifier": concrete_app_id,
        "com.apple.developer.team-identifier": team_id,
        "get-task-allow": True,
        "keychain-access-groups": [concrete_app_id],
    }

    # Preserve concrete associated-domains if present, dropping raw wildcard "*" which iOS rejects in app entitlements.
    assoc = raw_ent.get("com.apple.developer.associated-domains")
    if isinstance(assoc, list):
        concrete_domains = [str(d) for d in assoc if str(d).strip() and str(d).strip() != "*"]
        if concrete_domains:
            entitlements["com.apple.developer.associated-domains"] = concrete_domains

    return plistlib.dumps(entitlements, fmt=plistlib.FMT_XML)


def _sign_app(
    app_dir: Path,
    p12_file: Path,
    pass_file: Path,
    entitlements_file: Path,
    profile_bytes: bytes,
) -> None:
    rcodesign = shutil.which("rcodesign")
    if not rcodesign:
        raise SystemExit("rcodesign binary not found on PATH.")

    (app_dir / "embedded.mobileprovision").write_bytes(profile_bytes)

    def _base_cmd() -> list[str]:
        cmd = [rcodesign, "sign", "--p12-file", str(p12_file)]
        if pass_file.stat().st_size > 0:
            cmd.extend(["--p12-password-file", str(pass_file)])
        else:
            cmd.extend(["--p12-password", ""])
        return cmd

    # Sign nested frameworks / dylibs first if any exist.
    fw_dir = app_dir / "Frameworks"
    if fw_dir.is_dir():
        for child in sorted(fw_dir.iterdir()):
            if child.suffix in (".framework", ".dylib"):
                subprocess.run([*_base_cmd(), str(child)], check=True)

    subprocess.run(
        [*_base_cmd(), "--entitlements-xml-file", str(entitlements_file), str(app_dir)],
        check=True,
    )


def _package_ipa(app_dir: Path, ipa_path: Path) -> None:
    ipa_path.parent.mkdir(parents=True, exist_ok=True)
    if ipa_path.exists():
        ipa_path.unlink()
    base_name = app_dir.name
    with zipfile.ZipFile(ipa_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for root, dirs, files in os.walk(app_dir):
            rel_root = Path(root).relative_to(app_dir)
            for d in sorted(dirs):
                full_d = Path(root) / d
                if full_d.is_symlink():
                    info = zipfile.ZipInfo(str(Path("Payload") / base_name / rel_root / d))
                    info.create_system = 3
                    info.external_attr = (stat.S_IFLNK | 0o777) << 16
                    zf.writestr(info, os.readlink(full_d))
            for f in sorted(files):
                full_f = Path(root) / f
                arcname = str(Path("Payload") / base_name / rel_root / f)
                if full_f.is_symlink():
                    info = zipfile.ZipInfo(arcname)
                    info.create_system = 3
                    info.external_attr = (stat.S_IFLNK | 0o777) << 16
                    zf.writestr(info, os.readlink(full_f))
                else:
                    st = full_f.stat()
                    info = zipfile.ZipInfo.from_file(full_f, arcname)
                    info.external_attr = (stat.S_IFREG | stat.S_IMODE(st.st_mode)) << 16
                    with open(full_f, "rb") as fh:
                        zf.writestr(info, fh.read(), compress_type=zipfile.ZIP_DEFLATED)


def main() -> int:
    raw_ip = os.environ.get("IOS_DEVICE_IP", "").strip().strip("[]")
    if not raw_ip:
        raise SystemExit("IOS_DEVICE_IP is required.")
    validated_ip = str(ipaddress.ip_address(raw_ip))
    _mask(validated_ip)

    bundle_id = os.environ.get("IOS_BUNDLE_ID", "dev.kira.app.debug").strip()
    expected_team = os.environ.get("IOS_DEVELOPMENT_TEAM", "").strip()
    pairing_bundle = os.environ.get("UITA_IOS_PAIRING_BUNDLE", "").strip()
    if not pairing_bundle:
        raise SystemExit("UITA_IOS_PAIRING_BUNDLE is required.")

    kira_app = Path(os.environ.get("KIRA_APP", "")).resolve()
    if not kira_app.is_dir():
        raise SystemExit(f"KIRA_APP directory not found: {kira_app}")

    runner_temp = Path(os.environ.get("RUNNER_TEMP", tempfile.gettempdir()))
    ipa_path = runner_temp / "KiraBot-Debug.ipa"
    screenshot_path = runner_temp / "iphone-launch.png"
    launch_after_install = os.environ.get("LAUNCH_AFTER_INSTALL", "true").lower() != "false"
    capture_screenshot = os.environ.get("CAPTURE_SCREENSHOT", "true").lower() != "false"

    p12_bytes, p12_password, profile_bytes = _load_signing_materials()
    if p12_password:
        _mask(p12_password)

    profile = _extract_profile_plist(profile_bytes)
    entitlements_xml = _build_entitlements(profile, bundle_id, expected_team)
    print(f"Validated Apple Development profile for {bundle_id} (team {profile['TeamIdentifier'][0]}).", flush=True)

    sec_dir = Path(tempfile.mkdtemp(prefix="kira-sign-"))
    os.chmod(sec_dir, 0o700)
    p12_file = sec_dir / "dev.p12"
    pass_file = sec_dir / "dev.pass"
    ent_file = sec_dir / "entitlements.plist"
    try:
        for fp, data in (
            (p12_file, p12_bytes),
            (pass_file, p12_password.encode("utf-8")),
            (ent_file, entitlements_xml),
        ):
            fd = os.open(fp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "wb") as fh:
                fh.write(data)

        print(f"Signing {kira_app.name} with rcodesign...", flush=True)
        _sign_app(kira_app, p12_file, pass_file, ent_file, profile_bytes)
        print(f"Packaging {ipa_path.name}...", flush=True)
        _package_ipa(kira_app, ipa_path)
        print(f"Packaged signed IPA ({ipa_path.stat().st_size} bytes).", flush=True)
    finally:
        for fp in (p12_file, pass_file, ent_file):
            _wipe_and_unlink(fp)
        shutil.rmtree(sec_dir, ignore_errors=True)

    harness_dir = Path(os.environ.get("UI_HARNESS_DIR", ".ui-harness")).resolve()
    if not (harness_dir / "ios_physical_driver.py").is_file():
        raise SystemExit(f"ui-test-actions ios_physical_driver.py not found under {harness_dir}")
    sys.path.insert(0, str(harness_dir))
    from ios_physical_driver import RemotePhysicalIosDriver  # type: ignore[import-not-found]

    print(f"Connecting to physical iPhone over Tailscale (native backend, wan_tuning=True)...", flush=True)
    driver = RemotePhysicalIosDriver(
        remote_host=validated_ip,
        pairing_bundle=pairing_bundle,
        backend_mode="native",
        transport_label="tailscale",
        target_bundle_id=bundle_id,
        app_ids={bundle_id},
        app_installs={bundle_id: str(ipa_path)},
        wan_tuning=True,
    )
    try:
        driver.start()
        print("Connected to physical iPhone. Installing signed IPA...", flush=True)
        # Over Tailscale WAN/DERP, uploading a ~28 MiB IPA plus iOS installation_proxy unpack can exceed 420s.
        _orig_run = driver._loop_thread.run
        driver._loop_thread.run = lambda coro, timeout=60.0: _orig_run(coro, timeout=max(float(timeout), 900.0))
        try:
            install_res = driver.execute("app.install", {"id": bundle_id})
        finally:
            driver._loop_thread.run = _orig_run
        print(
            f"Installed {install_res.get('id')} ({install_res.get('size_bytes')} bytes, "
            f"sha256={str(install_res.get('sha256', ''))[:12]}).",
            flush=True,
        )

        if launch_after_install:
            launch_res = driver.execute("app.launch", {"id": bundle_id})
            print(f"Launched {launch_res.get('id')} (pid={launch_res.get('pid')}).", flush=True)
            if capture_screenshot:
                time.sleep(4.0)
                try:
                    png = driver.capture()
                    screenshot_path.write_bytes(png)
                    print(f"Captured launch screenshot ({len(png)} bytes).", flush=True)
                except Exception as exc:
                    print(f"Screenshot capture skipped ({exc}); install & launch succeeded.", flush=True)
    finally:
        driver.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
