#!/usr/bin/env python3
"""Local, read-only ADB performance capture and deterministic screenshot comparison."""
import argparse
import json
import subprocess
import time
from pathlib import Path

PACKAGE = "com.almog.spotifytablet"

def adb(*args):
    return subprocess.run(["adb", *args], check=True, capture_output=True, timeout=60).stdout

def collect(args):
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    adb("get-state")
    start = time.monotonic()
    i = 0
    while True:
        sample = out / f"{i:05d}"
        sample.mkdir(exist_ok=True)
        errors = {}
        commands = {
            "memory.txt": ("shell", "dumpsys", "meminfo", PACKAGE),
            "frames.txt": ("shell", "dumpsys", "gfxinfo", PACKAGE, "framestats"),
            "thermal.txt": ("shell", "dumpsys", "thermalservice"),
            "battery.txt": ("shell", "dumpsys", "battery"),
            "pid.txt": ("shell", "pidof", PACKAGE),
        }
        for filename, cmd in commands.items():
            try:
                (sample / filename).write_bytes(adb(*cmd))
            except (subprocess.SubprocessError, OSError) as exc:
                errors[filename] = str(exc)
        if args.screenshot:
            try:
                (sample / "screen.png").write_bytes(adb("exec-out", "screencap", "-p"))
            except (subprocess.SubprocessError, OSError) as exc:
                errors["screen.png"] = str(exc)
        (sample / "meta.json").write_text(json.dumps({
            "epoch": time.time(), "elapsed_seconds": time.monotonic() - start,
            "errors": errors,
        }, indent=2))
        print(sample, "errors:", len(errors), flush=True)
        elapsed = time.monotonic() - start
        if elapsed >= args.seconds:
            break
        time.sleep(min(args.interval, args.seconds - elapsed))
        i += 1

def compare_pair(before, after, diff=None):
    try:
        from PIL import Image, ImageChops
    except ImportError:
        raise SystemExit("Install Pillow locally: python -m pip install Pillow")
    with Image.open(before) as x, Image.open(after) as y:
        a, b = x.convert("RGB"), y.convert("RGB")
        if a.size != b.size:
            return {"error": f"Different image dimensions: {a.size} vs {b.size}"}
        delta = ImageChops.difference(a, b)
        total = a.width * a.height
        # A changed pixel counts once, even when multiple channels differ by one.
        red, green, blue = delta.split()
        peak = ImageChops.lighter(red, ImageChops.lighter(green, blue))
        count = total - peak.histogram()[0]
        if diff:
            delta.save(diff)
        return {"different_pixels": count, "total_pixels": total,
                "percent": count * 100 / total}

def compare(args):
    result = compare_pair(args.before, args.after, args.diff)
    print(json.dumps(result, indent=2))
    raise SystemExit(1 if result.get("error") or result["different_pixels"] else 0)

def compare_suite(args):
    before, after = Path(args.before), Path(args.after)
    expected = {p.relative_to(before) for p in before.rglob("*.png")}
    actual = {p.relative_to(after) for p in after.rglob("*.png")}
    failures = 0
    results = []
    if not expected or not actual:
        raise SystemExit("Both directories must contain PNG screenshots")
    for name in sorted(expected | actual):
        if name not in expected or name not in actual:
            result = {"error": "Missing baseline" if name not in expected else "Missing candidate"}
        else:
            diff = Path(args.diff_dir) / name if args.diff_dir else None
            if diff:
                diff.parent.mkdir(parents=True, exist_ok=True)
            try:
                result = compare_pair(before / name, after / name, diff)
            except (OSError, ValueError) as exc:
                result = {"error": str(exc)}
        if result.get("error") or result.get("different_pixels", 0):
            failures += 1
        results.append({"name": name.as_posix(), **result})
    report = {"screenshots": len(results), "failures": failures, "results": results}
    output = json.dumps(report, indent=2)
    if args.report:
        Path(args.report).write_text(output + "\n", encoding="utf-8")
    print(output)
    raise SystemExit(1 if failures else 0)

def main():
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest="command", required=True)
    c = sub.add_parser("collect")
    c.add_argument("--out", required=True)
    c.add_argument("--seconds", type=int, default=0)
    c.add_argument("--interval", type=int, default=300)
    c.add_argument("--screenshot", action="store_true", help="Opt in to local screenshots.")
    c.set_defaults(fn=collect)
    d = sub.add_parser("compare")
    d.add_argument("before")
    d.add_argument("after")
    d.add_argument("--diff")
    d.set_defaults(fn=compare)
    suite = sub.add_parser("compare-suite", help="Compare complete matching screenshot directories")
    suite.add_argument("before")
    suite.add_argument("after")
    suite.add_argument("--diff-dir")
    suite.add_argument("--report")
    suite.set_defaults(fn=compare_suite)
    args = p.parse_args()
    if args.command == "collect" and (args.seconds < 0 or args.interval <= 0):
        p.error("seconds must be nonnegative and interval positive")
    args.fn(args)

if __name__ == "__main__":
    main()
