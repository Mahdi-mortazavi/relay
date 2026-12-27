#!/usr/bin/env python3
"""A person's finger and eyes on the emulator, for screens no test runner can reach:
Android's Settings and the notification shade.

  phone-ui.py <evidence-dir> tap <regex> [seconds] [--scroll]   touch what says that
  phone-ui.py <evidence-dir> see <regex> [seconds] [--scroll]   print what says that
  phone-ui.py <evidence-dir> pull <regex> [seconds]             drag it down, which opens a notification

The regex has to match all of an element's text or description, in any case. Fails, with
a screenshot and what was on the screen, when nothing does within the seconds (20).
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, timeout=60).stdout


def screen():
    said = adb("shell", "uiautomator dump /sdcard/ui.xml; cat /sdcard/ui.xml; rm -f /sdcard/ui.xml").decode("utf-8", "replace")
    start = said.find("<?xml")
    try:
        return list(ET.fromstring(said[start:].strip()).iter("node")) if start >= 0 else []
    except ET.ParseError:
        return []
    finally:
        if start < 0:
            print("no picture of the screen: " + said.strip()[:200], file=sys.stderr)


def main():
    out, action, pattern, *rest = sys.argv[1:]
    scroll = "--scroll" in rest
    patience = next((int(r) for r in rest if r.isdigit()), 20)
    want = re.compile(pattern, re.IGNORECASE | re.DOTALL)
    size = re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size").decode())
    width, height = int(size[1]), int(size[2])
    deadline = time.time() + patience
    nodes, looks = [], 0
    while True:
        nodes = screen()
        for node in nodes:
            text = next((t for t in (node.get("text"), node.get("content-desc")) if t and want.fullmatch(t.strip())), None)
            if text is None:
                continue
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
            if x2 <= x1 or y2 <= y1:
                continue
            x, y = (x1 + x2) // 2, (y1 + y2) // 2
            if action == "tap" and scroll and y >= height * 95 // 100:
                continue  # Its edge shows under the gesture bar, which would take the tap.
            if action == "tap":
                adb("shell", "input", "tap", str(x), str(y))
            elif action == "pull":
                adb("shell", "input", "swipe", str(x), str(y), str(x), str(y + height // 4), "400")
            print(text.strip())
            return 0
        if time.time() > deadline:
            break
        if scroll:
            # Down for a while, then back up: it may have been above.
            up = looks % 24 >= 16
            a, b = (height * 3 // 10, height * 7 // 10)
            adb("shell", "input", "swipe", str(width // 2), str(a if up else b), str(width // 2), str(b if up else a), "700")
            time.sleep(1)  # A tap on a list that still moves only stops it.
        looks += 1
        time.sleep(0.5)
    name = re.sub(r"\W+", "-", pattern)[:40].strip("-")
    with open(f"{out}/not-seen-{name}.png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p"))
    print(f"nothing on the screen says {pattern!r}. It says:", file=sys.stderr)
    for node in nodes:
        for t in (node.get("text"), node.get("content-desc")):
            if t:
                print("  " + t.replace("\n", " / ")[:200], file=sys.stderr)
    return 1


sys.exit(main())
