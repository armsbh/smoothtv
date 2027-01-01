#!/usr/bin/env bash
# Builds app/build/smoothtv.apk from bare Android SDK tools (no Gradle, no external libs).
# Embeds:
#   - the universal dumbtv home launcher APK (compiled from ../launcher unless already present)
#   - data/ package, protection, settings, and blocklist files
#   - catalog/devices.tsv generated from catalog/devices/*.yaml
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"

# shellcheck disable=SC1091
source version.env
MIN_SDK=${MIN_SDK:-25}
TARGET_SDK=${TARGET_SDK:-28}
ROOT=$(cd .. && pwd)

SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [[ -z $SDK ]]; then
  for d in /opt/homebrew/share/android-commandlinetools "$HOME/Library/Android/sdk"; do
    if [[ -f $d/platforms/android-$MIN_SDK/android.jar ]]; then SDK=$d; break; fi
  done
fi
JAR=$SDK/platforms/android-$MIN_SDK/android.jar
BT=$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1 || true)
[[ -f $JAR ]] || { echo "error: $JAR missing — sdkmanager 'platforms;android-$MIN_SDK'" >&2; exit 1; }
[[ -x $BT/aapt2 ]] || { echo "error: no build-tools in $SDK — sdkmanager 'build-tools;34.0.0'" >&2; exit 1; }

JDK17_PATHS=(/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home /usr/lib/jvm/java-17-openjdk)
javac_major() { "$1/bin/javac" -version 2>&1 | sed -n 's/^javac \([0-9]*\).*/\1/p'; }
if [[ -z ${JAVA_HOME:-} || ! -x ${JAVA_HOME:-}/bin/javac ]]; then
  for j in "${JDK17_PATHS[@]}" /opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home \
           "$(/usr/libexec/java_home 2>/dev/null || true)"; do
    if [[ -n $j && -x $j/bin/javac ]]; then JAVA_HOME=$j; break; fi
  done
fi
if [[ -z ${JAVA_HOME:-} ]] || [[ $(javac_major "$JAVA_HOME") -ge 21 ]]; then
  for j in "${JDK17_PATHS[@]}"; do [[ -x $j/bin/javac ]] && { JAVA_HOME=$j; break; }; done
fi
[[ -x ${JAVA_HOME:-}/bin/javac ]] || { echo "error: no JDK found" >&2; exit 1; }
export JAVA_HOME

# Ensure the embedded universal launcher APK exists (single build works on Fire OS 6-8 & Android TV).
LAUNCHER_APK="$ROOT/launcher/build/dumbtv-home.apk"
if [[ ${SKIP_LAUNCHER_BUILD:-0} != 1 || ! -f $LAUNCHER_APK ]]; then
  "$ROOT/launcher/build.sh"
fi
[[ -f $LAUNCHER_APK ]] || { echo "error: $LAUNCHER_APK missing" >&2; exit 1; }

KEYSTORE=${SMOOTHTV_KEYSTORE:-$PWD/smoothtv.keystore}
KEYPASS=${SMOOTHTV_KEYPASS:-smoothtvapp}
if [[ ! -f $KEYSTORE ]]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEYSTORE" -alias smoothtv -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass "$KEYPASS" -keypass "$KEYPASS" -dname "CN=SmoothTV" >/dev/null
  echo "created signing key $KEYSTORE"
fi

WORK=$(mktemp -d "${TMPDIR:-/tmp}/smoothtv-app.XXXXXX")
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/gen" "$WORK/classes" "$WORK/assets/data" "$WORK/assets/catalog" "$WORK/assets/launcher" "$WORK/assets/bundled" build

# Bundle repo data lists directly so on-TV rules stay in sync with the scripts.
cp -R "$ROOT/data/"* "$WORK/assets/data/"
cp "$ROOT/launcher/version.env" "$WORK/assets/launcher/version.env"
cp "$LAUNCHER_APK" "$WORK/assets/bundled/dumbtv-home.apk"
if command -v sha256sum >/dev/null; then
  sha256sum "$LAUNCHER_APK" | awk '{print $1}' > "$WORK/assets/bundled/dumbtv-home.sha256"
