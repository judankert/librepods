# LibrePods / OnePlus diagnostic kit

All source edits, builds, logs and ADB operations are on the workstation. No APK was installed, no permission/pairing/settings/module change was made and no live AirPods test was performed during preparation.

## Paths

- Device: OnePlus 15 CPH2747, workstation USB serial `3B164B00FWR00000` (re-verify before a run).
- Diagnostic source worktree: `/home/justin/.local/state/librepods/worktrees/oneplus-20260930-165519`
- Branch: `diagnostics/oneplus-20260930-165519`
- APK: `/home/justin/.local/state/librepods/diagnosis/20260930-165519/artifacts/LibrePods-OnePlus15-diagnostic-20260930.apk`
- Installed APK rollback copy: `/home/justin/.local/state/librepods/diagnosis/20260930-165519/installed-librepods.apk`
- Private evidence/capture root: `/home/justin/.local/state/librepods/diagnosis/20260930-165519`
- Desktop shortcut: `~/Desktop/LibrePods-Diagnostics-20260930`

## Diagnostic build boundary

The fork's Auto Transparency controller is preserved. Instrumentation adds monotonic time/service identity, connection-attempt IDs, local/reader/global socket identity, stale-reader broadcast provenance, AACP/ATT TX/EOF/close logs, profile-action call sites and a passive audio observer (mode, communication device, SCO and audio-device changes). It never requests or changes a communication route, profile policy or SCO transport. Existing app behavior, including suspected races, is intentionally not fixed in this observational build.

The passive monitor is debug-only. Framework dumps are still authoritative when broadcast/listener observations are absent. AACP EOF, ACL link loss, A2DP disconnection, HFP disconnection and SCO loss are separate events.

The final manifest records APK hash/signature/metadata. The installed certificate matches, permitting a later in-place update with `adb -s 3B164B00FWR00000 install -r <APK>`; never uninstall to overcome a mismatch. Installation remains deliberately deferred to preserve current phone state. First compare current APK hash, hook mapping, scope and package state to the saved baseline. Updating an Xposed APK does not establish that an already running Bluetooth process reloaded its native code. A reboot/Bluetooth restart, if needed, is a separate agreed test change.

## Private saved Logcat Reader files and root

Eight captures were copied from `/data/user/0/com.dp.logcatapp/files/logcat/`; their hashes were verified against the phone. This is app-private storage: UID 2000 with zero effective capabilities could not read it. The actual ADB shell was already UID 0 in KernelSU context, so `adb pull` used root privileges without an additional `su` command. The duplicate exported August-28 log under `/sdcard/Download/` was readable with UID 2000; that copy does not require root.

Raw captures and Bluetooth/audio/Telecom dumps can contain identifiers, call details and AACP proximity keys. They are private (directories 0700, files 0600) and excluded from Git. Do not publish raw evidence. Share only redacted first-failure excerpts.

## Read-only capture tooling

The capture script was exercised against the actual attached phone without AirPods interaction. It does not clear logcat, enable HCI snoop, change settings, stop apps or modify modules. A capture gets a NEW output directory, selected serial/model verification, start/end Bluetooth/audio/Telecom/package/settings snapshots, periodic audio snapshots, time anchors, raw logcat, and a SHA-256 manifest. Default duration 300 seconds; hard CLI maximum 900 seconds, log budget maximum 128 MiB.

Run on the workstation when Justin is present:

```sh
python3 /home/justin/.local/state/librepods/worktrees/oneplus-20260930-165519/tools/diagnosis/capture.py capture \
  --serial 3B164B00FWR00000 \
  --out "$HOME/.local/state/librepods/diagnosis/run-$(date +%Y%m%d-%H%M%S)-scenario-A" \
  --seconds 300 --interval 15 --max-mib 64
```

For markers from a second shell, use the exact active output directory:

```sh
python3 /home/justin/.local/state/librepods/worktrees/oneplus-20260930-165519/tools/diagnosis/capture.py mark --out "$ACTIVE_CAPTURE_DIR" music-start
python3 /home/justin/.local/state/librepods/worktrees/oneplus-20260930-165519/tools/diagnosis/capture.py mark --out "$ACTIVE_CAPTURE_DIR" stem-pause
python3 /home/justin/.local/state/librepods/worktrees/oneplus-20260930-165519/tools/diagnosis/capture.py mark --out "$ACTIVE_CAPTURE_DIR" whatsapp-call-start
python3 /home/justin/.local/state/librepods/worktrees/oneplus-20260930-165519/tools/diagnosis/capture.py mark --out "$ACTIVE_CAPTURE_DIR" bluetooth-selected
python3 /home/justin/.local/state/librepods/worktrees/oneplus-20260930-165519/tools/diagnosis/capture.py mark --out "$ACTIVE_CAPTURE_DIR" first-failure
```

Markers are local-only and timestamped in UTC. Capture start/end records phone wall time and uptime to correlate app monotonic timestamps with logcat. Ctrl-C stops this capture only and saves final snapshots/manifests; it does not stop a preexisting Logcat Reader recorder.

## Later run order — one variable at a time

1. Re-verify phone identity, installed package/permissions, saved settings and native hook lifetime. Do not turn every feature on simultaneously or reset pairing to make the setup look clean.
2. Keep music app, AirPods, wearing state, screen state and WhatsApp scenario consistent. Record AirPods model/firmware; mark music start, stem pause/resume, call start/answer, manual Bluetooth route selection, and first failure. Remain at each setup for several claimed one-minute cycles.
3. **A: existing no-service baseline**, explicitly label any native hook still loaded. Force-stop alone is not a clean no-hook control.
4. **B: diagnostic LibrePods with Auto Transparency and optional takeover/ear-removal profile switching disabled**. Preserve every old value in a change ledger and obtain permission before installing/starting/altering settings. Current runtime Bluetooth permission is absent; grant via an agreed UI/setup sequence, not silently as part of collection.
5. **C: enable Auto Transparency alone**, same music/stem/call scenario. If needed isolate ear detection, charging-driven switching, takeover and Apple/ATT impersonation as separate steps, not bundled changes.
6. If evidence points to OEM AACP contention, identify the real native client/socket owner before a reversible OEM-integration comparison. Do not disable an overlay or the Bluetooth service speculatively.
7. For total link failures, enable full HCI snoop only with agreed scope, preserve original setting, verify actual capture file/format, collect a narrow test interval and restore the original state afterward. Merely finding `/data/misc/bluetooth/logs/` is not proof of a usable HCI capture. No HCI setting was changed during preparation.
8. Correlate the FIRST edge: app profile policy/close intent, AirPods ownership change, AACP/ATT EOF, HFP/SCO rejection, ACL/HCI reason, or Bluetooth process death. Do not diagnose from later retries alone or presume a 60-second app timer.
9. Implement the smallest supported fix in a separate experiment after the observational run. Rebuild/test and repeat the same reproduction plus Auto Transparency regressions.

## Verification limits

Compilation and controller unit tests do not verify runtime Bluetooth stability or the passive monitor on this phone. The APK is ready, not yet installed/exercised. Upstream lint failures remain unsuppressed; the observational monitor adds no lint issues in the checked report. No claims of a fixed disconnect loop are made.
