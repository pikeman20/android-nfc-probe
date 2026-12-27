# Android NFC Probe
Read-only Android NFC reader-mode diagnostics for the LG G6 (H873) and other
Android phones. The app reports adapter state, activity lifecycle and discovered
tag technologies; it does not access card contents or identifiers.

## Build (no Gradle)
Requires JDK 17, Android SDK platform 35, build-tools 35.0.0, Bash and zip.
Defaults to ~/jdk17 and ~/Android/Sdk when available.

For upgrades from V1, keep the original APK signing key locally: copy the old
debug.keystore into this checkout (or set NFC_KEYSTORE to its absolute path).
If the original alias or passwords differ, set NFC_KEY_ALIAS, NFC_STORE_PASS and
NFC_KEY_PASS locally. Never commit a signing key.

```sh
bash build.sh
adb install -r --no-incremental NFCProbe.apk
adb shell am start -n lab.nfcprobe/.MainActivity
adb logcat -T 1 -v time -s NFCProbe
```

Keep the screen unlocked and the probe activity in the foreground. Test with a
known working lab tag; remove and re-present the tag after each poll-mode change.
Use Apply / restart reader to compare NFC-A only, all standard technologies,
and NDEF-check enabled or disabled. Reader requested is not proof RF polling works.

For subsequent versions, run git pull, then the same build and install commands.

## V3 diagnostics
Start with Metadata only. It reports Android's discovered tag technology list,
ATQA (bytes as returned by Android), SAK and MIFARE Classic type/size/sector and
block counts. These are cached protocol metadata, not tag memory contents.
The app does not log tag identifiers.

For a known lab tag, remove it before changing mode, select either NfcA connect
only or MifareClassic connect only, tap Apply / restart reader and re-present
the tag. These modes exercise the ordinary Android technology connection and
close it immediately. They do not send tag commands, authenticate or write.
Keep each connection test separate, as closing one technology may disturb the
current tag session.

Elapsed since reader request includes the time until the tag is presented;
it is not RF transaction latency. The connection duration is host API elapsed
time. Neither metadata nor successful connection establishes a magic-card
generation or support for arbitrary RF framing.

## V4 automatic connection matrix
Tap Run all 4 connection tests and hold one known lab tag steady. The app runs
NFC-A only with each combination of NfcA/MifareClassic connection and the
Skip NDEF check flag. It closes each connection, stops reader mode, then
requests a new session after one second. If the tag is not rediscovered, lift
and re-present it without changing controls. A 12-second discovery timeout
is recorded as NO TAG CALLBACK, not a connection failure.
Only one discovery callback is processed per automatic case. On completion
the app logs AUTO SUMMARY BEGIN/END with all four outcomes. Cancel stops the
sequence; the sequence also stops if the Activity leaves the foreground.
Manual mode remains available via Apply / restart reader. No tag commands or
memory access are performed.

## V4.1 startup responsiveness
The Activity now opens idle rather than automatically enabling reader mode
during onResume. Tap Apply / restart reader for a manual test or Run all 4
connection tests for the automatic matrix. Reader enable/disable and the adapter
enabled check run on a single background executor, so a slow reader request
does not directly block UI rendering. NFC still requires the app in foreground.
The discovery timeout begins after enable returns. Logs distinguish request
queue, enable duration, discovery and connection duration.

## V4.2 connection error diagnostics
The probe logs the reader session number, adapter state check, enable/disable
timing, exact connect/isConnected/close call boundaries, and full exception
stack traces (including causes). The tests still use only the standard
connection APIs; no tag commands or memory access are performed.

Run the host-side collector before selecting Run all 4 connection tests:

```sh
./capture-diagnostics.sh | tee nfc-diagnostics.log
```

The script reads existing Android logcat messages, including app logs and
selected NFC framework and HAL tags. It changes neither controller settings
nor log levels. Device-side vendor messages depend on the ROM's existing log
configuration and may not reveal the cause. Stop the collector with Ctrl+C
after AUTO SUMMARY END, and review the local log for private information
before sharing. Log files are ignored by Git.

## V4.3 tag profile
Select Tag profile (metadata only) and Apply / restart reader for a known
test tag. The profile reports the technology family Android can recognize and
advertised capacity. With Skip NDEF unchecked, it also reports the cached
NDEF type and maximum NDEF size, or whether NdefFormatable was enumerated.
No NDEF payload, identifier or tag memory is read by the app. The NDEF
discovery performed by Android itself is standard reader discovery.

These properties describe protocol compatibility, not the physical chip
manufacturer, exact IC model or generation; the profile explicitly reports
those as UNKNOWN. Compare profiles only as an interoperability diagnostic.
