#!/usr/bin/env python3
"""Sign a Linux-built arm64-apple-ios Kira.app with an Apple Development certificate + profile,
package it as an .ipa, and install (+ launch) it on a physical iPhone over Tailscale via
ui-test-actions v5.7.3's RemotePhysicalIosDriver (backend_mode="native", wan_tuning=True).
"""
from __future__ import annotations

import asyncio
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
from contextlib import suppress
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
    }

    # Preserve shared keychain-access-groups (expanding $(AppIdentifierPrefix) and dropping wildcards).
    keychain_groups: list[str] = [concrete_app_id]
    raw_kcg = raw_ent.get("keychain-access-groups")
    if isinstance(raw_kcg, list):
        for entry in raw_kcg:
            group = str(entry).strip().replace("$(AppIdentifierPrefix)", f"{team_id}.")
            if not group or group.endswith(".*") or group == "*":
                continue
            if group not in keychain_groups:
                keychain_groups.append(group)
    entitlements["keychain-access-groups"] = keychain_groups

    # Preserve APNs environment (development / production) when granted by the profile.
    aps_env = str(raw_ent.get("aps-environment") or "").strip()
    if aps_env in ("development", "production"):
        entitlements["aps-environment"] = aps_env

    # Preserve concrete App Groups when granted by the profile.
    app_groups = raw_ent.get("com.apple.security.application-groups")
    concrete_groups: list[str] = []
    if isinstance(app_groups, list):
        concrete_groups = [
            str(g).strip()
            for g in app_groups
            if str(g).strip() and "*" not in str(g)
        ]
        if concrete_groups:
            entitlements["com.apple.security.application-groups"] = concrete_groups

    print(
        f"Profile entitlements for {bundle_id}: "
        f"aps-environment={aps_env or 'NONE (push notifications not enabled on profile)'}, "
        f"app-groups={concrete_groups or 'NONE'}, "
        f"keychain-groups={len(keychain_groups)}",
        flush=True,
    )

    # Preserve concrete associated-domains if present, dropping raw wildcard "*" which iOS rejects in app entitlements.
    assoc = raw_ent.get("com.apple.developer.associated-domains")
    if isinstance(assoc, list):
        concrete_domains = [str(d) for d in assoc if str(d).strip() and str(d).strip() != "*"]
        if concrete_domains:
            entitlements["com.apple.developer.associated-domains"] = concrete_domains

    return plistlib.dumps(entitlements, fmt=plistlib.FMT_XML)


def _discover_app_extensions(app_dir: Path) -> list[tuple[Path, str]]:
    """Return sorted ``(appex_path, bundle_id)`` pairs for every ``PlugIns/*.appex`` inside ``app_dir``."""
    plugins_dir = app_dir / "PlugIns"
    if not plugins_dir.is_dir():
        return []
    found: list[tuple[Path, str]] = []
    for child in sorted(plugins_dir.iterdir()):
        if child.suffix != ".appex" or not child.is_dir():
            continue
        info_plist = child / "Info.plist"
        if not info_plist.is_file():
            raise SystemExit(f"App extension {child.name} is missing Info.plist.")
        doc = plistlib.loads(info_plist.read_bytes())
        if not isinstance(doc, dict) or not str(doc.get("CFBundleIdentifier") or "").strip():
            raise SystemExit(f"App extension {child.name} Info.plist is missing CFBundleIdentifier.")
        found.append((child, str(doc["CFBundleIdentifier"]).strip()))
    return found


def _load_extension_profiles() -> dict[str, bytes]:
    """Load optional per-extension provisioning profiles keyed by bundle ID or ``.appex`` stem."""
    profiles: dict[str, bytes] = {}
    raw_json = os.environ.get("IOS_EXTENSION_PROFILES_JSON", "").strip()
    if raw_json:
        try:
            doc = json.loads(raw_json)
        except json.JSONDecodeError:
            doc = json.loads(_decode_b64(raw_json, "IOS_EXTENSION_PROFILES_JSON").decode("utf-8"))
        if isinstance(doc, dict):
            for key, val in doc.items():
                if isinstance(val, str) and val.strip():
                    profiles[str(key).strip()] = _decode_b64(val, f"IOS_EXTENSION_PROFILES_JSON[{key}]")

    for env_key, stem in (
        ("IOS_NSE_PROVISIONING_PROFILE_BASE64", "KiraNotificationService"),
        ("IOS_SHARE_EXT_PROVISIONING_PROFILE_BASE64", "KiraShareExtension"),
    ):
        val = os.environ.get(env_key, "").strip()
        if val:
            profiles[stem] = _decode_b64(val, env_key)

    bundle_raw = os.environ.get("UITA_IOS_SIGNING_BUNDLE", "").strip()
    if bundle_raw:
        with suppress(Exception):
            decoded = _decode_b64(bundle_raw, "UITA_IOS_SIGNING_BUNDLE")
            if decoded[:2] == b"\x1f\x8b":
                decoded = gzip.decompress(decoded)
            doc = json.loads(decoded.decode("utf-8"))
            ext_map = doc.get("extension_profiles")
            if isinstance(ext_map, dict):
                for key, val in ext_map.items():
                    if isinstance(val, str) and val.strip() and str(key).strip() not in profiles:
                        profiles[str(key).strip()] = _decode_b64(val, f"bundle.extension_profiles[{key}]")
    return profiles


