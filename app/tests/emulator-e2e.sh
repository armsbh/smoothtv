#!/usr/bin/env bash
# Runs inside reactivecircus/android-emulator-runner against a real Android API 28 emulator.
# Verifies install, initial focus, real loopback adbd handshake + device probe, Package Builder,
# embedded dumbtv home launch, rendered UI text, screenshots, and zero crashes in logcat.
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

echo "=== ensuring TCP ADB listener on port 5555 ==="
echo "before: service.adb.tcp.port=$(adb shell getprop service.adb.tcp.port | tr -d '\r')"
adb shell cat /proc/net/tcp /proc/net/tcp6 || true
if ! adb shell grep -qi ':15B3 ' /proc/net/tcp /proc/net/tcp6 2>/dev/null; then
  adb tcpip 5555 || true
  sleep 4
  adb wait-for-device
fi
if ! adb shell grep -qi ':15B3 ' /proc/net/tcp /proc/net/tcp6 2>/dev/null; then
  echo "trying adb root + setprop ctl.restart adbd"
  adb root || true
  sleep 2
  adb wait-for-device
  adb shell setprop service.adb.tcp.port 5555 || true
  adb shell setprop persist.adb.tcp.port 5555 || true
  adb shell setprop ctl.restart adbd || true
  sleep 5
  adb wait-for-device
fi
echo "after: service.adb.tcp.port=$(adb shell getprop service.adb.tcp.port | tr -d '\r')"
adb shell grep -i ':15B3 ' /proc/net/tcp /proc/net/tcp6 || adb shell ss -ltn 2>/dev/null || adb shell cat /proc/net/tcp /proc/net/tcp6 || true

echo "=== launching SmoothTV MainActivity ==="
adb logcat -c
adb shell am start -W -n tv.smoothtv.app/.ui.MainActivity
sleep 4
adb shell dumpsys activity activities | grep -E 'mResumedActivity|ResumedActivity' | head -5 || true
adb exec-out screencap -p > e2e-out/smoothtv-main.png

# Verify "1. Connect & Scan TV" received initial focus (or move focus to it explicitly if touch mode).
adb shell uiautomator dump /sdcard/ui0.xml >/dev/null 2>&1 || true
adb shell cat /sdcard/ui0.xml > e2e-out/ui-initial.xml 2>/dev/null || true

echo "=== tapping Connect & Scan TV via focused button (or exact bounds) ==="
connect_xy=$(python3 -c '
import re, pathlib
t = pathlib.Path("e2e-out/ui-initial.xml").read_text(errors="replace")
m = re.search(r"text=\"1\.  Connect &amp; Scan TV\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", t)
if m:
    print(f"{(int(m.group(1))+int(m.group(3)))//2} {(int(m.group(2))+int(m.group(4)))//2}")
')
echo "connect button center: ${connect_xy:-missing}"
if grep -q 'text="1.  Connect &amp; Scan TV"[^>]*focused="true"' e2e-out/ui-initial.xml 2>/dev/null; then
  echo "PASS: Connect & Scan TV has initial focus"
  adb shell input keyevent KEYCODE_DPAD_CENTER
elif [ -n "$connect_xy" ]; then
  adb shell input tap $connect_xy
else
  adb shell input keyevent KEYCODE_DPAD_CENTER
fi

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
  sleep 6
  adb shell uiautomator dump /sdcard/ui2.xml >/dev/null 2>&1 || true
  adb shell cat /sdcard/ui2.xml > e2e-out/ui-after-approve.xml 2>/dev/null || true
  adb exec-out screencap -p > e2e-out/smoothtv-after-approve.png
fi

echo "=== rendered UI text summary ==="
python3 - <<'PY'
import re, pathlib
for name in ("ui-initial.xml", "ui-after-connect.xml", "ui-after-approve.xml"):
    p = pathlib.Path("e2e-out") / name
    if not p.exists():
        continue
    txt = p.read_text(errors="replace")
    items = [m for m in re.findall(r'text="([^"]+)"', txt) if m.strip()]
    print(f"--- {name} ({len(items)} text nodes) ---")
    for it in items[:40]:
        print(" ", it.replace("&#10;", " | "))
PY

echo "=== checking live loopback ADB probe succeeded ==="
final_ui="e2e-out/ui-after-connect.xml"
[ -f e2e-out/ui-after-approve.xml ] && final_ui="e2e-out/ui-after-approve.xml"
if grep -q 'text="CONNECTED"' "$final_ui" 2>/dev/null; then
  echo "PASS: SmoothTV connected over real loopback adbd!"
else
  echo "FAIL: SmoothTV did not reach CONNECTED state!"
  exit 1
fi

echo "=== opening Package Builder ==="
builder_xy=$(python3 -c '
import re, pathlib
t = pathlib.Path("e2e-out/ui-initial.xml").read_text(errors="replace")
m = re.search(r"text=\"3\.  Package Builder \(Inspect / Customize\)\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", t)
if m:
    print(f"{(int(m.group(1))+int(m.group(3)))//2} {(int(m.group(2))+int(m.group(4)))//2}")
')
adb shell input tap $builder_xy
sleep 5
adb shell dumpsys activity activities | grep -E 'mResumedActivity|ResumedActivity' | head -5 || true
adb shell uiautomator dump /sdcard/ui-builder.xml >/dev/null 2>&1 || true
adb shell cat /sdcard/ui-builder.xml > e2e-out/ui-builder.xml 2>/dev/null || true
adb exec-out screencap -p > e2e-out/smoothtv-builder.png

if grep -q 'Package Builder' e2e-out/ui-builder.xml 2>/dev/null; then
  echo "PASS: PackageBuilderActivity opened and populated!"
else
  echo "FAIL: PackageBuilderActivity did not open!"
  exit 1
fi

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
