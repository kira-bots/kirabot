"""Identify a tappable Kira icon in AXe's SpringBoard accessibility tree."""
import subprocess
import time


def describe(node):
    return f"{node.get('type')} {node.get('AXLabel')!r} (pid={node.get('pid')}, frame={node.get('frame')})"


def overlaps(a, b):
    return (a["x"] < b["x"] + b["width"] and b["x"] < a["x"] + a["width"]
            and a["y"] < b["y"] + b["height"] and b["y"] < a["y"] + a["height"])


def is_icon(node, name, pid):
    return (node.get("type") == "Button" and node.get("AXLabel") == name
            and node.get("pid") == pid and node.get("enabled") is True)


def grid_icon(roots, name, pid):
    candidates = []
    rejected = []
    banners = []
    for root in roots:
        pending = [(root, False)]
        while pending:
            node, in_grid = pending.pop()
            owned = node.get("pid") == pid
            in_grid = owned and (in_grid or node.get("AXUniqueId") == "Home screen icons")
            pending.extend((child, in_grid) for child in node.get("children", []))
            label = node.get("AXLabel") or ""
            frame = node.get("frame") or {}
            if frame.get("width", 0) <= 0 or frame.get("height", 0) <= 0:
                continue
            if not in_grid and ("banner" in str(node.get("AXUniqueId") or "").lower()
                                or ", now," in label.casefold()):
                banners.append(node)
            if label.partition(",")[0].strip().casefold() != name.casefold():
                continue
            if in_grid and is_icon(node, name, pid):
                screen = root["frame"]
                x = round(frame["x"] + frame["width"] / 2)
                y = round(frame["y"] + frame["height"] / 2)
                if 0 < x < screen["width"] and 0 < y < screen["height"]:
                    candidates.append((node, x, y))
                    continue
            rejected.append(describe(node))
    if len(candidates) > 1:
        raise RuntimeError("Ambiguous SpringBoard icon targets: " + ", ".join(describe(c[0]) for c in candidates))
    if candidates:
        icon, _, _ = candidates[0]
        for banner in banners:
            if overlaps(icon["frame"], banner["frame"]):
                return None, [describe(banner)]
        return candidates[0], []
    return None, rejected


def unobstructed_icon(roots, name, pid, refresh, hit_test, capture, timeout=15):
    """Only observe while obstructed. The caller sends one tap after this function returns."""
    deadline = time.monotonic() + timeout
    last_seen = "no matching icon"
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise RuntimeError(f"SpringBoard icon {name!r} was not exposed within {timeout}s: {last_seen}")
        candidate, rejected = grid_icon(roots, name, pid)
        if candidate is None:
            if not rejected:
                return None
            last_seen = ", ".join(rejected)
        else:
            icon, x, y = candidate
            # Capture before the final point read so a banner arriving during the screenshot is checked.
            capture(remaining)
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise RuntimeError(f"Timed out before checking the hit target for {describe(icon)}")
            try:
                hit = hit_test(x, y, remaining)
            except (TimeoutError, subprocess.TimeoutExpired) as exc:
                raise RuntimeError(f"Point read timed out before tapping {describe(icon)}") from exc
            hits = hit if isinstance(hit, list) else [hit]
            if (len(hits) == 1 and is_icon(hits[0], name, pid) and hits[0].get("frame") == icon["frame"]
                    and hits[0].get("AXUniqueId") == icon.get("AXUniqueId")):
                return candidate
            last_seen = ", ".join(describe(n) for n in hits) or "empty point read"
        remaining = deadline - time.monotonic()
        if remaining > 0.25:
            time.sleep(0.25)
            try:
                roots = refresh(deadline - time.monotonic())
            except (TimeoutError, subprocess.TimeoutExpired) as exc:
                raise RuntimeError(f"SpringBoard refresh timed out while waiting on {last_seen}") from exc
        else:
            raise RuntimeError(f"SpringBoard icon {name!r} stayed obstructed: {last_seen}")
