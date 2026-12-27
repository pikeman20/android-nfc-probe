#!/usr/bin/env bash
set -euo pipefail
command -v adb >/dev/null || { echo "adb not found" >&2; exit 1; }
# Honor ANDROID_SERIAL if set. Do not clear logs or modify device settings.
# Restrict vendor messages to warnings/errors rather than raw packet traces.
exec adb logcat -b main -b system -v threadtime -T 1 -s \
    NFCProbe:V NfcService:D NativeNfcTag:D NfcDispatcher:W NfcTag:W \
    libnfc_nci:W NfcNci:W NxpHal:W NxpNci:W NxpTml:W AndroidRuntime:E