else
  shasum -a 256 "$LAUNCHER_APK" | awk '{print $1}' > "$WORK/assets/bundled/dumbtv-home.sha256"
fi

# Generate compact TSV catalog from catalog/devices/*.yaml (no YAML parser needed on TV).
python3 - "$ROOT/catalog/devices" "$WORK/assets/catalog/devices.tsv" <<'PY'
import glob, os, sys
try:
    import yaml
except ImportError:
    yaml = None

devices_dir, out_path = sys.argv[1], sys.argv[2]

def clean(v):
    if v is None:
        return ""
    if isinstance(v, list):
        v = "; ".join(str(x) for x in v)
    return str(v).replace("\t", " ").replace("\r", " ").replace("\n", " ").strip()

def fallback_parse(path):
    rec = {"id": "", "platform": "", "title": "", "status": "", "models": "", "tested_on": "", "developer_mode": "", "ip_location": ""}
    with open(path, encoding="utf-8") as fh:
        for line in fh:
            s = line.strip()
            for key in ("id", "platform", "title", "status", "tested_on", "developer_mode", "ip_location"):
                if s.startswith(key + ":"):
                    rec[key] = s.split(":", 1)[1].strip().strip('"').strip("'")
            if s.startswith("- ") and not rec["models"]:
                rec["models"] = s[2:].strip().strip('"').strip("'")
    return rec

rows = []
for path in sorted(glob.glob(os.path.join(devices_dir, "*.yaml"))):
    if os.path.basename(path).startswith("_"):
        continue
    if yaml is not None:
        with open(path, encoding="utf-8") as fh:
            data = yaml.safe_load(fh) or {}
        cols = [
            clean(data.get("id")),
            clean(data.get("platform")),
            clean(data.get("title")),
            clean(data.get("status")),
            clean(data.get("models")),
            clean(data.get("tested_on")),
            clean(data.get("developer_mode")),
            clean(data.get("ip_location")),
        ]
    else:
        data = fallback_parse(path)
        cols = [clean(data.get(k)) for k in ("id", "platform", "title", "status", "models", "tested_on", "developer_mode", "ip_location")]
    if cols[0]:
        rows.append("\t".join(cols))

with open(out_path, "w", encoding="utf-8") as out:
    out.write("# id\tplatform\ttitle\tstatus\tmodels\ttested_on\tdeveloper_mode\tip_location\n")
    for r in rows:
        out.write(r + "\n")
print(f"bundled {len(rows)} catalog device profiles")
PY

"$BT/aapt2" compile --dir res -o "$WORK/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml "$WORK/res.zip" \
  -A "$WORK/assets" \
  --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  --java "$WORK/gen" -o "$WORK/app.apk"

find src "$WORK/gen" -name '*.java' > "$WORK/sources.txt"
"$JAVA_HOME/bin/javac" --release 8 -Xlint:all -Xlint:-options -Werror -encoding UTF-8 \
  -classpath "$JAR" -d "$WORK/classes" @"$WORK/sources.txt"

find "$WORK/classes" -name '*.class' > "$WORK/classes.txt"
"$BT/d8" --release --min-api "$MIN_SDK" --lib "$JAR" --output "$WORK" @"$WORK/classes.txt"
(cd "$WORK" && zip -q -X app.apk classes.dex)

"$BT/zipalign" -f -p 4 "$WORK/app.apk" "$WORK/aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KEYPASS" --key-pass "pass:$KEYPASS" \
  --out build/smoothtv.apk "$WORK/aligned.apk"
"$BT/apksigner" verify build/smoothtv.apk

perms=$("$BT/aapt2" dump permissions build/smoothtv.apk | grep -c 'uses-permission' || true)
printf 'built build/smoothtv.apk  %s bytes  %s uses-permission entries\n' \
  "$(wc -c < build/smoothtv.apk | tr -d ' ')" "$perms"