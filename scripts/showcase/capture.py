#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Takes the captures of the README into docs/images/app/, in light and dark.

Needs an emulator that may lose its Tactus data, with the build about to ship installed:
it is cleared before each scheme. The screen is set to 390x844 at 3x and restored at the end.
Usage: python3 scripts/showcase/capture.py [--serial emulator-5554]"""
import argparse
import subprocess
import time
from pathlib import Path

OUT = Path(__file__).resolve().parents[2] / "docs" / "images" / "app"
APP = "dev.tactus.keyboard"
SERIAL = "emulator-5554"

# Centres of the keys of the English layout at this screen size.
ROWS = (("qwertyuiop", 58, 2037), ("asdfghjkl", 117, 2175), ("zxcvbnm", 234, 2312))
KEYS = {c: (x + 117 * i, y) for row, x, y in ROWS for i, c in enumerate(row)} | {" ": (585, 2451)}
SYMBOLS = (87, 2451)
CLIPBOARD = (303, 1890)
FIELD = (585, 560)


def adb(*args):
    return subprocess.run(["adb", "-s", SERIAL, *args], check=True, capture_output=True).stdout


def shell(command, rest=1.0):
    adb("shell", command)
    time.sleep(rest)


def tap(point, rest=1.0):
    shell(f"input tap {point[0]} {point[1]}", rest)


def write(text):
    for c in text:
        tap(KEYS[c.lower()], 0.4)
    time.sleep(2)


def shot(name, scheme):
    (OUT / f"{name}-{scheme}.png").write_bytes(adb("exec-out", "screencap", "-p"))
    print(f"{name}-{scheme}", flush=True)


def drag(y0, y1):
    """Scrolls by a fixed distance: the finger rests before lifting, so there is no fling."""
    shell(f"input motionevent DOWN 585 {y0}", 0.3)
    for i in range(1, 6):
        shell(f"input motionevent MOVE 585 {y0 + (y1 - y0) * i // 5}", 0.2)
    shell(f"input motionevent MOVE 585 {y1}", 0.8)
    shell(f"input motionevent UP 585 {y1}", 2)


def clear_field():
    shell("input keycombination 113 29")
    shell("input keyevent 67", 2)


def open_app(rest=8):
    shell(f"am start --activity-clear-task -n {APP}/.MainActivity", rest)


def demo_bar():
    demo = "am broadcast -a com.android.systemui.demo -e command"
    shell("settings put global sysui_demo_allowed 1")
    for command in ("enter", "clock -e hhmm 1200", "notifications -e visible false",
                    "battery -e level 100 -e plugged false", "network -e wifi show -e level 4 -e mobile hide"):
        shell(f"{demo} {command}", 0.3)


def capture(scheme):
    shell(f"cmd uimode night {'yes' if scheme == 'dark' else 'no'}", 4)
    shell(f"pm clear {APP}", 3)
    shell(f"ime enable {APP}/.TactusIme")
    shell(f"ime set {APP}/.TactusIme", 3)
    demo_bar()

    open_app()
    shot("app", scheme)
    drag(2000, 851)
    drag(2000, 611)
    shot("settings", scheme)

    open_app()
    tap(FIELD, 6)
    write("see you tomorow")
    shot("autocorrect", scheme)

    clear_field()
    write("adi")
    x, y = KEYS["o"]
    shell(f"input motionevent DOWN {x} {y}", 2)
    shot("long-press", scheme)
    shell(f"input motionevent UP {x} {y}", 2)

    clear_field()
    tap(SYMBOLS, 2)
    shot("symbols", scheme)
    tap(SYMBOLS, 2)

    # The keyboard keeps what is copied while it is open.
    for text in ("Milk, bread and coffee", "github.com/LubrieDev/Tactus", "The train leaves at 6:40"):
        shell(f"input text '{text.replace(' ', '%s')}'", 2)
        shell("input keycombination 113 29")
        shell("input keycombination 113 31", 2)
        clear_field()
    tap(CLIPBOARD, 3)
    shot("clipboard", scheme)


def main():
    global SERIAL
    options = argparse.ArgumentParser(description=__doc__)
    options.add_argument("--serial", default=SERIAL)
    SERIAL = options.parse_args().serial
    if not SERIAL.startswith("emulator-"):
        raise SystemExit("Only on an emulator: it clears the data of Tactus")
    OUT.mkdir(parents=True, exist_ok=True)
    shell("wm size 1170x2532 && wm density 480 && settings put secure show_ime_with_hard_keyboard 1", 3)
    try:
        for scheme in ("light", "dark"):
            capture(scheme)
    finally:
        shell("am broadcast -a com.android.systemui.demo -e command exit; wm size reset; wm density reset; "
              "cmd uimode night no")


if __name__ == "__main__":
    main()
