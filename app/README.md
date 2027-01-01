# SmoothTV On-TV App & Builder

A single sideloadable APK (`tv.smoothtv.app`) that runs the SmoothTV / dumbtv cleanup **directly on your Fire TV or Android TV** — no computer, bash, Python, or external `adb` needed.

## What it does

- **Connects to your TV over loopback ADB (`127.0.0.1:5555`)** using a pure-Java ADB-over-TCP client (RSA-2048 identity key, `shell:` exit codes, binary-safe `sync:` file pushes). Can also target another TV on your LAN by IP:port.
- **Embeds the universal `dumbtv home` launcher APK offline** (built from `launcher/` during `app/build.sh`, SHA-256 verified before install) — no per-TV launcher rebuild required.
- **Bundles the repo's real `data/` lists and 70+ `catalog/devices/*.yaml` profiles** directly in the APK so on-TV safety rules stay aligned with the scripts (`never-disable.txt`, hard-coded safety floor, Prime Video & Alexa toggles, Fire OS 6 `Keeper` vs Fire OS 7/8 `Guard`).
- **On-TV DNS Filter setup** — downloads pinned `personalDNSfilter` (`1506103`, SHA-256 verified), composes and validates the HaGeZi + `extra-hosts.txt` blocklist on-device (offline fallback to bundled lists if unreachable), configures Fire OS 6/7 automatically, and stages the blocklist to `/sdcard/Android/media/dnsfilter.android/` on Fire OS 8 / Android 11+ with clear remote steps.
- **On-TV Package Builder & Catalog Inspector** — browse every installed package (Recommended / Candidates / Protected / User / Disabled / All), toggle packages safely with `never-disable` enforced, and export a privacy-scrubbed YAML device report to `/sdcard/Android/media/tv.smoothtv.app/device-report.yaml`.
- **Full Snapshot & Undo** — records pre-change settings and disabled/starved packages before editing anything so Restore puts your TV back cleanly.
- **Optional SmartTube install** — downloads pinned SmartTube `32.56s` (SHA-256 verified) and reversibly disables stock YouTube.

## Why no computer is required

Android does not let a normal sideloaded app call `pm disable-user`, `appops`, `netpolicy`, or `settings put secure` directly. Instead, you enable **Developer Options → ADB debugging** once with your TV remote, sideload `smoothtv.apk`, press **Connect & Scan TV**, and press **Always allow → OK** on the TV's own debugging dialog. SmoothTV then holds the same `shell` privileges as a desktop `adb` session.

## What permissions it asks for

Only **`android.permission.INTERNET`** (used for `127.0.0.1:5555` loopback ADB, optional LAN targets, and downloading checksum-verified `personalDNSfilter`, HaGeZi blocklists, and optional SmartTube). No analytics, no accounts, no root, nothing written to `/system`.

## Build it yourself

Requires JDK 17 and the Android SDK (`platforms;android-25` and `build-tools;34.0.0`):

```sh
./app/build.sh    # outputs app/build/smoothtv.apk (and builds launcher/build/dumbtv-home.apk)
```

Every push/PR also runs `.github/workflows/validate.yml`, which executes the host-side Java protocol/rule/config tests and uploads `smoothtv-apk` and `dumbtv-home-apk` as downloadable CI artifacts.

## Limits worth knowing

- **Fire OS 8 / Android 11+:** `Android/data/dnsfilter.android/` is hidden from `adb`, so SmoothTV stages the generated blocklist to `/sdcard/Android/media/dnsfilter.android/dumbtv-blocklist.txt` and gives you the one-time filter import step.
- **Android TV 11+ Wireless Debugging:** if your TV only listens on a random TLS wireless debugging port instead of `5555`, enable legacy ADB over TCP on port `5555` or connect over LAN.
- **Fire OS 5 and older:** refuses `pm disable-user` and is explicitly blocked in-app.