def _toml_quote(value: str) -> str:
    escaped = value.replace("\\", "\\\\").replace('"', '\\"')
    return f'"{escaped}"'


def _build_rcodesign_toml(
    root_entitlements_file: Path,
    extension_entitlements: dict[str, Path],
) -> str:
    """Build a path-scoped ``rcodesign`` TOML config for multi-extension iOS signing.

    Each nested ``PlugIns/<Name>.appex`` receives its own entitlements XML plist while the root
    ``.app`` bundle receives ``root_entitlements_file``.
    """
    lines = [
        "[default.sign]",
        f"entitlements_xml_file = {_toml_quote(str(root_entitlements_file))}",
        "",
    ]
    for rel_path in sorted(extension_entitlements):
        ent_path = extension_entitlements[rel_path]
        lines.extend(
            [
                f"[default.sign.path.{_toml_quote(rel_path)}]",
                f"entitlements_xml_file = {_toml_quote(str(ent_path))}",
                "",
            ]
        )
    return "\n".join(lines)


def _sign_app(
    app_dir: Path,
    p12_file: Path,
    pass_file: Path,
    entitlements_file: Path,
    profile_bytes: bytes,
    extension_profiles: dict[str, bytes] | None = None,
    expected_team: str = "",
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

    extensions = _discover_app_extensions(app_dir)
    if not extensions:
        # Backwards-compatible single-profile signing when no PlugIns/*.appex bundles are present.
        subprocess.run(
            [*_base_cmd(), "--entitlements-xml-file", str(entitlements_file), str(app_dir)],
            check=True,
        )
        return

    ext_profiles = extension_profiles or {}
    work_dir = entitlements_file.parent
    temp_files: list[Path] = []
    ext_entitlement_paths: dict[str, Path] = {}
    try:
        for appex_path, ext_bundle_id in extensions:
            ext_profile_bytes = (
                ext_profiles.get(ext_bundle_id)
                or ext_profiles.get(appex_path.name)
                or ext_profiles.get(appex_path.stem)
                or profile_bytes
            )
            ext_profile = _extract_profile_plist(ext_profile_bytes)
            ext_ent_xml = _build_entitlements(ext_profile, ext_bundle_id, expected_team)
            (appex_path / "embedded.mobileprovision").write_bytes(ext_profile_bytes)

            ext_ent_file = work_dir / f"entitlements-{appex_path.stem}.plist"
            fd = os.open(ext_ent_file, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "wb") as fh:
                fh.write(ext_ent_xml)
            temp_files.append(ext_ent_file)
            rel_path = appex_path.relative_to(app_dir).as_posix()
            ext_entitlement_paths[rel_path] = ext_ent_file

        toml_file = work_dir / "rcodesign-multi-ext.toml"
        toml_body = _build_rcodesign_toml(entitlements_file, ext_entitlement_paths)
        fd = os.open(toml_file, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "wb") as fh:
            fh.write(toml_body.encode("utf-8"))
        temp_files.append(toml_file)

        subprocess.run(
            [*_base_cmd(), "--config-file", str(toml_file), str(app_dir)],
            check=True,
        )
    finally:
        for fp in temp_files:
            _wipe_and_unlink(fp)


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


def _read_executable_name(app_dir: Path) -> str:
    info_plist = app_dir / "Info.plist"
    if info_plist.is_file():
        with suppress(Exception):
            doc = plistlib.loads(info_plist.read_bytes())
            if isinstance(doc, dict):
                exe = str(doc.get("CFBundleExecutable") or "").strip()
                if exe:
                    return exe
    return app_dir.stem


async def _async_terminate_installed_bundle(rsd: Any, bundle_id: str, executable_name: str) -> list[int]:
    """Terminate any running process belonging specifically to ``bundle_id`` before IPA install.

    Matches by installed container path (via installation_proxy) first so a sibling release install
    with the same executable name on the same iPhone is never killed, then falls back to bundle ID
    / app bundle path matching if installation_proxy returns no container path.
    """
    from pymobiledevice3.services import installation_proxy
    from pymobiledevice3.services.dvt.instruments import device_info as dvt_di, dvt_provider, process_control

    installed_path = ""
    with suppress(Exception):
        async with installation_proxy.InstallationProxyService(lockdown=rsd) as installer:
            looked = await asyncio.wait_for(
                installer.get_apps(
                    options={
                        "BundleIDs": [bundle_id],
                        "ApplicationType": "User",
                        "ReturnAttributes": ["CFBundleIdentifier", "Path", "CFBundleExecutable"],
                    }
                ),
                timeout=15.0,
            )
            if isinstance(looked, dict) and isinstance(looked.get(bundle_id), dict):
                installed_path = str(looked[bundle_id].get("Path") or "").rstrip("/")

    bundle_l = bundle_id.lower()
    exe_l = executable_name.lower()
    path_l = installed_path.lower()
    killed: list[int] = []

    async with dvt_provider.DvtProvider(rsd) as dvt:
        procs: list[Any] = []
        with suppress(Exception):
            async with dvt_di.DeviceInfo(dvt) as di:
                procs = list(await asyncio.wait_for(di.proclist(), timeout=15.0) or [])

        target_pids: list[int] = []
        for proc in procs:
            if not isinstance(proc, dict):
                continue
            pid = proc.get("pid")
            if not pid:
                continue
            name = str(proc.get("name") or "")
            real_app = str(proc.get("realAppName") or "")
            proc_bundle = str(proc.get("bundleIdentifier") or proc.get("CFBundleIdentifier") or "")
            haystack = f"{name}\n{real_app}\n{proc_bundle}".lower()

            matched = False
            if proc_bundle.lower() == bundle_l or bundle_l in haystack:
                matched = True
            elif path_l and (path_l in real_app.lower() or path_l in name.lower()):
                matched = True
            elif not path_l and exe_l and (name.lower() == exe_l or real_app.lower().endswith(f"/{exe_l}.app/{exe_l}")):
                matched = True

            if matched:
                target_pids.append(int(pid))

        if target_pids:
            async with process_control.ProcessControl(dvt) as pc:
                for pid in target_pids:
                    with suppress(Exception):
                        await asyncio.wait_for(pc.kill(pid), timeout=10.0)
                        killed.append(pid)

    return killed


def main() -> int:
    os.umask(0o077)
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
    extension_profiles = _load_extension_profiles()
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
        _sign_app(
            kira_app,
            p12_file,
            pass_file,
            ent_file,
            profile_bytes,
            extension_profiles=extension_profiles,
            expected_team=expected_team,
        )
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

    executable_name = _read_executable_name(kira_app)
    print(f"Connecting to physical iPhone over Tailscale (native backend, wan_tuning=True)...", flush=True)
    # Leave target_bundle_id=None so driver.start() never launches the old installed app before we
    # replace it; launching an existing app right before installation_proxy blocks IPA replacement.
    driver = RemotePhysicalIosDriver(
        remote_host=validated_ip,
        pairing_bundle=pairing_bundle,
        backend_mode="native",
        transport_label="tailscale",
        target_bundle_id=None,
        app_ids={bundle_id},
        app_installs={bundle_id: str(ipa_path)},
        wan_tuning=True,
    )
    try:
        driver.start()
        print("Connected to physical iPhone. Checking for running instance before install...", flush=True)
        try:
            killed = driver._loop_thread.run(
                _async_terminate_installed_bundle(driver._rsd, bundle_id, executable_name),
                timeout=30.0,
            )
            if killed:
                print(
                    f"Terminated running {bundle_id} PIDs {killed} before install; waiting for iOS to release lock...",
                    flush=True,
                )
                time.sleep(1.5)
            else:
                print(f"No running {bundle_id} process detected before install.", flush=True)
        except Exception as exc:
            print(f"Pre-install process termination check skipped ({exc}); proceeding to install.", flush=True)

        print("Installing signed IPA...", flush=True)
        # Over Tailscale WAN/DERP, uploading a ~28 MiB IPA plus iOS installation_proxy unpack can exceed 420s.
        _orig_run = driver._loop_thread.run
        driver._loop_thread.run = lambda coro, timeout=60.0: _orig_run(coro, timeout=max(float(timeout), 900.0))
        try:
            install_res: dict[str, Any] | None = None
            last_exc: Exception | None = None
            for attempt in range(1, 3):
                try:
                    install_res = driver.execute("app.install", {"id": bundle_id})
                    break
                except Exception as exc:
                    last_exc = exc
                    if attempt == 2:
                        raise
                    print(
                        f"Install attempt {attempt} failed ({exc}); terminating any lingering {bundle_id} process and retrying...",
                        flush=True,
                    )
                    with suppress(Exception):
                        retry_killed = _orig_run(
                            _async_terminate_installed_bundle(driver._rsd, bundle_id, executable_name),
                            timeout=30.0,
                        )
                        if retry_killed:
                            print(f"Terminated lingering {bundle_id} PIDs {retry_killed}.", flush=True)
                    time.sleep(2.5)
            assert install_res is not None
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
