#!/usr/bin/env python3
"""Launch one local PSA AVD and align the macOS emulator window with landscape Android."""

import argparse
import ctypes as ct
import os
from pathlib import Path
import re
import subprocess
import sys
import time


class WindowRect(ct.Structure):
    _fields_ = [(key, ct.c_double) for key in ("x", "y", "width", "height")]


def main_window(pid):
    cf = ct.CDLL("/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation")
    cg = ct.CDLL("/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics")
    ptr = ct.c_void_p

    def bind(lib, name, result, *args):
        fn = getattr(lib, name)
        fn.restype, fn.argtypes = result, args
        return fn

    get_windows = bind(cg, "CGWindowListCopyWindowInfo", ptr, ct.c_uint32, ct.c_uint32)
    count = bind(cf, "CFArrayGetCount", ct.c_long, ptr)
    index = bind(cf, "CFArrayGetValueAtIndex", ptr, ptr, ct.c_long)
    lookup = bind(cf, "CFDictionaryGetValue", ptr, ptr, ptr)
    make_key = bind(cf, "CFStringCreateWithCString", ptr, ptr, ct.c_char_p, ct.c_uint32)
    number = bind(cf, "CFNumberGetValue", ct.c_bool, ptr, ct.c_int, ptr)
    bounds = bind(cg, "CGRectMakeWithDictionaryRepresentation", ct.c_bool, ptr, ptr)
    release = bind(cf, "CFRelease", None, ptr)

    # 只读取屏幕上的窗口，不包含桌面元素。
    windows = get_windows(17, 0)
    if not windows:
        return None
    keys = {name: make_key(None, f"kCGWindow{name}".encode(), 0x08000100)
            for name in ("OwnerPID", "Number", "Layer", "Bounds")}

    def n(window, field):
        value = lookup(window, keys[field])
        item = ct.c_int64()
        return item.value if value and number(value, 4, ct.byref(item)) else None

    try:
        candidates = []
        for i in range(count(windows)):
            window = index(windows, i)
            if n(window, "OwnerPID") != pid or n(window, "Layer") != 0:
                continue
            r = WindowRect()
            value = lookup(window, keys["Bounds"])
            # 工具条和提示框不代表模拟器的主屏方向。
            if value and bounds(value, ct.byref(r)) and min(r.width, r.height) >= 180:
                if max(r.width, r.height) > 1.35 * min(r.width, r.height):
                    candidates.append((n(window, "Number"), round(r.width), round(r.height)))
        return max(candidates, key=lambda w: w[1] * w[2], default=None)
    finally:
        for key in keys.values():
            release(key)
        release(windows)


def port_pids(port):
    p = subprocess.run(["/usr/sbin/lsof", "-t", "-nP", f"-iTCP:{port}", "-sTCP:LISTEN"],
                       text=True, capture_output=True, timeout=8)
    if p.returncode not in (0, 1) or p.stderr.strip():
        raise RuntimeError("Could not check local emulator port ownership")
    return {int(pid) for pid in p.stdout.split()}


def wait_until(check, timeout, problem):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if value := check():
            return value
        time.sleep(0.7)
    raise RuntimeError(problem)


