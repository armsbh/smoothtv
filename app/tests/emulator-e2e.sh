#!/usr/bin/env bash
# Runs inside reactivecircus/android-emulator-runner against a real Android API 28 emulator.
set -uo pipefail
mkdir -p e2e-out

echo "=== emulator properties ==="
adb shell getprop ro.product.manufacturer
adb shell getprop ro.product.model
adb shell getprop ro.build.version.sdk
adb shell getprop ro.adb.secure
adb shell wm dismiss-keyguard || true
adb shell settings put system accelerometer_rotation 0 || true
adb shell settings put system user_rotation 1 || true

echo "=== installing APKs ==="
adb install -r release-apks/smoothtv.apk
adb install -r release-apks/dumbtv-home.apk
adb shell pm path tv.smoothtv.app
adb shell pm path tv.dumbtv.home

echo "=== checking TCP ADB listener (port 5555) ==="
adb shell grep ':15B3 ' /proc/net/tcp /proc/net/tcp6 || true
if ! adb shell grep -q ':15B3 ' /proc/net/tcp /proc/net/tcp6 2>/dev/null; then
  adb tcpip 5555 || true
  sleep 3
  adb wait-for-device
  adb shell grep ':15B3 ' /proc/net/tcp /proc/net/tcp6 || true
fi

echo "=== launching SmoothTV MainActivity ==="
adb logcat -c
adb shell am start -W -n tv.smoothtv.app/.ui.MainActivity
sleep 4
adb shell dumpsys activity activities | grep -E 'mResumedActivity|ResumedActivity' | head -5 || true
adb exec-out screencap -p > e2e-out/smoothtv-main.png

echo "=== triggering Connect & Scan TV via D-pad OK ==="
adb shell input keyevent KEYCODE_DPAD_CENTER
sleep 6
adb shell uiautomator dump /sdcard/ui1.xml >/dev/null 2>&1 || true
adb shell cat /sdcard/ui1.xml > e2e-out/ui-after-connect.xml 2>/dev/null || true
adb exec-out screencap -p > e2e-out/smoothtv-connected.png

if grep -q 'com\.android\.systemui' e2e-out/ui-after-connect.xml 2>/dev/null &&
   grep -qi 'debugging' e2e-out/ui-after-connect.xml 2>/dev/null; then
  echo "System ADB authorization dialog detected; approving"
  coords=$(python3 -c '
import re, pathlib
t = pathlib.Path("e2e-out/ui-after-connect.xml").read_text(errors="replace")
m = re.search(r"resource-id=\"android:id/button1\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", t)
if m:
    print(f"{(int(m.group(1))+int(m.group(3)))//2} {(int(m.group(2))+int(m.group(4)))//2}")
')
  if [ -n "$coords" ]; then
    adb shell input tap $coords || true
  else
    adb shell input keyevent KEYCODE_DPAD_RIGHT || true
    adb shell input keyevent KEYCODE_DPAD_CENTER || true
  fi
  sleep 5
  adb shell uiautomator dump /sdcard/ui2.xml >/dev/null 2>&1 || true
  adb shell cat /sdcard/ui2.xml > e2e-out/ui-after-approve.xml 2>/dev/null || true
  adb exec-out screencap -p > e2e-out/smoothtv-after-approve.png
fi

echo "=== rendered UI text summary ==="
python3 - <<'PY'
import re, pathlib
for name in ("ui-after-connect.xml", "ui-after-approve.xml"):
    p = pathlib.Path("e2e-out") / name
    if not p.exists():
        continue
    txt = p.read_text(errors="replace")
    items = [m for m in re.findall(r'text="([^"]+)"', txt) if m.strip()]
    print(f"--- {name} ({len(items)} text nodes) ---")
    for it in items[:40]:
        print(" ", it.replace("&#10;", " | "))
PY

echo "=== launching PackageBuilder (DPAD_DOWN x2 + OK) ==="
adb shell input keyevent KEYCODE_DPAD_DOWN
adb shell input keyevent KEYCODE_DPAD_DOWN
adb shell input keyevent KEYCODE_DPAD_CENTER
sleep 5
adb shell dumpsys activity activities | grep -E 'mResumedActivity|ResumedActivity' | head -5 || true
adb exec-out screencap -p > e2e-out/smoothtv-builder.png

echo "=== launching embedded dumbtv home ==="
adb shell am start -W -n tv.dumbtv.home/.Home
sleep 3
adb exec-out screencap -p > e2e-out/dumbtv-home.png

echo "=== checking logcat for crashes ==="
adb logcat -d > e2e-out/logcat.txt
if grep -E 'FATAL EXCEPTION|AndroidRuntime.*tv\.(smoothtv|dumbtv)|VerifyError|NoClassDefFoundError|NoSuchMethodError' e2e-out/logcat.txt; then
  echo "CRASH DETECTED in emulator logcat!"
  exit 1
fi
echo "No crashes detected."
ls -lh e2e-out/
