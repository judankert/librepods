# OnePlus random-disconnect trial patch

## Status and scope
Installed on the OnePlus 15 (CPH2747) as an in-place update on 2026-09-30:
`1.0.0-rc2-stability-oneplus-20260930-debug`, package `me.kavishdevar.librepods`, versionCode 63.

This is a reversible trial, not a confirmed cure. The two preceding RootTrace recordings show three spontaneous classic-link disconnects with HCI reason `0x13` (peer termination) before AACP/ATT EOF. That identifies the first failing layer, not the stimulus. Other events include a deliberate local Bluetooth reset and a distinct timeout; they are not counted as the same failure.

The latest user scope explicitly excludes WhatsApp/call-routing fixes pending a dedicated call capture. Experimental call guards were removed before the final build. MediaController, AutoTransparencyController, head-tracking behavior, takeover logic, ear-detection profile policy behavior and cellular-call handlers remain identical to the diagnostic baseline except connection-session lifecycle integration.

## Implemented changes
- **Primary AACP versus optional ATT:** primary AACP is connected and published without waiting for ATT. Optional ATT setup runs separately and a failure cannot veto the primary session. ATT is assigned before its captured-socket reader starts.
- **Attempt and session ownership:** one connect attempt in flight, generation/socket identity checks for delayed bootstrap work and reader processing. EOF, read errors and normal reader exits carry generation/socket identifiers; an old reader's disconnect cannot clear a replacement session.
- **Connection timeouts and shutdown:** blocking BluetoothSocket.connect is bounded by a helper that closes the socket on timeout/interruption. Pending connection sockets are tracked and closed on service shutdown; shutdown prevents late publication. Primary and ATT sockets are closed during teardown/replacement, and connection jobs use a service-owned coroutine scope.
- **ATT reader replacement:** readers capture their own socket and generation. Replacing a reader invalidates its predecessor and prevents late cleanup from stopping a new reader.
- **Serialized AACP writes:** packet writes are serialized, with connection identity rechecked under the write lock. No intentional changes to packet contents or feature preferences.
- **Native vendor-ID hook:** when disabled, delegate without modifying the caller record. When enabled, copy the record and change only vendor identity; invoke the Android original exactly once and log its saved result. Missing originals fail explicitly.
- **Cross-thread visibility:** shared socket references are volatile.

Auto Transparency and DEBUG-BTTRACE/DEBUG-ATCA instrumentation are preserved. No pairing reset, app-data clearing, privilege grant, root-module deployment, Bluetooth toggle or reboot was performed.

## Verification
- FOSS unit tests: **18 passed**, zero failures/errors, including **10 existing Auto Transparency tests** and **8 connection-safety tests**.
- Play-flavor unit tests: **18 passed**, zero failures/errors (same test suite exercised against the other flavor).
- Native hook: **6 cases passed** against the actual production function. The same test harness fails against the pinned pre-patch implementation, establishing regression coverage for original-call count, feature gate, unchanged caller data, preserved fields, null records and missing original.
- FOSS debug APK and native libraries built successfully. Fixed arm64 native log markers verified inside the APK.
- APK signer matches the previously installed diagnostic build. Installed phone APK SHA-256 equals the workstation artifact:
  `c70ac31b70900728d7f22a52eb94a8f338f783d79f4082a09c2782dd70417d48`.
- Package version and app UID verified after installation. `settings.xml` and `packet_logs.xml` were checksum-identical to the private backup. Android's `files/profileInstalled` marker changed during normal package replacement; this is not a preferences/data reset.
- Post-install AirPodsService observed running. No fatal exception found in the bounded app-PID log read. This is a smoke check, not a real AirPods reproduction.
- Lint: **15 errors, 215 warnings**, exactly the same findings as the diagnostic baseline (compared by issue id, severity, message and file, ignoring moved line numbers). No new findings. Do not describe lint as passing.
- Canonical repo's preexisting dirty tracing diff remains checksum-identical. Changes are isolated in the trial branch/worktree.

## Native activation caveat
The fixed library is inside the installed APK. The Bluetooth process was not restarted by the agent. It retains the same PID as before installation, and the after-install process-map inspection did not establish that the new hook had loaded. APK installation is not proof that already-loaded Bluetooth-process native code has been replaced.

For a clean native-hook trial, when not in a call or using audio, manually restart Bluetooth or reboot the phone and then open LibrePods. Verify hook initialization/loading in a later capture. Restarting Bluetooth is disruptive; it was deliberately not automated. A restart can reset an intermittent symptom by itself, so record it when comparing results.

## Test the next real disconnect
1. Start RootTrace before the normal playback scenario. Keep the same AirPods, nearby devices and app preferences initially.
2. Record whether Bluetooth was restarted and note the APK version in the capture.
3. On a random drop, press **Issue happened** immediately; keep recording 30–60 seconds, then stop and export.
4. Compare whether the first failure is still controller `0x13`, and whether AACP reconnection/optional ATT failure behaves differently.
5. If drops persist, the next discriminating test is basic Bluetooth playback with LibrePods truly stopped versus LibrePods running. A globally loaded native hook may remain in Bluetooth despite stopping the app; record that limitation.
6. Investigate possible peer ownership/OEM competition only with evidence. Do not disable packages, grant privileges or change pairing as an untracked variable. A deliberately approved HCI-snoop capture can identify protocol events before the peer termination if logcat remains insufficient.

Call testing is separate and deliberately deferred. A WhatsApp call capture needs a consenting real contact or second account/device; an arbitrary dummy number is not a valid echo test.

## Workstation paths and reproduction
All source edits and compilation were performed on `justin-desktop` via WireGuard SSH `justin@10.0.0.5`.

- Worktree: `/home/justin/.local/state/librepods/worktrees/stability-20260930-214214`
- Branch: `fix/oneplus-stability-20260930-214214`
- Baseline: `e421e79225c4013c81bc3d86d29840d971d7dfea`
- Artifact/evidence: `/home/justin/.local/state/librepods/stability/20260930-214214/`
- Trial APK: `LibrePods-1.0.0-rc2-stability-oneplus-20260930-debug.apk` in that evidence directory.
- Old installed APK: `pre-fix-installed.apk` in that directory.
- Private app-data backup: `app-private-backup.tar` (private, do not publish/commit).
- Verification JSON: `verification.json` in that directory and `verification/final-verification.json` in the worktree.
- Build/lint logs: `verification/final-build.log`, `verification/final-lint.log` in the worktree.

```bash
cd /home/justin/.local/state/librepods/worktrees/stability-20260930-214214/android
./gradlew :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :app:assembleFossDebug --console=plain
python3 app/src/testNative/vendor_hook_test.py
```

## Rollback
Discover the current explicit ADB serial first. On the workstation, reinstall the backed-up APK in place (same signer and versionCode):

```bash
adb -s <CURRENT_SERIAL> install -r /home/justin/.local/state/librepods/stability/20260930-214214/pre-fix-installed.apk
```

Verify installed APK hash against the backup and version `1.0.0-rc2-diag-oneplus-20260930-debug`. Do not uninstall or restore the app-data tar as part of routine rollback; the in-place update preserves settings. Native code may require a subsequent user-controlled Bluetooth restart/reboot to return to the previous loaded library. Restoring app-private data needs separate consent and stopped-app handling.
