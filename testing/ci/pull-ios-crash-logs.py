#!/usr/bin/env python3
"""Pull recent Kira crash reports (.ips) from a physical iPhone over Tailscale via pymobiledevice3."""

from __future__ import annotations

import inspect
import ipaddress
import json
import os
import sys
from pathlib import Path
from typing import Any


def _validate_ip(raw: str) -> str:
    cleaned = raw.strip().strip("[]")
    if not cleaned or any(c in cleaned for c in ("\n", "\r", "\x00")):
        raise SystemExit("ERROR: IOS_DEVICE_IP is invalid.")
    addr = ipaddress.ip_address(cleaned)
    print(f"::add-mask::{addr}", flush=True)
    return str(addr)


async def _maybe_await(val: Any) -> Any:
    if inspect.isawaitable(val):
        return await val
    return val


def _summarize_ips(path: Path) -> str:
    text = path.read_text(encoding="utf-8", errors="replace")
    lines = text.splitlines()
    # Apple .ips files have a 1-line JSON header followed by a JSON body.
    body_text = "\n".join(lines[1:]) if len(lines) > 1 and lines[0].lstrip().startswith("{") else text
    try:
        data = json.loads(body_text)
    except Exception:
        return f"=== {path.name} (raw head) ===\n" + "\n".join(lines[:80])

    out = [f"=== {path.name} ==="]
    for key in ("procName", "captureTime", "osVersion", "exception", "termination", "asi", "asiBacktraces"):
        if key in data:
            out.append(f"{key}: {json.dumps(data[key], ensure_ascii=False)}")
    if "lastExceptionBacktrace" in data:
        out.append("lastExceptionBacktrace:")
        for frame in data["lastExceptionBacktrace"][:30]:
            out.append("  " + json.dumps(frame, ensure_ascii=False))
    faulting = data.get("faultingThread")
    threads = data.get("threads") or []
    images = data.get("usedImages") or []
    if isinstance(faulting, int) and 0 <= faulting < len(threads):
        t = threads[faulting]
        out.append(f"faultingThread={faulting} name={t.get('name')} queue={t.get('queue')}")
        for idx, f in enumerate((t.get("frames") or [])[:35]):
            img_idx = f.get("imageIndex")
            img_name = images[img_idx].get("name") if isinstance(img_idx, int) and 0 <= img_idx < len(images) else "?"
            sym = f.get("symbol") or f"+{f.get('imageOffset')}"
            src = f" ({f.get('sourceFile')}:{f.get('sourceLine')})" if f.get("sourceFile") else ""
            out.append(f"  #{idx:02d} {img_name}: {sym}{src}")
    return "\n".join(out)


def main() -> int:
    os.umask(0o077)
    validated_ip = _validate_ip(os.environ.get("IOS_DEVICE_IP", ""))
    bundle_id = os.environ.get("IOS_BUNDLE_ID", "dev.kira.app.debug").strip() or "dev.kira.app.debug"
    pairing_bundle = os.environ.get("UITA_IOS_PAIRING_BUNDLE", "").strip()
    if not pairing_bundle:
        raise SystemExit("ERROR: UITA_IOS_PAIRING_BUNDLE is required.")
    out_dir = Path(os.environ.get("CRASH_OUT_DIR", str(Path(os.environ.get("RUNNER_TEMP", "/tmp")) / "iphone-crashes"))).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    harness_dir = Path(os.environ.get("UI_HARNESS_DIR", ".ui-harness")).resolve()
    sys.path.insert(0, str(harness_dir))
    from ios_physical_driver import RemotePhysicalIosDriver  # type: ignore[import-not-found]
    from pymobiledevice3.services.crash_reports import CrashReportsManager  # type: ignore[import-not-found]

    # Leave target_bundle_id=None so pulling crash logs never launches the app on the physical iPhone.
    driver = RemotePhysicalIosDriver(
        remote_host=validated_ip,
        pairing_bundle=pairing_bundle,
        backend_mode="native",
        transport_label="tailscale",
        target_bundle_id=None,
        app_ids={bundle_id},
        wan_tuning=True,
    )
    try:
        driver.start()
        rsd = driver._rsd
        if rsd is None:
            raise SystemExit("ERROR: RSD tunnel did not establish.")

        async def _pull() -> list[Path]:
            pulled: list[Path] = []
            mgr = CrashReportsManager(rsd)
            if hasattr(mgr, "__aenter__"):
                async with mgr as cm:
                    entries = await _maybe_await(cm.ls("/"))
                    matches = sorted(
                        [e for e in (entries or []) if "kira" in str(e).lower() and str(e).endswith(".ips")],
                    )[-3:][::-1]
                    print(f"Found {len(matches)} recent Kira crash report(s): {matches}", flush=True)
                    for name in matches:
                        await _maybe_await(cm.pull(str(out_dir), entry=str(name), erase=False))
                        candidate = out_dir / Path(str(name)).name
                        if candidate.is_file():
                            pulled.append(candidate)
            else:
                with mgr as cm:
                    entries = await _maybe_await(cm.ls("/"))
                    matches = sorted(
                        [e for e in (entries or []) if "kira" in str(e).lower() and str(e).endswith(".ips")],
                    )[-3:][::-1]
                    print(f"Found {len(matches)} recent Kira crash report(s): {matches}", flush=True)
                    for name in matches:
                        await _maybe_await(cm.pull(str(out_dir), entry=str(name), erase=False))
                        candidate = out_dir / Path(str(name)).name
                        if candidate.is_file():
                            pulled.append(candidate)
            return pulled

        files = driver._loop_thread.run(_pull(), timeout=180.0)
        for p in files:
            print(_summarize_ips(p), flush=True)
    finally:
        driver.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
