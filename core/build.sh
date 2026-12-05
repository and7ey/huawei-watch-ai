#!/bin/zsh
# Build and install the on-phone core: Vosk STT + DeepSeek + Android TTS + SCO.
#
# Everything the Mac bridge used to do now lives in this APK, so the phone no
# longer needs a computer for speech recognition, the LLM or the voice.
set -euo pipefail

cd "$(dirname "$0")"

SDK="$HOME/Library/Android/sdk"
BT="$SDK/build-tools/36.1.0"
AJ="$SDK/platforms/android-36/android.jar"
SERIAL="${PHONE_SERIAL:-56241FDCH00DDD}"

VENDOR=vendor
JAR_VOSK=$VENDOR/vosk.jar
JAR_JNA=$VENDOR/jna.jar
MODEL=$VENDOR/model_tmp/vosk-model-small-ru-0.22

# --- vendor jars (Vosk + JNA) ------------------------------------------------
if [[ ! -f "$JAR_VOSK" ]]; then
    ( cd "$VENDOR/aar/classes" && jar cf ../../vosk.jar . )
fi
if [[ ! -f "$JAR_JNA" ]]; then
    ( cd "$VENDOR/jna" && unzip -o -q classes.jar -d classes && cd classes && jar cf ../../jna.jar . )
fi

rm -rf build && mkdir -p build/classes build/dex build/apk/lib/arm64-v8a

# --- assets: Russian Vosk model ---------------------------------------------
if [[ ! -d "$MODEL" ]]; then
    echo "нет модели $MODEL (см. vendor/model-ru.zip)" >&2
    exit 1
fi
rm -rf build/assets && mkdir -p build/assets/model-ru
cp -R "$MODEL"/. build/assets/model-ru/
printf 'wristai-model-small-ru-0.22' > build/assets/model-ru/uuid

# --- compile ----------------------------------------------------------------
javac -source 8 -target 8 -nowarn \
    -classpath "$AJ:$JAR_VOSK:$JAR_JNA" \
    -d build/classes $(find src -name '*.java')

( cd build/classes && jar cf ../ours.jar . )
"$BT/d8" --lib "$AJ" --min-api 26 --output build/dex \
    build/ours.jar "$JAR_VOSK" "$JAR_JNA"

# --- package ----------------------------------------------------------------
RES_ARGS=()
if [[ -d res ]]; then
    "$BT/aapt2" compile --dir res -o build/res.zip
    RES_ARGS=(-R build/res.zip)
fi

"$BT/aapt2" link -o build/apk/base.apk \
    --manifest AndroidManifest.xml \
    -I "$AJ" \
    -A build/assets \
    "${RES_ARGS[@]}" \
    --auto-add-overlay \
    --min-sdk-version 26 --target-sdk-version 35

cp build/dex/classes.dex build/apk/
cp "$VENDOR/aar/jni/arm64-v8a/libvosk.so" build/apk/lib/arm64-v8a/
cp "$VENDOR/jna/jni/arm64-v8a/libjnidispatch.so" build/apk/lib/arm64-v8a/

( cd build/apk && zip -q -r base.apk classes.dex lib )

"$BT/zipalign" -p -f 4 build/apk/base.apk build/aligned.apk
"$BT/apksigner" sign \
    --ks ../patch/wristai.jks --ks-key-alias wristai \
    --ks-pass pass:wristai123 --key-pass pass:wristai123 \
    --v4-signing-enabled false \
    --out wristai-core.apk build/aligned.apk

ls -la wristai-core.apk

if [[ "${1:-}" == "--install" ]]; then
    adb -s "$SERIAL" install -r --no-incremental wristai-core.apk
    adb -s "$SERIAL" shell pm grant dev.wristai.core android.permission.BLUETOOTH_CONNECT || true
    adb -s "$SERIAL" shell pm grant dev.wristai.core android.permission.POST_NOTIFICATIONS || true
    adb -s "$SERIAL" shell cmd deviceidle whitelist +dev.wristai.core || true
    adb -s "$SERIAL" shell am force-stop dev.wristai.core || true
    adb -s "$SERIAL" shell am start -n dev.wristai.core/.MainActivity
fi
