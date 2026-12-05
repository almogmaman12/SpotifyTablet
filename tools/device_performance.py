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

def compare(args):
    try:
        from PIL import Image, ImageChops
    except ImportError:
        raise SystemExit("Install Pillow locally: python -m pip install Pillow")
    with Image.open(args.before) as x, Image.open(args.after) as y:
        a, b = x.convert("RGB"), y.convert("RGB")
        if a.size != b.size:
            raise SystemExit(f"Different image dimensions: {a.size} vs {b.size}")
        diff = ImageChops.difference(a, b)
        count = sum(pixel != (0, 0, 0) for pixel in diff.getdata())
        total = a.width * a.height
        print(json.dumps({"different_pixels": count, "total_pixels": total,
                          "percent": count * 100 / total}, indent=2))
        if args.diff:
            diff.save(args.diff)
        raise SystemExit(1 if count else 0)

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
    args = p.parse_args()
    if args.command == "collect" and (args.seconds < 0 or args.interval <= 0):
        p.error("seconds must be nonnegative and interval positive")
    args.fn(args)

if __name__ == "__main__":
    main()