def has_toolbox_content(window_dump):
    activity = " u0 com.bandwa.openadb/com.bandwa.openadb.presentation.main.MainActivity}"
    for section in re.split(r"(?m)(?=^  Window #)", window_dump or ""):
        lines = section.splitlines()
        if lines and activity in lines[0] and re.search(
            r"(?m)^\s*content=\[128,80\]\[1920,720\](?=\s|$)", section
        ):
            return True
    return False


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("avd_name")
    p.add_argument("port", type=int, help="even local Emulator console port, e.g. 5580")
    p.add_argument("--open-toolbox", action="store_true", help="open the installed Toolbox after boot; no UI clicks")
    args = p.parse_args()
    name, port = args.avd_name, args.port
    if sys.platform != "darwin" or not re.fullmatch(r"[A-Za-z0-9._-]+", name):
        p.error("a macOS local AVD name is required")
    if not 5554 <= port <= 5584 or port % 2:
        p.error("choose an even local emulator port from 5554 to 5584")
    if any(os.environ.get(k) for k in ("ADB_SERVER_SOCKET", "ANDROID_ADB_SERVER_ADDRESS", "ANDROID_ADB_SERVER_PORT")):
        p.error("this command requires the default local ADB server")

    sdk = Path(os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME") or Path.home() / "Library/Android/sdk")
    avd_home = Path(os.environ.get("ANDROID_AVD_HOME") or Path.home() / ".android/avd")
    cfg = (avd_home / f"{name}.avd/config.ini").read_text().splitlines()
    expected = {"hw.lcd.width=720", "hw.lcd.height=1920", "hw.lcd.density=213"}
    if not expected <= set(cfg):
        raise RuntimeError("this profile does not have the expected 720×1920 natural panel at 213 dpi")
    serial = f"emulator-{port}"
    adb = [str(sdk / "platform-tools/adb"), "-s", serial]

    def call(*cmd, timeout=8):
        try:
            p = subprocess.run(adb + list(cmd), stdin=subprocess.DEVNULL, text=True,
                               capture_output=True, timeout=timeout)
        except subprocess.TimeoutExpired:
            return None
        return p.stdout.strip() if p.returncode == 0 else None

    pids = port_pids(port)
    if not pids:
        if port_pids(port + 1):
            raise RuntimeError("the selected AVD ADB port is already in use")
        logs = Path(__file__).resolve().parents[2] / "build/car-chrome"
        logs.mkdir(parents=True, exist_ok=True)
        with (logs / f"{name}-{port}-launch.log").open("ab") as log:
            subprocess.Popen([
                str(sdk / "emulator/emulator"), "-avd", name, "-port", str(port),
                "-no-audio", "-no-boot-anim", "-gpu", "auto", "-writable-system", "-no-snapshot",
            ], stdin=subprocess.DEVNULL, stdout=log, stderr=subprocess.STDOUT, start_new_session=True,
               env={**os.environ, "ANDROID_AVD_HOME": str(avd_home), "ANDROID_SDK_ROOT": str(sdk)})
    expected_name = f"{name}\nOK"

    def console_pid():
        result = call("emu", "avd", "name")
        if result and result != expected_name:
            raise RuntimeError("target console belongs to a different AVD; nothing rotated")
        pids = port_pids(port)
        if result == expected_name and len(pids) == 1:
            return next(iter(pids))
        return None

    pid = wait_until(console_pid, 45, "could not validate the target emulator console")

    def boot():
        identity = call("shell", "-n", "getprop ro.kernel.qemu; getprop ro.build.version.sdk; "
                        "getprop ro.build.type; getprop sys.boot_completed", timeout=5)
        return identity == "1\n28\nuserdebug\n1"

    # 等待 Android 启动完成；宿主旋转可能异步开启系统自动旋转。
    wait_until(boot, 90, "target Android 9 userdebug guest did not become ready")
    window = wait_until(lambda: main_window(pid), 40, "target simulator main window was not visible")
    print(f"macOS emulator window before: {window[1]}×{window[2]}", flush=True)
    settings = "settings --user 0 get system accelerometer_rotation; settings --user 0 get system user_rotation"
    initial_settings = call("shell", "-n", settings)
    rotated = window[1] < window[2]
    if rotated and (console_pid() != pid or call("emu", "rotate") != "OK"):
        raise RuntimeError("the verified emulator rejected its native rotate command")
    rotate_at = time.monotonic()

    def horizontal():
        current = main_window(pid)
        return current if current and current[1] > current[2] else None

    landscape = wait_until(horizontal, 18, "target window did not become landscape")
    print(f"macOS emulator window after: {landscape[1]}×{landscape[2]}", flush=True)
    if console_pid() != pid:
        raise RuntimeError("target emulator changed")
    if not args.open_toolbox:
        return
    overlay = call("shell", "-n", "cmd overlay list --user 0")
    if not overlay or "[x] com.bandwa.avd.carchrome" not in overlay:
        raise RuntimeError("PSA geometry overlay not enabled; use enable.sh first")
    out = call("shell", "-n", "am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "
               "-n com.bandwa.openadb/.presentation.main.MainActivity")
    if not out or "Error" in out:
        raise RuntimeError("the installed Toolbox entry activity could not be opened")
    print(out, flush=True)

    if rotated:
        # 宿主窗口已转不代表 Android 旋转事件已送达；角度变化可能晚于应用启动。
        deadline = rotate_at + 22
        was_locked = bool(initial_settings and initial_settings.splitlines()[0] == "0")
        while time.monotonic() < deadline:
            live = call("shell", "-n", settings, timeout=5)
            if was_locked and live and live.splitlines()[0] == "1":
                print("Observed the host Rotate auto-rotation update; applying the guest lock after it settles.", flush=True)
                # 等观察到的设置变化生效到 WindowManager。
                time.sleep(2)
                break
            time.sleep(0.8)
    if console_pid() != pid:
        raise RuntimeError("target emulator changed before setting its guest rotation")
    if (call("shell", "-n", settings) or "").splitlines() != ["0", "3"]:
        # 只纠正一次；若仍漂移，应由稳定性校验报错。
        result = call("shell", "-n", "settings --user 0 put system user_rotation 3; "
                      "settings --user 0 put system accelerometer_rotation 0")
        if result is None:
            raise RuntimeError("could not lock the target guest rotation")

    stable_since = None

    def layout_ready():
        nonlocal stable_since
        current = main_window(pid)
        data = call("shell", "-n", "wm density; dumpsys window displays | "
                    "grep -E 'DisplayFrames|mContent='; dumpsys activity activities | grep mResumedActivity")
        app_window = call("shell", "-n", "dumpsys window windows")
        required = ("Physical density: 213", "DisplayFrames w=1920 h=720 r=3",
                    "mContent=[128,80][1920,720]", "com.bandwa.openadb/.presentation.main.MainActivity")
        if not (current and current[1] > current[2] and data
                and all(item in data for item in required) and has_toolbox_content(app_window)):
            stable_since = None
            return None
        now = time.monotonic()
        if stable_since is None:
            stable_since = now
        # 排除宿主旋转后短暂正确、随后漂移的画面。
        return data + "\nToolbox WindowManager content=[128,80][1920,720]" if now - stable_since >= 12 else None

    layout = wait_until(layout_ready, 48, "the AVD did not hold its calibrated landscape layout")
    print(layout, flush=True)


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, subprocess.SubprocessError) as e:
        raise SystemExit(str(e))
