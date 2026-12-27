#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
if [[ -z ${JAVA_HOME:-} && -d "$HOME/jdk17" ]]; then export JAVA_HOME="$HOME/jdk17"; fi
if [[ -n ${JAVA_HOME:-} ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
BT="$SDK/build-tools/${BUILD_TOOLS_VERSION:-35.0.0}"
JAR="$SDK/platforms/android-${ANDROID_API:-35}/android.jar"
for tool in javac jar keytool zip; do
    command -v "$tool" >/dev/null || { echo "Missing tool: $tool" >&2; exit 1; }
done
for tool in aapt2 d8 zipalign apksigner; do
    [[ -x "$BT/$tool" ]] || { echo "Missing tool: $BT/$tool" >&2; exit 1; }
done
[[ -f "$JAR" ]] || { echo "Missing platform: $JAR" >&2; exit 1; }
OUT="$PWD/build"
mkdir -p "$OUT"
rm -rf -- "$OUT/classes" "$OUT/dex"
mkdir -p "$OUT/classes" "$OUT/dex"
rm -f -- "$OUT/unsigned.apk" "$OUT/aligned.apk" "$OUT/classes.jar" "$PWD/NFCProbe.apk" "$PWD/NFCProbe.apk.idsig"
javac --release 8 -classpath "$JAR" -d "$OUT/classes" src/lab/nfcprobe/MainActivity.java
jar cf "$OUT/classes.jar" -C "$OUT/classes" .
"$BT/d8" --lib "$JAR" --min-api 23 --output "$OUT/dex" "$OUT/classes.jar"
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml -o "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q "$OUT/unsigned.apk" classes*.dex)
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
KEYSTORE="${NFC_KEYSTORE:-$PWD/debug.keystore}"
KEY_ALIAS="${NFC_KEY_ALIAS:-androiddebugkey}"
if [[ ! -f "$KEYSTORE" ]]; then
    keytool -genkeypair -keystore "$KEYSTORE" -storetype JKS \
        -storepass android -keypass android -alias "$KEY_ALIAS" \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US"
fi
export NFC_STORE_PASS="${NFC_STORE_PASS:-android}"
export NFC_KEY_PASS="${NFC_KEY_PASS:-android}"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
    --ks-pass env:NFC_STORE_PASS --key-pass env:NFC_KEY_PASS \
    --out NFCProbe.apk "$OUT/aligned.apk"
"$BT/apksigner" verify --verbose NFCProbe.apk
echo "Built: $PWD/NFCProbe.apk"
