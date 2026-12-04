#!/bin/zsh
# Rebuild the patched Huawei Health APK from the smali tree in ../apk/smali_out.
#
# Only two dexes change between builds:
#   classes11.dex — classes11 tree (the AI Voice manager, incl. the oab hook)
#   classes50.dex — WristAiReceiver (inject + suppression toggle)
# The base APK already contains every other patch (AudioTee hook, plugin,
# libwhiteBoxJniLib), so we replace just these entries and re-sign.
#
# Usage: ./rebuild.sh [--install]
set -euo pipefail

cd "$(dirname "$0")"

SDK="$HOME/Library/Android/sdk"
BT="$SDK/build-tools/36.1.0"
AJ="$SDK/platforms/android-36/android.jar"
APKTOOL_JAR="/opt/homebrew/Cellar/apktool/3.0.3/libexec/apktool_3.0.3.jar"
SERIAL="${PHONE_SERIAL:-56241FDCH00DDD}"

BASE=patched-health.apk
OUT=build-patch/patched-health.apk
SMALI=../apk/smali_out/smali_classes11

rm -rf build-patch && mkdir -p build-patch/asm build-patch/classes build-patch/dex11 build-patch/dex50 build-patch/stage

# --- classes11.dex: reassemble the whole tree --------------------------------
javac -cp "$APKTOOL_JAR" -d build-patch/asm tools/Asm.java
java -cp "$APKTOOL_JAR:build-patch/asm" Asm "$SMALI" build-patch/dex11/classes11.dex 26

# --- classes50.dex: receiver -------------------------------------------------
javac -source 8 -target 8 -nowarn -classpath "$AJ" \
    -d build-patch/classes src/dev/wristai/tee/WristAiReceiver.java
"$BT/d8" --lib "$AJ" --min-api 26 --output build-patch/dex50 \
    build-patch/classes/dev/wristai/tee/*.class
cp build-patch/dex50/classes.dex build-patch/dex50/classes50.dex

# --- replace the two dexes in the base APK ----------------------------------
cp "$BASE" build-patch/stage/work.apk
( cd build-patch/stage && zip -q -d work.apk classes11.dex classes50.dex >/dev/null )
cp build-patch/dex11/classes11.dex build-patch/dex50/classes50.dex build-patch/stage/
( cd build-patch/stage && zip -q -X work.apk classes11.dex classes50.dex )

"$BT/zipalign" -p -f 4 build-patch/stage/work.apk build-patch/aligned.apk
"$BT/apksigner" sign \
    --ks wristai.jks --ks-key-alias wristai \
    --ks-pass pass:wristai123 --key-pass pass:wristai123 \
    --v4-signing-enabled false \
    --out "$OUT" build-patch/aligned.apk

ls -la "$OUT"

if [[ "${1:-}" == "--install" ]]; then
    adb -s "$SERIAL" uninstall com.huawei.health || true
    adb -s "$SERIAL" install --no-incremental "$OUT"
fi

mv "$OUT" patched-health.apk
