#!/bin/zsh
# Downloads the third-party pieces the core app needs and lays them out the way
# build.sh expects. Run once after cloning.
set -euo pipefail

cd "$(dirname "$0")"
mkdir -p vendor

VOSK_VERSION=0.3.47
JNA_VERSION=5.13.0
MODEL=vosk-model-small-ru-0.22

if [[ ! -f vendor/vosk-android.aar ]]; then
    curl -L -o vendor/vosk-android.aar \
        "https://repo1.maven.org/maven2/com/alphacephei/vosk-android/${VOSK_VERSION}/vosk-android-${VOSK_VERSION}.aar"
fi

if [[ ! -f vendor/jna.aar ]]; then
    curl -L -o vendor/jna.aar \
        "https://repo1.maven.org/maven2/net/java/dev/jna/jna/${JNA_VERSION}/jna-${JNA_VERSION}.aar"
fi

rm -rf vendor/aar vendor/jna
mkdir -p vendor/aar vendor/jna
( cd vendor/aar && unzip -o -q ../vosk-android.aar )
( cd vendor/jna && unzip -o -q ../jna.aar )

if [[ ! -d "vendor/model_tmp/${MODEL}" ]]; then
    curl -L -o vendor/model-ru.zip \
        "https://alphacephei.com/vosk/models/${MODEL}.zip"
    rm -rf vendor/model_tmp
    mkdir -p vendor/model_tmp
    unzip -o -q vendor/model-ru.zip -d vendor/model_tmp
fi

echo "готово: vendor/ (vosk, jna, ${MODEL})"
