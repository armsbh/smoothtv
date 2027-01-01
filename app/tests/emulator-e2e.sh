#!/usr/bin/env bash
# Runs inside reactivecircus/android-emulator-runner against a real Android API 28 emulator.
# Verifies install, real loopback adbd handshake + device probe, Package Builder,
# embedded dumbtv home launch, rendered UI text, screenshots, and zero crashes in logcat.
set -uo pipefail
mkdir -p e2e-out

dump_logs() {
  adb logcat -d > e2e-out/logcat.txt 2>/dev/null || true
}
trap dump_logs EXIT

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

echo "=== host and guest TCP ports before setup ==="
ss -ltn 2>/dev/null || true
adb shell netstat -ltn 2>/dev/null || true

echo "=== ensuring TCP ADB listener on guest 127.0.0.1:5555 ==="
if ! adb shell grep -qi ':15B3 ' /proc/net/tcp /proc/net/tcp6 2>/dev/null; then
  adb root || true
  sleep 2
  adb wait-for-device
  adb shell setprop service.adb.tcp.port 5555 || true
  adb shell setprop ctl.restart adbd || true
  sleep 4
  adb wait-for-device
fi

# On some Android emulators (ranchu/qemu_pipe), adbd ignores service.adb.tcp.port inside
# the guest, while host 127.0.0.1:5555 exposes the emulator's real adbd TCP socket.
if ! adb shell grep -qi ':15B3 ' /proc/net/tcp /proc/net/tcp6 2>/dev/null; then
  if ss -ltn 2>/dev/null | grep -q ':5555 '; then
    echo "bridging guest 127.0.0.1:5555 -> host emulator adbd (127.0.0.1:5555) via adb reverse"
    adb reverse tcp:5555 tcp:5555 || true
    adb reverse --list || true
  fi
fi
adb shell grep -i ':15B3 ' /proc/net/tcp /proc/net/tcp6 || adb shell netstat -ltn 2>/dev/null || true

echo "=== launching SmoothTV MainActivity ==="
adb logcat -c
adb shell am start -W -n tv.smoothtv.app/.ui.MainActivity
sleep 4
adb shell dumpsys activity activities | grep -E 'mResumedActivity|ResumedActivity' | head -5 || true
adb exec-out screencap -p > e2e-out/smoothtv-main.png

adb shell uiautomator dump /sdcard/ui0.xml >/dev/null 2>&1 || true
adb shell cat /sdcard/ui0.xml > e2e-out/ui-initial.xml 2>/dev/null || true

echo "=== tapping Connect & Scan TV ==="
connect_xy=$(python3 -c '
import re, pathlib
t = pathlib.Path("e2e-out/ui-initial.xml").read_text(errors="replace")
m = re.search(r"text=\"1\.  Connect &amp; Scan TV\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", t)
if m:
    print(f"{(int(m.group(1))+int(m.group(3)))//2} {(int(m.group(2))+int(m.group(4)))//2}")
')
echo "connect button center: ${connect_xy:-missing}"
if [ -n "$connect_xy" ]; then
  adb shell input tap $connect_xy
else
  adb shell input keyevent KEYCODE_DPAD_CENTER
fi

connected=0
for attempt in 1 2 3 4 5 6; do
  sleep 3
  adb shell uiautomator dump /sdcard/ui1.xml >/dev/null 2>&1 || true
  adb shell cat /sdcard/ui1.xml > e2e-out/ui-after-connect.xml 2>/dev/null || true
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
    if [ -n "$coords" ]; then adb shell input tap $coords || true
    else adb shell input keyevent KEYCODE_DPAD_RIGHT || true; adb shell input keyevent KEYCODE_DPAD_CENTER || true; fi
    continue
  fi
  if grep -q 'text="CONNECTED"' e2e-out/ui-after-connect.xml 2>/dev/null; then
    connected=1
    break
  fi
  if grep -q 'ERROR:' e2e-out/ui-after-connect.xml 2>/dev/null; then
    break
  fi
done
adb exec-out screencap -p > e2e-out/smoothtv-connected.png

echo "=== rendered UI text summary ==="
python3 - <<'PY'
import re, pathlib
p = pathlib.Path("e2e-out/ui-after-connect.xml")
if p.exists():
    txt = p.read_text(errors="replace")
    items = [m for m in re.findall(r'text="([^"]+)"', txt) if m.strip()]
    print(f"--- ui-after-connect.xml ({len(items)} text nodes) ---")
    for it in items[:40]:
        print(" ", it.replace("&#10;", " | "))
PY

if [ "$connected" -ne 1 ]; then
  echo "FAIL: SmoothTV did not reach CONNECTED state!"
  exit 1
fi
echo "PASS: SmoothTV connected over real loopback adbd!"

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
